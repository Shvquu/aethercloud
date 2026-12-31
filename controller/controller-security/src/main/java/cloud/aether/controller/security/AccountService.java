package cloud.aether.controller.security;

import cloud.aether.api.model.ApiTokenRequest;
import cloud.aether.api.model.ApiTokenView;
import cloud.aether.api.model.Login;
import cloud.aether.api.model.Permissions;
import cloud.aether.api.model.RoleView;
import cloud.aether.api.model.UserRequest;
import cloud.aether.api.model.UserView;
import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.common.crypto.Hashing;
import cloud.aether.common.util.Ids;
import cloud.aether.controller.database.AccountRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Accounts, roles, sessions and API tokens. */
public final class AccountService {
    private static final String TOKEN_PREFIX = "aet_";
    private static final String SESSION_PREFIX = "aes_";
    private static final Duration TOUCH_INTERVAL = Duration.ofMinutes(1);

    private final AccountRepository accounts;
    private final SecurityConfig config;
    private final Clock clock;
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(12);
    private final RateLimiter loginsByAddress;
    private final RateLimiter loginsByUser;
    /** Verified against when the username is unknown, so response times do not reveal which accounts exist. */
    private final String dummyHash = encoder.encode(Hashing.randomSecret(16));
    private final ConcurrentHashMap<String, Instant> touched = new ConcurrentHashMap<>();

    public AccountService(AccountRepository accounts, SecurityConfig config, Clock clock) {
        this.accounts = accounts;
        this.config = config;
        this.clock = clock;
        this.loginsByAddress = new RateLimiter(config.loginsPerMinute(), clock);
        this.loginsByUser = new RateLimiter(config.loginsPerMinute(), clock);
    }

    /** Creates the first administrator. Returns the generated password, or empty when accounts exist already. */
    public Optional<String> bootstrap(String username, String password) {
        if (!accounts.users().isEmpty()) {
            return Optional.empty();
        }
        var chosen = password == null || password.isBlank() ? Hashing.randomSecret(18) : password;
        checkPassword(username, chosen);
        accounts.saveUser(new UserView(Ids.next("usr"), username, "Administrator", List.of("administrator"), true, clock.instant(), null),
            encoder.encode(chosen));
        return Optional.of(chosen);
    }

    public Login.Response login(Login.Request request, String ip, String userAgent) {
        if (request.username() == null || request.password() == null || request.password().length() > 200) {
            throw AetherException.invalid("username and password are required");
        }
        loginsByAddress.acquire(ip);
        loginsByUser.acquire(request.username().toLowerCase(java.util.Locale.ROOT));
        var user = accounts.user(request.username()).filter(u -> u.username().equalsIgnoreCase(request.username()));
        var hash = user.flatMap(u -> accounts.passwordHash(u.id())).orElse(dummyHash);
        if (!matches(request.password(), hash) || user.isEmpty() || !user.get().enabled()) {
            throw new AetherException(ErrorCode.UNAUTHENTICATED, "Username or password is wrong");
        }
        var token = SESSION_PREFIX + Hashing.randomSecret(32);
        var now = clock.instant();
        var session = new AccountRepository.Session(Ids.next("ses"), user.get().id(), userAgent, ip, now, now, expiry(now, now));
        accounts.insertSession(session, Hashing.sha256Hex(token));
        return new Login.Response(token, session.expiresAt(), identity(principal(user.get(), session.id(), null)));
    }

    private Instant expiry(Instant createdAt, Instant now) {
        var idle = now.plus(Duration.ofHours(config.sessionHours()));
        var absolute = createdAt.plus(Duration.ofDays(config.sessionMaxDays()));
        return idle.isBefore(absolute) ? idle : absolute;
    }

