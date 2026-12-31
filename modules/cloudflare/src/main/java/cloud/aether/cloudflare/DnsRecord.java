package cloud.aether.cloudflare;

import tools.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * A DNS record, either as it should be or as Cloudflare reports it, in one notation so that both can be compared.
 *
 * @param id      Cloudflare's identifier, null for a record that does not exist yet
 * @param name    complete name in lower case
 * @param content value; {@code priority weight port target} for SRV
 * @param ttl     seconds, 1 for automatic
 * @param comment Cloudflare's note on the record, which holds the {@link Marker} of managed records
 */
record DnsRecord(String id, RecordType type, String name, String content, int ttl, boolean proxied, String comment) {
    private static final int TXT_CHUNK = 255;

    /** Reads a record from the API, or returns null for types the module does not handle. */
    static DnsRecord read(JsonNode json) {
        var type = RecordType.of(json.path("type").asString(""));
        if (type == null) {
            return null;
        }
        var content = json.path("content").asString("");
        var data = json.path("data");
        content = switch (type) {
            case A, AAAA -> {
                var address = Addresses.parse(content);
                yield address == null ? content : Addresses.canonical(address);
            }
            case CNAME -> host(content);
            case TXT -> unquote(content);
            case SRV -> data.has("target")
                ? srv(data.path("priority").asInt(json.path("priority").asInt()), data.path("weight").asInt(), data.path("port").asInt(), data.path("target").asString(""))
                : content.replaceAll("\\s+", " ");
        };
        return new DnsRecord(json.path("id").asString(""), type, host(json.path("name").asString("")), content, json.path("ttl").asInt(1),
            json.path("proxied").asBoolean(false), json.path("comment").asString(""));
    }

    static String srv(int priority, int weight, int port, String target) {
        return priority + " " + weight + " " + port + " " + host(target);
    }

    private static String host(String name) {
        return name.toLowerCase(Locale.ROOT).replaceAll("\\.$", "");
    }

    /** TXT content comes as one or more quoted strings, or bare from older records. */
    static String unquote(String content) {
        if (!content.startsWith("\"")) {
            return content;
        }
        var out = new StringBuilder();
        boolean inside = false;
        for (int i = 0; i < content.length(); i++) {
            char c = content.charAt(i);
            if (c == '\\' && inside && i + 1 < content.length()) {
                out.append(content.charAt(++i));
            } else if (c == '"') {
                inside = !inside;
            } else if (inside) {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static String quote(String text) {
        var out = new StringBuilder();
        for (int i = 0; i == 0 || i < text.length(); i += TXT_CHUNK) {
            var chunk = text.substring(i, Math.min(text.length(), i + TXT_CHUNK));
            out.append(out.isEmpty() ? "\"" : " \"").append(chunk.replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
        }
        return out.toString();
    }

    /** The body that creates the record or changes an existing one into it. */
    Map<String, Object> body() {
        var body = new LinkedHashMap<String, Object>();
        body.put("type", type.name());
        body.put("name", name);
        if (type == RecordType.SRV) {
            var parts = content.split(" ");
            body.put("data", Map.of("priority", Integer.parseInt(parts[0]), "weight", Integer.parseInt(parts[1]), "port", Integer.parseInt(parts[2]), "target", parts[3]));
        } else {
            body.put("content", type == RecordType.TXT ? quote(content) : content);
        }
        body.put("ttl", ttl);
        if (type.canBeProxied()) {
            body.put("proxied", proxied);
        }
        body.put("comment", comment);
        return body;
    }

    /** Host an SRV record points to. */
    String target() {
        return type == RecordType.SRV ? content.substring(content.lastIndexOf(' ') + 1) : null;
    }

    boolean sameValue(DnsRecord other) {
        return type == other.type && name.equals(other.name) && content.equals(other.content);
    }

    /** Proxied records always report an automatic TTL. */
    boolean sameOptions(DnsRecord other) {
        return proxied == other.proxied && (proxied || ttl == other.ttl) && comment.equals(other.comment);
    }
}
