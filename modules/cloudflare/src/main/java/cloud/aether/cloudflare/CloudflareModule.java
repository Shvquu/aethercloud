package cloud.aether.cloudflare;

import cloud.aether.api.model.CloudEvent;
import cloud.aether.api.model.EventTypes;
import cloud.aether.common.AetherException;
import cloud.aether.common.util.Json;
import cloud.aether.module.AetherModule;
import cloud.aether.module.ModuleContext;
import cloud.aether.module.ModuleRequest;
import tools.jackson.core.JacksonException;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/** Entry point: wires the parts together and offers them as REST endpoints below {@code /api/v1/modules/cloudflare/api}. */
public final class CloudflareModule implements AetherModule {
    private static final String READ = "modules.cloudflare.read";
    private static final String WRITE = "modules.cloudflare.write";
    private static final String ACCOUNTS = "modules.cloudflare.accounts";
    private static final Duration TICK = Duration.ofSeconds(1);
    private static final int IDLE_TICKS = 5;
    private static final Duration PROBE = Duration.ofSeconds(10);
    private static final int MAX_CHANGES = 500;
    /** Events after which other proxies may be usable than before. */
    private static final Set<String> RELEVANT = Set.of(EventTypes.PROXY_STATUS_CHANGED, EventTypes.INSTANCE_STATE_CHANGED, EventTypes.NODE_CONNECTED,
        EventTypes.NODE_DISCONNECTED, EventTypes.ROOT_CHANGED, EventTypes.CONFIGURATION_CHANGED);

    private record Overview(boolean dryRun, boolean spectrum, List<Accounts.View> accounts, List<DnsSync.View> records, List<SpectrumSync.View> spectrumApps) {
    }

    private record AccountRequest(String name, String token) {
    }

    private final AtomicBoolean wake = new AtomicBoolean(true);
    private int ticks;
    private CloudflareApi api;
    private Resolver resolver;

    @Override
    public void onEnable(ModuleContext context) {
        var settings = context.config(Settings.class);
        api = new CloudflareApi(settings.apiUrl());
        resolver = new Resolver(settings.resolverUrl());
        var accounts = new Accounts(context, api);
        var log = new ChangeLog(context.documents("changes"), settings.changeLogSize());
        var prober = new Prober();
        var dns = new DnsSync(context, settings, accounts, api, resolver, prober, log);
        var spectrum = new SpectrumSync(context, settings, accounts, api, prober, log);

        context.route("GET", "/", READ, request -> new Overview(settings.dryRun(), settings.spectrum(), accounts.views(), dns.views(),
            settings.spectrum() ? spectrum.views() : List.of()));
        accountRoutes(context, accounts, dns, spectrum);
        recordRoutes(context, dns, log);
        if (settings.spectrum()) {
            spectrumRoutes(context, spectrum);
        }

        context.onEvent(event -> {
            if (isRelevant(event)) {
                wake.set(true);
            }
        });
        context.repeat("sync", TICK, () -> {
            if (wake.getAndSet(false) || ++ticks >= IDLE_TICKS) {
                ticks = 0;
                dns.tick();
                if (settings.spectrum()) {
                    spectrum.tick();
                }
            }
        });
        context.repeat("probe", PROBE, () -> {
            var endpoints = new HashSet<>(dns.probed());
            if (settings.spectrum()) {
                endpoints.addAll(spectrum.probed());
            }
            if (prober.probe(endpoints)) {
                wake.set(true);
            }
        });
        if (settings.healthIntervalSeconds() > 0) {
            context.repeat("health", Duration.ofSeconds(settings.healthIntervalSeconds()), dns::checkHealth);
        }
    }

    private static boolean isRelevant(CloudEvent event) {
        return RELEVANT.contains(event.type());
    }

    @Override
    public void onDisable() {
        api.close();
        resolver.close();
    }