    /** Resolves a session or API token. Empty when it is unknown, expired, revoked or used from a forbidden address. */
    public Optional<Principal> authenticate(String secret, String ip) {
        if (secret.startsWith(SESSION_PREFIX)) {
            return accounts.sessionByHash(Hashing.sha256Hex(secret)).flatMap(session -> accounts.user(session.userId())
                .filter(UserView::enabled)
                .map(user -> {
                    if (shouldTouch(session.id())) {
                        accounts.touchSession(session.id(), expiry(session.createdAt(), clock.instant()));
                    }
                    return principal(user, session.id(), null);
                }));
        }
        if (secret.startsWith(TOKEN_PREFIX)) {
            return accounts.tokenByHash(Hashing.sha256Hex(secret))
                .filter(token -> token.view().allowedIps().isEmpty() || IpRange.anyContains(token.view().allowedIps(), ip))
                .flatMap(token -> accounts.user(token.userId())
                    .filter(UserView::enabled)
                    .map(user -> {
                        if (shouldTouch(token.view().id())) {
                            accounts.touchToken(token.view().id());
                        }
                        return principal(user, null, token.view());
                    }));
        }
        return Optional.empty();
    }

    private boolean shouldTouch(String id) {
        var now = clock.instant();
        if (touched.size() > 10_000) {
            touched.values().removeIf(at -> at.isBefore(now.minus(TOUCH_INTERVAL)));
        }
        var last = touched.get(id);
        if (last != null && last.isAfter(now.minus(TOUCH_INTERVAL))) {
            return false;
        }
        touched.put(id, now);
        return true;
    }

    private Principal principal(UserView user, String sessionId, ApiTokenView token) {
        var granted = new LinkedHashSet<String>();
        accounts.rolesOf(user.id()).forEach(role -> granted.addAll(role.permissions()));
        var effective = token == null ? List.copyOf(granted) : intersect(token.scopes(), granted);
        return new Principal(user.id(), user.username(), user.displayName(), user.roles(), effective, sessionId,
            token == null ? null : token.id(), token == null ? null : token.name());
    }

    /** Permissions covered by both sides, wildcards included. */
    static List<String> intersect(List<String> scopes, java.util.Collection<String> granted) {
        var result = new LinkedHashSet<String>();
        for (var scope : scopes) {
            if (Permissions.grants(granted, scope)) {
                result.add(scope);
            } else {
                granted.stream().filter(g -> Permissions.grants(List.of(scope), g)).forEach(result::add);
            }
        }
        return List.copyOf(result);
    }

    public Login.Identity identity(Principal principal) {
        return new Login.Identity(principal.userId(), principal.username(), principal.displayName(), principal.roles(), principal.permissions(),
            principal.tokenName());
    }

    // ---- sessions ------------------------------------------------------------------------------------------------

    public void logout(Principal principal) {
        if (principal.sessionId() != null) {
            accounts.deleteSession(principal.userId(), principal.sessionId());
        }
    }

    public List<Login.Session> sessions(Principal principal) {
        return accounts.sessions(principal.userId()).stream().map(s -> new Login.Session(s.id(), s.userAgent(), s.ip(), s.createdAt(),
            s.lastSeenAt(), s.expiresAt(), s.id().equals(principal.sessionId()))).toList();
    }

    public void endSession(Principal principal, String sessionId) {
        if (!accounts.deleteSession(principal.userId(), sessionId)) {
            throw AetherException.notFound("Session", sessionId);
        }
    }

    public void changePassword(Principal principal, Login.ChangePassword request) {
        requireSession(principal);
        loginsByUser.acquire(principal.username().toLowerCase(java.util.Locale.ROOT));
        var user = requireUser(principal.userId());
        if (request.currentPassword() == null || !matches(request.currentPassword(), accounts.passwordHash(user.id()).orElseThrow())) {
            throw new AetherException(ErrorCode.FORBIDDEN, "The current password is wrong");
        }
        checkPassword(user.username(), request.newPassword());
        accounts.saveUser(user, encoder.encode(request.newPassword()));
        accounts.deleteSessions(user.id(), principal.sessionId());
    }

    public void deleteExpiredSessions() {
        accounts.deleteExpiredSessions();
    }

