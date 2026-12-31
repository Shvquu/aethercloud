package cloud.aether.cloudflare;

import cloud.aether.common.util.Json;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Stands in for Cloudflare in tests: the API for zones, DNS records and Spectrum with the rules that matter to the module (envelope,
 * pagination, token check, duplicate and CNAME rules, comment limit), and a DNS-over-HTTPS resolver that answers from the same records.
 */
public final class FakeCloudflare implements AutoCloseable {
    public static final String TOKEN = "test-token-for-the-fake-cloudflare";
    private static final int COMMENT_LIMIT = 100;

    private static final class ApiError extends RuntimeException {
        final int status;
        final int code;

        ApiError(int status, int code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }
    }

    private final HttpServer server;
    private final Map<String, String> zones = new LinkedHashMap<>();
    private final Map<String, Map<String, ObjectNode>> records = new ConcurrentHashMap<>();
    private final Map<String, Map<String, ObjectNode>> apps = new ConcurrentHashMap<>();
    private final AtomicInteger ids = new AtomicInteger(0x1000);
    private final ConcurrentLinkedDeque<Integer> failures = new ConcurrentLinkedDeque<>();
    /** Every API request as {@code METHOD path}. */
    public final List<String> requests = new CopyOnWriteArrayList<>();

    /** Starts with the given zones on a free port. */
    public FakeCloudflare(String... zoneNames) {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        for (var name : zoneNames) {
            var id = nextId();
            zones.put(id, name);
            records.put(id, new ConcurrentHashMap<>());
            apps.put(id, new ConcurrentHashMap<>());
        }
        server.createContext("/client/v4/", this::api);
        server.createContext("/dns-query", this::resolve);
        server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        server.start();
    }