    private static void accountRoutes(ModuleContext context, Accounts accounts, DnsSync dns, SpectrumSync spectrum) {
        context.route("GET", "/accounts", READ, request -> accounts.views());
        context.route("POST", "/accounts", ACCOUNTS, request -> {
            var body = body(request, AccountRequest.class);
            return accounts.add(body.name(), body.token());
        });
        context.route("PUT", "/accounts/{id}", ACCOUNTS, request -> {
            var body = body(request, AccountRequest.class);
            var changed = accounts.change(id(request), body.name(), body.token());
            dns.requestFullSync();
            return changed;
        });
        context.route("DELETE", "/accounts/{id}", ACCOUNTS, request -> {
            if (dns.uses(id(request)) || spectrum.uses(id(request))) {
                throw AetherException.conflict("Policies still use this account. Delete them first");
            }
            accounts.remove(id(request));
            return null;
        });
        context.route("GET", "/accounts/{id}/zones/{zone}/records", READ, request -> dns.records(accounts.zone(id(request), request.variables().get("zone"))));
        context.route("DELETE", "/accounts/{id}/zones/{zone}/records/{record}", WRITE, request -> {
            dns.deleteOrphan(accounts.zone(id(request), request.variables().get("zone")), request.variables().get("record"), request.user());
            return null;
        });
    }

    private static void recordRoutes(ModuleContext context, DnsSync dns, ChangeLog log) {
        context.route("GET", "/records", READ, request -> dns.views());
        context.route("POST", "/records", WRITE, request -> dns.create(body(request, RecordPolicy.class), request.user()));
        context.route("POST", "/records/preview", WRITE, request -> dns.preview(body(request, RecordPolicy.class)));
        context.route("GET", "/records/{id}", READ, request -> dns.view(id(request)));
        context.route("PUT", "/records/{id}", WRITE, request -> dns.change(id(request), body(request, RecordPolicy.class), request.user()));
        context.route("DELETE", "/records/{id}", WRITE, request -> {
            dns.delete(id(request), flag(request, "keep"), request.user());
            return null;
        });
        context.route("GET", "/records/{id}/plan", READ, request -> dns.plan(id(request)));
        context.route("POST", "/records/{id}/sync", WRITE, request -> dns.sync(id(request), request.user()));
        context.route("POST", "/records/{id}/adopt", WRITE, request -> dns.adopt(id(request), flag(request, "dryRun"), request.user()));
        context.route("POST", "/sync", WRITE, request -> {
            dns.requestFullSync();
            dns.tick();
            return dns.views();
        });
        context.route("GET", "/changes", READ, request -> log.latest(limit(request), request.query().get("policy")));
    }

    private static void spectrumRoutes(ModuleContext context, SpectrumSync spectrum) {
        context.route("GET", "/spectrum", READ, request -> spectrum.views());
        context.route("POST", "/spectrum", WRITE, request -> spectrum.create(body(request, SpectrumPolicy.class), request.user()));
        context.route("PUT", "/spectrum/{id}", WRITE, request -> spectrum.change(id(request), body(request, SpectrumPolicy.class), request.user()));
        context.route("DELETE", "/spectrum/{id}", WRITE, request -> {
            spectrum.delete(id(request), request.user());
            return null;
        });
    }

    private static String id(ModuleRequest request) {
        return request.variables().get("id");
    }

    private static boolean flag(ModuleRequest request, String name) {
        return Boolean.parseBoolean(request.query().getOrDefault(name, "false"));
    }

    private static int limit(ModuleRequest request) {
        try {
            return Math.clamp(Integer.parseInt(request.query().getOrDefault("limit", "100")), 1, MAX_CHANGES);
        } catch (NumberFormatException e) {
            throw AetherException.invalid("limit must be a number");
        }
    }

    private static <T> T body(ModuleRequest request, Class<T> type) {
        if (request.body() == null) {
            throw AetherException.invalid("The request needs a JSON body");
        }
        try {
            return Json.mapper().treeToValue(request.body(), type);
        } catch (JacksonException e) {
            throw AetherException.invalid("The request body is invalid: " + e.getOriginalMessage());
        }
    }
}