    // ---- users ---------------------------------------------------------------------------------------------------

    public List<UserView> users() {
        return accounts.users();
    }

    public UserView createUser(Principal actor, UserRequest request) {
        if (request.username() == null || !request.username().matches("[A-Za-z0-9._-]{3,32}")) {
            throw AetherException.invalid("username must be 3-32 characters of letters, digits, '.', '_' or '-'");
        }
        if (accounts.user(request.username()).isPresent()) {
            throw AetherException.conflict("User '" + request.username() + "' already exists");
        }
        checkPassword(request.username(), request.password());
        var roles = request.roles() == null ? List.<String>of() : request.roles();
        checkGrantable(actor, roles);
        var user = new UserView(Ids.next("usr"), request.username(), request.displayName(), roles, request.enabled() == null || request.enabled(),
            clock.instant(), null);
        accounts.saveUser(user, encoder.encode(request.password()));
        return user;
    }

    public UserView updateUser(Principal actor, String id, UserRequest request) {
        var user = requireUser(id);
        // Changing an account that can do more than the actor would be a way to take it over.
        checkGrantable(actor, user.roles());
        var roles = request.roles() == null ? user.roles() : request.roles();
        checkGrantable(actor, roles);
        var updated = new UserView(user.id(), user.username(), request.displayName() == null ? user.displayName() : request.displayName(), roles,
            request.enabled() == null ? user.enabled() : request.enabled(), user.createdAt(), user.lastLoginAt());
        var hash = accounts.passwordHash(user.id()).orElseThrow();
        if (request.password() != null) {
            checkPassword(user.username(), request.password());
            hash = encoder.encode(request.password());
        }
        var previousHash = accounts.passwordHash(user.id()).orElseThrow();
        accounts.saveUser(updated, hash);
        if (accounts.administrators() == 0) {
            accounts.saveUser(user, previousHash);
            throw AetherException.conflict("At least one enabled administrator must remain");
        }
        if (request.password() != null || !updated.enabled()) {
            accounts.deleteSessions(user.id(), user.id().equals(actor.userId()) ? actor.sessionId() : null);
        }
        return updated;
    }

    public void deleteUser(Principal actor, String id) {
        var user = requireUser(id);
        checkGrantable(actor, user.roles());
        if (user.id().equals(actor.userId())) {
            throw AetherException.conflict("You cannot delete your own account");
        }
        accounts.deleteUser(user.id());
    }

    private UserView requireUser(String id) {
        return accounts.user(id).orElseThrow(() -> AetherException.notFound("User", id));
    }

    // ---- roles ---------------------------------------------------------------------------------------------------

    public List<RoleView> roles() {
        return accounts.roles();
    }

    public RoleView saveRole(Principal actor, RoleView request, boolean create) {
        Ids.requireName("Role name", request.name());
        var existing = accounts.roles().stream().filter(r -> r.name().equals(request.name())).findFirst();
        if (create && existing.isPresent()) {
            throw AetherException.conflict("Role '" + request.name() + "' already exists");
        }
        if (!create && existing.isEmpty()) {
            throw AetherException.notFound("Role", request.name());
        }
        if (existing.isPresent() && existing.get().builtin()) {
            throw AetherException.conflict("Built-in roles cannot be changed");
        }
        var permissions = checkPermissions(request.permissions());
        requireAll(actor, permissions);
        existing.ifPresent(role -> requireAll(actor, role.permissions()));
        var role = new RoleView(request.name(), request.description(), permissions, false);
        accounts.saveRole(role);
        return role;
    }

    public void deleteRole(Principal actor, String name) {
        var role = accounts.roles().stream().filter(r -> r.name().equals(name)).findFirst().orElseThrow(() -> AetherException.notFound("Role", name));
        if (role.builtin()) {
            throw AetherException.conflict("Built-in roles cannot be deleted");
        }
        requireAll(actor, role.permissions());
        try {
            accounts.deleteRole(name);
        } catch (DataIntegrityViolationException e) {
            throw AetherException.conflict("Role '" + name + "' is still assigned to users");
        }
    }