    public String apiUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/client/v4";
    }

    public String resolverUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/dns-query";
    }

    public String zoneId(String name) {
        return zones.entrySet().stream().filter(z -> z.getValue().equals(name)).findFirst().orElseThrow().getKey();
    }

    /** Lets the next requests fail with these HTTP statuses. */
    public void fail(int... statuses) {
        for (int status : statuses) {
            failures.add(status);
        }
    }

    public void recover() {
        failures.clear();
    }

    /** Adds a record as somebody else would, through Cloudflare's dashboard. Returns its identifier. */
    public String add(String zone, String type, String name, String content, String comment) {
        var body = Json.mapper().createObjectNode().put("type", type).put("name", name).put("content", content).put("comment", comment);
        return save(records.get(zoneId(zone)), nextId(), body).path("id").asString();
    }

    /** Changes a field of a record by hand. */
    public void edit(String zone, String id, String field, String value) {
        records.get(zoneId(zone)).get(id).put(field, value);
    }

    /** Records of a zone as {@code type name content}, sorted. */
    public List<String> records(String zone) {
        return sorted(records.get(zoneId(zone)).values()).stream().map(r -> r.path("type").asString() + " " + r.path("name").asString() + " " + r.path("content").asString()).toList();
    }

    public Collection<ObjectNode> rawRecords(String zone) {
        return sorted(records.get(zoneId(zone)).values());
    }

    public Collection<ObjectNode> spectrumApps(String zone) {
        return apps.get(zoneId(zone)).values();
    }

    private static List<ObjectNode> sorted(Collection<ObjectNode> values) {
        return values.stream().sorted(Comparator.comparing((ObjectNode r) -> r.path("name").asString("")).thenComparing(r -> r.path("type").asString(""))
            .thenComparing(r -> r.path("content").asString(""))).toList();
    }

    private String nextId() {
        return "%032x".formatted(ids.incrementAndGet());
    }

    // ---- API -------------------------------------------------------------------------------------------------------

    private void api(HttpExchange exchange) throws IOException {
        var path = exchange.getRequestURI().getPath().substring("/client/v4".length());
        requests.add(exchange.getRequestMethod() + " " + path);
        var answer = Json.mapper().createObjectNode();
        answer.putArray("messages");
        int status = 200;
        try {
            var failure = failures.poll();
            if (failure != null) {
                throw new ApiError(failure, 10_000, "Simulated failure");
            }
            if (!("Bearer " + TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                throw new ApiError(403, 9109, "Invalid access token");
            }
            var data = exchange.getRequestBody().readAllBytes();
            answer.put("success", true).putArray("errors");
            handle(exchange.getRequestMethod(), path.substring(1).split("/"), query(exchange.getRequestURI()), data.length == 0 ? null : (ObjectNode) Json.mapper().readTree(data), answer);
        } catch (ApiError e) {
            status = e.status;
            answer.put("success", false).set("result", null);
            answer.putArray("errors").addObject().put("code", e.code).put("message", e.getMessage());
        }
        send(exchange, status, answer);
    }

    private void handle(String method, String[] path, Map<String, String> query, ObjectNode body, ObjectNode answer) {
        if (path.length == 1 && path[0].equals("zones")) {
            page(zones.entrySet().stream().map(z -> {
                var zone = Json.mapper().createObjectNode().put("id", z.getKey()).put("name", z.getValue()).put("status", "active");
                zone.putObject("plan").put("name", "Free Website");
                return zone;
            }).toList(), query, answer);
            return;
        }
        if (path.length < 3 || !path[0].equals("zones") || !zones.containsKey(path[1])) {
            throw new ApiError(404, 7003, "Could not route to the path, perhaps your object identifier is invalid?");
        }
        boolean dns = path[2].equals("dns_records");
        var collection = dns ? records.get(path[1]) : apps.get(path[1]);
        var id = dns ? path.length > 3 ? path[3] : null : path.length > 4 ? path[4] : null;
        if (id != null && !collection.containsKey(id)) {
            throw new ApiError(404, 81044, "Record does not exist.");
        }
        switch (method) {
            case "GET" -> {
                if (id == null) {
                    page(sorted(collection.values()), query, answer);
                } else {
                    answer.set("result", collection.get(id));
                }
            }
            case "POST" -> {
                var created = nextId();
                answer.set("result", dns ? checked(path[1], created, body) : save(collection, created, body));
            }
            case "PUT" -> answer.set("result", save(collection, id, body));
            case "PATCH" -> {
                var merged = collection.get(id).deepCopy();
                merged.setAll(body);
                answer.set("result", checked(path[1], id, merged));
            }
            case "DELETE" -> {
                collection.remove(id);
                answer.putObject("result").put("id", id);
            }
            default -> throw new ApiError(405, 10_405, "Method not allowed for this authentication scheme");
        }
    }

    private static void page(List<? extends JsonNode> all, Map<String, String> query, ObjectNode answer) {
        int size = Integer.parseInt(query.getOrDefault("per_page", "20"));
        int page = Integer.parseInt(query.getOrDefault("page", "1"));
        var result = answer.putArray("result");
        all.stream().skip((long) size * (page - 1)).limit(size).forEach(result::add);
        answer.putObject("result_info").put("page", page).put("per_page", size).put("count", result.size()).put("total_count", all.size())
            .put("total_pages", (all.size() + size - 1) / size);
    }

    /** The checks of Cloudflare's DNS API that a wrong plan runs into. */
    private ObjectNode checked(String zone, String id, ObjectNode record) {
        var name = record.path("name").asString("");
        var type = record.path("type").asString("");
        if (!name.equals(zones.get(zone)) && !name.endsWith("." + zones.get(zone))) {
            throw new ApiError(400, 9000, "DNS name is invalid.");
        }
        if (record.path("comment").asString("").length() > COMMENT_LIMIT) {
            throw new ApiError(400, 9207, "The comment is too long.");
        }
        int ttl = record.path("ttl").asInt(1);
        if (ttl != 1 && (ttl < 60 || ttl > 86_400)) {
            throw new ApiError(400, 9021, "Invalid TTL. Must be between 60 and 86400 seconds, or 1 for Automatic.");
        }
        var data = record.path("data");
        if (type.equals("SRV")) {
            record.put("content", data.path("weight").asInt() + "\t" + data.path("port").asInt() + "\t" + data.path("target").asString()).put("priority", data.path("priority").asInt());
        }
        for (var other : records.get(zone).entrySet()) {
            if (other.getKey().equals(id) || !other.getValue().path("name").asString().equals(name)) {
                continue;
            }
            var otherType = other.getValue().path("type").asString();
            if (type.equals("CNAME") || otherType.equals("CNAME")) {
                throw new ApiError(400, 81_053, "An A, AAAA, or CNAME record with that host already exists.");
            }
            if (otherType.equals(type) && other.getValue().path("content").equals(record.path("content")) && other.getValue().path("priority").equals(record.path("priority"))) {
                throw new ApiError(400, 81_058, "An identical record already exists.");
            }
        }
        return save(records.get(zone), id, record);
    }

    private static ObjectNode save(Map<String, ObjectNode> collection, String id, ObjectNode body) {
        var stored = body.deepCopy();
        stored.put("id", id);
        if (!stored.has("ttl")) {
            stored.put("ttl", 1);
        }
        if (stored.path("proxied").asBoolean(false)) {
            stored.put("ttl", 1);
        }
        collection.put(id, stored);
        return stored;
    }

    // ---- resolver --------------------------------------------------------------------------------------------------

    private void resolve(HttpExchange exchange) throws IOException {
        var query = query(exchange.getRequestURI());
        var numbers = Map.of("A", 1, "CNAME", 5, "TXT", 16, "AAAA", 28, "SRV", 33);
        var answers = new ArrayList<JsonNode>();
        records.values().stream().flatMap(z -> z.values().stream())
            .filter(r -> r.path("name").asString().equals(query.get("name")) && r.path("type").asString().equals(query.get("type"))).forEach(r -> {
                var data = r.path("content").asString();
                if (query.get("type").equals("SRV")) {
                    data = r.path("priority").asInt() + " " + data.replace('\t', ' ') + ".";
                }
                answers.add(Json.mapper().createObjectNode().put("name", query.get("name")).put("type", numbers.get(query.get("type"))).put("TTL", 60)
                    .put("data", r.path("proxied").asBoolean(false) ? "104.16.0.1" : data));
            });
        var answer = Json.mapper().createObjectNode().put("Status", answers.isEmpty() ? 3 : 0);
        answer.putArray("Answer").addAll(answers);
        send(exchange, 200, answer);
    }

    private static Map<String, String> query(URI uri) {
        var result = new LinkedHashMap<String, String>();
        if (uri.getRawQuery() != null) {
            for (var pair : uri.getRawQuery().split("&")) {
                var parts = pair.split("=", 2);
                result.put(parts[0], URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
            }
        }
        return result;
    }

    private static void send(HttpExchange exchange, int status, JsonNode body) throws IOException {
        try (exchange) {
            var data = Json.write(body).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, data.length);
            exchange.getResponseBody().write(data);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
