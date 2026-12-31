package cloud.aether.cloudflare;

import cloud.aether.common.AetherException;
import cloud.aether.common.AetherVersion;
import cloud.aether.common.ErrorCode;
import cloud.aether.common.util.Json;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

/** The parts of Cloudflare's API v4 the module uses. Calls block; they run on virtual threads. */
final class CloudflareApi implements AutoCloseable {
    private static final int PAGE = 100;
    private static final int MAX_PAGES = 500;
    private static final int ATTEMPTS = 4;
    private static final Duration LONGEST_WAIT = Duration.ofSeconds(30);

    private final String baseUrl;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final Duration firstPause;

    CloudflareApi(String baseUrl) {
        this(baseUrl, Duration.ofSeconds(1));
    }

    CloudflareApi(String baseUrl, Duration firstPause) {
        this.baseUrl = baseUrl;
        this.firstPause = firstPause;
    }

    // ---- zones and DNS records -------------------------------------------------------------------------------------

    List<Zone> zones(String account, String token) {
        return list(token, "/zones?per_page=50", 50).stream().map(z -> new Zone(account, z.path("id").asString(""), z.path("name").asString(""), z.path("status").asString(""),
            z.path("plan").path("name").asString(""))).toList();
    }

    /** Every record of the types the module handles. */
    List<DnsRecord> records(String token, String zoneId) {
        return list(token, zone(zoneId) + "/dns_records?order=name&per_page=" + PAGE, PAGE).stream().map(DnsRecord::read).filter(r -> r != null).toList();
    }

    DnsRecord record(String token, String zoneId, String id) {
        return DnsRecord.read(call("GET", token, zone(zoneId) + "/dns_records/" + identifier(id), null).path("result"));
    }

    DnsRecord create(String token, String zoneId, DnsRecord record) {
        return DnsRecord.read(call("POST", token, zone(zoneId) + "/dns_records", record.body()).path("result"));
    }

    DnsRecord update(String token, String zoneId, String id, Object body) {
        return DnsRecord.read(call("PATCH", token, zone(zoneId) + "/dns_records/" + identifier(id), body).path("result"));
    }

    void delete(String token, String zoneId, String id) {
        call("DELETE", token, zone(zoneId) + "/dns_records/" + identifier(id), null);
    }

    // ---- Spectrum --------------------------------------------------------------------------------------------------

    List<JsonNode> spectrumApps(String token, String zoneId) {
        return list(token, zone(zoneId) + "/spectrum/apps?per_page=" + PAGE, PAGE);
    }

    JsonNode createSpectrumApp(String token, String zoneId, Object body) {
        return call("POST", token, zone(zoneId) + "/spectrum/apps", body).path("result");
    }

    JsonNode updateSpectrumApp(String token, String zoneId, String id, Object body) {
        return call("PUT", token, zone(zoneId) + "/spectrum/apps/" + identifier(id), body).path("result");
    }

    void deleteSpectrumApp(String token, String zoneId, String id) {
        call("DELETE", token, zone(zoneId) + "/spectrum/apps/" + identifier(id), null);
    }

    // ---- transport -------------------------------------------------------------------------------------------------

    private static String zone(String id) {
        return "/zones/" + identifier(id);
    }

    /** Identifiers become part of the path, so nothing but letters and digits may pass. */
    private static String identifier(String id) {
        if (id == null || !id.matches("[0-9A-Za-z]{1,64}")) {
            throw AetherException.invalid("'" + id + "' is not a Cloudflare identifier");
        }
        return id;
    }

    private List<JsonNode> list(String token, String path, int pageSize) {
        var all = new ArrayList<JsonNode>();
        for (int page = 1; page <= MAX_PAGES; page++) {
            var answer = call("GET", token, path + "&page=" + page, null);
            var result = answer.path("result");
            result.forEach(all::add);
            var info = answer.path("result_info");
            if (info.has("total_pages") ? page >= info.path("total_pages").asInt() : result.size() < pageSize) {
                // Acting on half a list would look like missing records, so the total has to match.
                if (info.has("total_count") && info.path("total_count").asInt() != all.size()) {
                    throw new AetherException(ErrorCode.UPSTREAM_FAILED, "The zone changed while it was read; it is read again shortly");
                }
                return all;
            }
        }
        throw new AetherException(ErrorCode.UNSUPPORTED, "The zone has more than " + MAX_PAGES * pageSize + " entries");
    }

    private JsonNode call(String method, String token, String path, Object body) {
        var pause = firstPause;
        for (int attempt = 1; ; attempt++) {
            Failure failure;
            try {
                var response = http.send(request(method, token, path, body), HttpResponse.BodyHandlers.ofString());
                var answer = parse(response.body());
                if (response.statusCode() / 100 == 2 && answer != null && answer.path("success").asBoolean(false)) {
                    return answer;
                }
                failure = failure(method, response, answer);
            } catch (IOException e) {
                // A lost answer to POST may hide a success; repeating it could create a second record.
                failure = new Failure("Cloudflare can't be reached: " + AetherException.describe(e), ErrorCode.UPSTREAM_FAILED, !"POST".equals(method), null);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AetherException(ErrorCode.UPSTREAM_FAILED, "The call to Cloudflare was interrupted", e);
            }
            var wait = failure.retryAfter != null ? failure.retryAfter : pause;
            if (!failure.retry || attempt == ATTEMPTS || wait.compareTo(LONGEST_WAIT) > 0) {
                throw new AetherException(failure.code, failure.message);
            }
            try {
                Thread.sleep(wait);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AetherException(failure.code, failure.message, e);
            }
            pause = pause.multipliedBy(2);
        }
    }

    private HttpRequest request(String method, String token, String path, Object body) {
        return HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(Duration.ofSeconds(30)).header("Authorization", "Bearer " + token)
            .header("Content-Type", "application/json").header("Accept", "application/json").header("User-Agent", "AETHER-CloudSystem/" + AetherVersion.current())
            .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(Json.write(body))).build();
    }

    private static JsonNode parse(String body) {
        try {
            return Json.mapper().readTree(body);
        } catch (JacksonException e) {
            return null;
        }
    }

    private record Failure(String message, ErrorCode code, boolean retry, Duration retryAfter) {
    }

    private static Failure failure(String method, HttpResponse<String> response, JsonNode answer) {
        int status = response.statusCode();
        var details = answer == null ? "" : StreamSupport.stream(answer.path("errors").spliterator(), false)
            .map(e -> e.path("message").asString("") + " (" + e.path("code").asInt() + ")").collect(Collectors.joining(", "));
        var suffix = details.isEmpty() ? " (HTTP " + status + ")" : ": " + details;
        return switch (status) {
            case 401, 403 -> new Failure("Cloudflare refused the API token" + suffix, ErrorCode.UPSTREAM_FAILED, false, null);
            case 404 -> new Failure("Cloudflare does not know this zone or record" + suffix, ErrorCode.NOT_FOUND, false, null);
            case 429 -> new Failure("Cloudflare's rate limit is reached" + suffix, ErrorCode.RATE_LIMITED, true, retryAfter(response));
            default -> new Failure("Cloudflare rejected the request" + suffix, ErrorCode.UPSTREAM_FAILED, status >= 500 && !"POST".equals(method), retryAfter(response));
        };
    }

    private static Duration retryAfter(HttpResponse<String> response) {
        return response.headers().firstValue("Retry-After").filter(v -> v.matches("\\d{1,6}")).map(v -> Duration.ofSeconds(Long.parseLong(v))).orElse(null);
    }

    @Override
    public void close() {
        http.shutdownNow();
    }
}
