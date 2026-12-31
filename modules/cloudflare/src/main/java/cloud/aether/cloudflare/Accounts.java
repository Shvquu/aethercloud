package cloud.aether.cloudflare;

import cloud.aether.common.AetherException;
import cloud.aether.common.ErrorCode;
import cloud.aether.common.util.Json;
import cloud.aether.module.Documents;
import cloud.aether.module.ModuleContext;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** The Cloudflare API tokens and the zones they reach. Tokens are stored encrypted and never leave this class except towards Cloudflare. */
final class Accounts {
    private static final Duration ZONES_VALID = Duration.ofMinutes(5);
    private static final int MAX_NAME = 64;

    /**
     * An account without its token.
     *
     * @param error why its zones can't be read at the moment, or null
     */
    record View(String id, String name, Instant createdAt, List<Zone> zones, String error) {
    }

    private record Cached(List<Zone> zones, String error, Instant at) {
    }

    private final Documents documents;
    private final ModuleContext context;
    private final CloudflareApi api;
    private final Map<String, Cached> zones = new ConcurrentHashMap<>();

    Accounts(ModuleContext context, CloudflareApi api) {
        this.documents = context.documents("accounts");
        this.context = context;
        this.api = api;
    }

    private List<Account> all() {
        return documents.all().values().stream().map(d -> Json.mapper().treeToValue(d, Account.class)).toList();
    }

    private Account require(String id) {
        return all().stream().filter(a -> a.id().equals(id)).findFirst().orElseThrow(() -> AetherException.notFound("Cloudflare account", id));
    }

    List<View> views() {
        return all().stream().map(this::view).toList();
    }

    private View view(Account account) {
        var cached = zones(account);
        return new View(account.id(), account.name(), account.createdAt(), cached.zones(), cached.error());
    }

    private Cached zones(Account account) {
        var known = zones.get(account.id());
        if (known == null || known.at().plus(ZONES_VALID).isBefore(Instant.now())) {
            try {
                known = new Cached(api.zones(account.id(), context.decrypt(account.token())), null, Instant.now());
            } catch (AetherException e) {
                known = new Cached(known == null ? List.of() : known.zones(), e.getMessage(), Instant.now());
            }
            zones.put(account.id(), known);
        }
        return known;
    }

    View add(String name, String token) {
        var account = new Account(Keys.random(), name(name, null), null, Instant.now());
        return store(account, required(token));
    }

    /** Renames an account or replaces its token; null keeps what is stored. */
    View change(String id, String name, String token) {
        var account = require(id);
        var renamed = new Account(id, name == null ? account.name() : name(name, id), account.token(), account.createdAt());
        if (token == null || token.isBlank()) {
            documents.save(id, renamed);
            return view(renamed);
        }
        return store(renamed, required(token));
    }

    /** Only a token that works is stored. Reading the zones is the check, since it works for tokens of users and of accounts alike. */
    private View store(Account account, String token) {
        var reachable = api.zones(account.id(), token);
        if (reachable.isEmpty()) {
            throw AetherException.invalid("This token can't see any zone. It needs the permissions Zone: Read and DNS: Edit for the zones to manage");
        }
        var stored = new Account(account.id(), account.name(), context.encrypt(token), account.createdAt());
        documents.save(stored.id(), stored);
        zones.put(stored.id(), new Cached(reachable, null, Instant.now()));
        return view(stored);
    }

    void remove(String id) {
        require(id);
        documents.delete(id);
        zones.remove(id);
    }

    private String name(String name, String self) {
        if (name == null || name.isBlank() || name.strip().length() > MAX_NAME) {
            throw AetherException.invalid("The account needs a name with at most " + MAX_NAME + " characters");
        }
        if (all().stream().anyMatch(a -> a.name().equalsIgnoreCase(name.strip()) && !a.id().equals(self))) {
            throw AetherException.conflict("There is already an account named '" + name.strip() + "'");
        }
        return name.strip();
    }

    private static String required(String token) {
        if (token == null || !token.strip().matches("[A-Za-z0-9_-]{20,200}")) {
            throw AetherException.invalid("This is not a Cloudflare API token. Global API keys are not supported");
        }
        return token.strip();
    }

    String token(String id) {
        return context.decrypt(require(id).token());
    }

    /** The zone by its identifier or its name. */
    Zone zone(String account, String idOrName) {
        var cached = zones(require(account));
        return cached.zones().stream().filter(z -> z.id().equals(idOrName) || z.name().equalsIgnoreCase(idOrName)).findFirst()
            .orElseThrow(() -> cached.error() != null ? new AetherException(ErrorCode.UPSTREAM_FAILED, cached.error()) : AetherException.notFound("Zone", idOrName));
    }

    /** The account whose token can reach a zone, for requests that name only the zone. */
    Zone findZone(String name) {
        var found = new ArrayList<Zone>();
        all().forEach(a -> zones(a).zones().stream().filter(z -> z.name().equalsIgnoreCase(name)).forEach(found::add));
        if (found.isEmpty()) {
            throw AetherException.notFound("Zone", name);
        }
        return found.getFirst();
    }
}
