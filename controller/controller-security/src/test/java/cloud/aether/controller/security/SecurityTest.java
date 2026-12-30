package cloud.aether.controller.security;

import cloud.aether.api.model.ApiTokenRequest;
import cloud.aether.api.model.Login;
import cloud.aether.api.model.RoleView;
import cloud.aether.api.model.UserRequest;
import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.controller.database.AccountRepository;
import cloud.aether.controller.database.TestDatabase;
import cloud.aether.protocol.Protocol;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class SecurityTest {
    private static final String IP = "198.51.100.7";
    private static final String PASSWORD = "correct horse battery";
    private TestDatabase test;
    private AccountService service;
    private Principal admin;

    @BeforeEach
    void setUp() {
        test = new TestDatabase();
        service = new AccountService(new AccountRepository(test.database()), new SecurityConfig(0, 0, 0, 5, null, null), Clock.systemUTC());
        assertThat(service.bootstrap("admin", PASSWORD)).contains(PASSWORD);
        assertThat(service.bootstrap("admin", PASSWORD)).isEmpty();
        admin = login("admin", PASSWORD);
    }

    @AfterEach
    void tearDown() {
        test.close();
    }

    private Principal login(String user, String password) {
        return service.authenticate(service.login(new Login.Request(user, password), IP, "test").token(), IP).orElseThrow();
    }

    private static void assertCode(ErrorCode code, ThrowingCallable call) {
        var error = catchThrowableOfType(AetherException.class, call);
        assertThat(error).as("expected " + code).isNotNull();
        assertThat(error.code()).isEqualTo(code);
    }

    @Test
    void loginFailuresLookTheSameAndAreLimited() {
        var unknown = catchThrowableOfType(AetherException.class, () -> service.login(new Login.Request("nobody", "x"), "::1", null));
        var wrong = catchThrowableOfType(AetherException.class, () -> service.login(new Login.Request("admin", "x"), "::1", null));
        assertThat(unknown).hasMessage(wrong.getMessage());
        for (int i = 0; i < 3; i++) {
            catchThrowableOfType(AetherException.class, () -> service.login(new Login.Request("other", "x"), "::1", null));
        }
        assertCode(ErrorCode.RATE_LIMITED, () -> service.login(new Login.Request("admin", PASSWORD), "::1", null));
    }

    @Test
    void sessionsEndOnLogoutAndPasswordChange() {
        var token = service.login(new Login.Request("admin", PASSWORD), IP, null).token();
        service.changePassword(admin, new Login.ChangePassword(PASSWORD, "another long secret"));
        assertThat(service.authenticate(token, IP)).isEmpty();
        assertThat(service.sessions(admin)).singleElement().extracting(Login.Session::current).isEqualTo(true);
        service.logout(admin);
        assertThat(service.sessions(admin)).isEmpty();
    }

    @Test
    void nobodyCanEscalateTheirPermissions() {
        service.saveRole(admin, new RoleView("manager", null, List.of("users.*", "tokens.write", "instances.read"), false), true);
        service.createUser(admin, new UserRequest("mia", null, "a-long-password", List.of("manager"), true));
        var mia = login("mia", "a-long-password");
        assertCode(ErrorCode.FORBIDDEN, () -> service.createUser(mia, new UserRequest("evil", null, "a-long-password", List.of("administrator"), true)));
        assertCode(ErrorCode.FORBIDDEN, () -> service.updateUser(mia, admin.userId(), new UserRequest(null, null, "taken-over-now", null, null)));
        assertCode(ErrorCode.FORBIDDEN, () -> service.saveRole(mia, new RoleView("root", null, List.of("*"), false), true));
        assertCode(ErrorCode.FORBIDDEN, () -> service.createToken(mia, new ApiTokenRequest("t", List.of("instances.*"), null, null)));
        assertCode(ErrorCode.CONFLICT, () -> service.saveRole(admin, new RoleView("administrator", null, List.of("system.read"), false), false));
        assertCode(ErrorCode.CONFLICT, () -> service.updateUser(admin, admin.userId(), new UserRequest(null, null, null, List.of("viewer"), null)));
        assertCode(ErrorCode.CONFLICT, () -> service.deleteRole(admin, "manager"));
    }

    @Test
    void tokensAreScopedRestrictedAndRevocable() {
        var created = service.createToken(admin, new ApiTokenRequest("ci", List.of("instances.*"), List.of("198.51.100.0/24"), 1));
        var principal = service.authenticate(created.token(), IP).orElseThrow();
        assertThat(principal.can("instances.write")).isTrue();
        assertThat(principal.can("users.read")).isFalse();
        assertThat(service.authenticate(created.token(), "203.0.113.5")).isEmpty();
        assertThat(service.tokens(admin)).singleElement().extracting("token").isNull();
        var dump = test.database().jdbc().sql("SELECT t::text FROM api_tokens t").query(String.class).single();
        assertThat(dump).doesNotContain(created.token()).doesNotContain(created.token().substring(4));
        service.revokeToken(admin, created.id());
        assertThat(service.authenticate(created.token(), IP)).isEmpty();
    }

    @Test
    void tokenPermissionsShrinkWithTheirOwner() {
        assertThat(AccountService.intersect(List.of("*"), List.of("instances.read", "roots.*"))).containsExactly("instances.read", "roots.*");
        assertThat(AccountService.intersect(List.of("instances.*", "users.read"), List.of("instances.read"))).containsExactly("instances.read");
    }

    @Test
    void addressRanges() {
        assertThat(IpRange.parse("10.0.0.0/8").contains("10.200.3.4")).isTrue();
        assertThat(IpRange.parse("10.0.0.0/8").contains("11.0.0.1")).isFalse();
        assertThat(IpRange.parse("2001:db8::/33").contains("2001:db8:7fff::1")).isTrue();
        assertThat(IpRange.parse("2001:db8::/33").contains("2001:db8:8000::1")).isFalse();
        assertThat(IpRange.isValid("example.com")).isFalse();
        assertThat(IpRange.isValid("10.0.0.0/33")).isFalse();
    }

    @Test
    void rateLimitRefillsOverTime() {
        var now = new Instant[] {Instant.EPOCH};
        var clock = new Clock() {
            @Override public ZoneOffset getZone() {
                return ZoneOffset.UTC;
            }

            @Override public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override public Instant instant() {
                return now[0];
            }
        };
        var limiter = new RateLimiter(2, clock);
        assertThat(limiter.tryAcquire("a")).isTrue();
        assertThat(limiter.tryAcquire("a")).isTrue();
        assertThat(limiter.tryAcquire("a")).isFalse();
        assertThat(limiter.tryAcquire("b")).isTrue();
        now[0] = now[0].plusSeconds(30);
        assertThat(limiter.tryAcquire("a")).isTrue();
        assertThat(limiter.tryAcquire("a")).isFalse();
    }

    @Test
    void nodeSignaturesAreBoundToTheControllerAndNonce(@TempDir Path dir) throws Exception {
        var file = dir.resolve("tls.p12");
        var identity = TlsIdentity.loadOrCreate(file, null);
        assertThat(TlsIdentity.loadOrCreate(file, null).fingerprint()).isEqualTo(identity.fingerprint());
        assertThat(Files.getPosixFilePermissions(file)).isEqualTo(Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));

        var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var key = Base64.getEncoder().encodeToString(pair.getPublic().getEncoded());
        var signer = Signature.getInstance("Ed25519");
        signer.initSign(pair.getPrivate());
        signer.update(Protocol.authenticationPayload("nonce", "node", "boot", identity.fingerprint()));
        var signature = Base64.getEncoder().encodeToString(signer.sign());
        assertThat(NodeCredentials.verify(key, "nonce", "node", "boot", identity.fingerprint(), signature)).isTrue();
        assertThat(NodeCredentials.verify(key, "other", "node", "boot", identity.fingerprint(), signature)).isFalse();
        assertThat(NodeCredentials.verify(key, "nonce", "node", "boot", "00", signature)).isFalse();
        assertThat(NodeCredentials.verify("garbage", "nonce", "node", "boot", identity.fingerprint(), signature)).isFalse();
    }
}
