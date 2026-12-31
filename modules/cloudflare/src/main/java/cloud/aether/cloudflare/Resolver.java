package cloud.aether.cloudflare;

import cloud.aether.common.AetherException;
import cloud.aether.common.AetherVersion;
import cloud.aether.common.util.Json;
import tools.jackson.core.JacksonException;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Asks public DNS what players see, over HTTPS, so that neither the system resolver nor its cache matter. */
final class Resolver implements AutoCloseable {
    private static final int NO_ERROR = 0;
    private static final int NO_SUCH_NAME = 3;

    private final String url;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    Resolver(String url) {
        this.url = url;
    }

    /** Current values of a record in the notation of {@link DnsRecord}. */
    List<String> resolve(String name, RecordType type) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create(url + "?name=" + URLEncoder.encode(name, StandardCharsets.UTF_8) + "&type=" + type)).timeout(Duration.ofSeconds(10))
            .header("Accept", "application/dns-json").header("User-Agent", "AETHER-CloudSystem/" + AetherVersion.current()).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException("The resolver answered with HTTP " + response.statusCode());
        }
        try {
            var answer = Json.mapper().readTree(response.body());
            int status = answer.path("Status").asInt(-1);
            if (status != NO_ERROR && status != NO_SUCH_NAME) {
                throw new IOException("The resolver could not answer (DNS status " + status + ")");
            }
            var values = new ArrayList<String>();
            for (var record : answer.path("Answer")) {
                // Answers include the CNAME records that lead to the value.
                if (record.path("type").asInt() == number(type)) {
                    values.add(normalize(type, record.path("data").asString("")));
                }
            }
            return values.stream().sorted().toList();
        } catch (JacksonException e) {
            throw new IOException("The resolver sent an invalid answer: " + AetherException.describe(e), e);
        }
    }

    private static int number(RecordType type) {
        return switch (type) {
            case A -> 1;
            case CNAME -> 5;
            case TXT -> 16;
            case AAAA -> 28;
            case SRV -> 33;
        };
    }

    private static String normalize(RecordType type, String data) {
        return switch (type) {
            case A, AAAA -> {
                var address = Addresses.parse(data);
                yield address == null ? data : Addresses.canonical(address);
            }
            case CNAME, SRV -> data.toLowerCase(java.util.Locale.ROOT).replaceAll("\\.$", "");
            case TXT -> DnsRecord.unquote(data);
        };
    }

    @Override
    public void close() {
        http.shutdownNow();
    }
}