    /** Nobody may hand out more than they hold. */
    private void checkGrantable(Principal actor, List<String> roleNames) {
        var known = accounts.roles();
        for (var name : roleNames) {
            var role = known.stream().filter(r -> r.name().equals(name)).findFirst().orElseThrow(() -> AetherException.notFound("Role", name));
            requireAll(actor, role.permissions());
        }
    }

    private static void requireAll(Principal actor, List<String> permissions) {
        for (var permission : permissions) {
            if (!actor.can(permission)) {
                throw new AetherException(ErrorCode.FORBIDDEN, "You cannot manage permissions you do not have: " + permission);
            }
        }
    }

    private static List<String> checkPermissions(List<String> permissions) {
        if (permissions == null || permissions.isEmpty()) {
            throw AetherException.invalid("At least one permission is required");
        }
        for (var permission : permissions) {
            if (!Permissions.isValid(permission)) {
                throw AetherException.invalid("Invalid permission: " + permission);
            }
        }
        return new ArrayList<>(new LinkedHashSet<>(permissions));
    }

    // ---- API tokens ----------------------------------------------------------------------------------------------

    public List<ApiTokenView> tokens(Principal principal) {
        return accounts.tokens(principal.can(Permissions.USERS_READ) ? null : principal.userId()).stream().map(AccountRepository.Token::view).toList();
    }

    public ApiTokenView createToken(Principal actor, ApiTokenRequest request) {
        if (request.name() == null || request.name().isBlank() || request.name().length() > 64) {
            throw AetherException.invalid("Token name must be 1-64 characters");
        }
        var scopes = checkPermissions(request.scopes());
        requireAll(actor, scopes);
        var allowedIps = request.allowedIps() == null ? List.<String>of() : request.allowedIps();
        for (var range : allowedIps) {
            if (!IpRange.isValid(range)) {
                throw AetherException.invalid("Invalid address or range: " + range);
            }
        }
        if (request.expiresInDays() != null && (request.expiresInDays() < 1 || request.expiresInDays() > 3650)) {
            throw AetherException.invalid("expiresInDays must be between 1 and 3650");
        }
        var secret = TOKEN_PREFIX + Hashing.randomSecret(32);
        var now = clock.instant();
        var token = new ApiTokenView(Ids.next("tok"), request.name().strip(), actor.username(), scopes, allowedIps, now,
            request.expiresInDays() == null ? null : now.plus(Duration.ofDays(request.expiresInDays())), null, null, secret);
        accounts.insertToken(token, actor.userId(), Hashing.sha256Hex(secret));
        return token;
    }

    public void revokeToken(Principal actor, String id) {
        var token = accounts.tokens(null).stream().filter(t -> t.view().id().equals(id)).findFirst()
            .filter(t -> t.userId().equals(actor.userId()) || actor.can(Permissions.USERS_WRITE))
            .orElseThrow(() -> AetherException.notFound("Token", id));
        accounts.revokeToken(token.view().id());
    }

    private static void requireSession(Principal principal) {
        if (principal.sessionId() == null) {
            throw new AetherException(ErrorCode.FORBIDDEN, "This function needs a login session");
        }
    }

    // ---- passwords -----------------------------------------------------------------------------------------------

    private boolean matches(String password, String hash) {
        return encoder.matches(password, hash);
    }

    private static void checkPassword(String username, String password) {
        if (password == null || password.length() < 12) {
            throw AetherException.invalid("The password must have at least 12 characters");
        }
        // BCrypt ignores input beyond 72 bytes; rejecting it is clearer than truncating silently.
        if (password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72) {
            throw AetherException.invalid("The password must not be longer than 72 bytes");
        }
        if (password.toLowerCase(java.util.Locale.ROOT).contains(username.toLowerCase(java.util.Locale.ROOT))) {
            throw AetherException.invalid("The password must not contain the username");
        }
    }
}
