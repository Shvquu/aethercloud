package cloud.aether.controller.api;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.HttpRequestHandler;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Serves the exported dashboard. Its pages contain inline start scripts, so the content security policy of each page lists
 * the hashes of exactly those scripts instead of allowing inline scripts in general.
 */
@Component
class DashboardFiles implements HttpRequestHandler {
    private static final Logger LOG = LoggerFactory.getLogger(DashboardFiles.class);
    private static final Pattern INLINE_SCRIPT = Pattern.compile("<script(?![^>]*\\ssrc=)[^>]*>(.*?)</script>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Map<String, String> TYPES = Map.ofEntries(
        Map.entry("html", "text/html; charset=utf-8"), Map.entry("js", "text/javascript; charset=utf-8"), Map.entry("css", "text/css; charset=utf-8"),
        Map.entry("json", "application/json"), Map.entry("txt", "text/plain; charset=utf-8"), Map.entry("svg", "image/svg+xml"), Map.entry("png", "image/png"),
        Map.entry("ico", "image/x-icon"), Map.entry("webp", "image/webp"), Map.entry("woff2", "font/woff2"), Map.entry("map", "application/json"));

    private record Page(byte[] content, String policy, long modified) {
    }

    private final Path root;
    private final Map<Path, Page> pages = new ConcurrentHashMap<>();

    DashboardFiles(ControllerConfig config) {
        this.root = Path.of(config.dashboard()).toAbsolutePath().normalize();
        if (!Files.isRegularFile(root.resolve("index.html"))) {
            LOG.info("No dashboard in {}; only the API is available", root);
        }
    }

    @Override
    public void handleRequest(HttpServletRequest request, HttpServletResponse response) throws IOException {
        var path = request.getRequestURI();
        if (path.startsWith("/api/")) {
            SecurityFilter.fail(request, response, cloud.aether.common.AetherException.notFound("Endpoint", path));
            return;
        }
        if (!request.getMethod().equals("GET") && !request.getMethod().equals("HEAD")) {
            response.sendError(HttpServletResponse.SC_METHOD_NOT_ALLOWED);
            return;
        }
        var file = resolve(path);
        if (file != null && Files.isDirectory(file)) {
            if (!path.endsWith("/")) {
                // Relative to the current origin; the path was resolved inside the dashboard directory, so it cannot start with "//".
                response.setStatus(HttpServletResponse.SC_MOVED_PERMANENTLY);
                response.setHeader("Location", "/" + root.relativize(file).toString().replace('\\', '/') + "/");
                return;
            }
            file = file.resolve("index.html");
        }
        if (file == null || !Files.isRegularFile(file)) {
            response.setStatus(HttpServletResponse.SC_NOT_FOUND);
            file = root.resolve("404.html");
            if (!Files.isRegularFile(file)) {
                response.setContentType("text/plain; charset=utf-8");
                response.getOutputStream().write("Not found\n".getBytes(StandardCharsets.UTF_8));
                return;
            }
        }
        var name = file.getFileName().toString();
        response.setContentType(TYPES.getOrDefault(name.substring(name.lastIndexOf('.') + 1), "application/octet-stream"));
        if (name.endsWith(".html")) {
            var page = page(file);
            response.setHeader("Content-Security-Policy", page.policy());
            response.setHeader("Cache-Control", "no-cache");
            response.setContentLength(page.content().length);
            response.getOutputStream().write(page.content());
            return;
        }
        // Files below _next/static have a content hash in their name.
        response.setHeader("Cache-Control", path.startsWith("/_next/static/") ? "public, max-age=31536000, immutable" : "no-cache");
        response.setContentLengthLong(Files.size(file));
        Files.copy(file, response.getOutputStream());
    }

    private Path resolve(String path) {
        try {
            var decoded = java.net.URLDecoder.decode(path.replace("+", "%2B"), StandardCharsets.UTF_8);
            var file = root.resolve(decoded.replaceFirst("^/+", "")).normalize();
            return file.startsWith(root) ? file : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private Page page(Path file) throws IOException {
        long modified = Files.getLastModifiedTime(file).toMillis();
        var cached = pages.get(file);
        if (cached == null || cached.modified() != modified) {
            var content = Files.readAllBytes(file);
            cached = new Page(content, policy(new String(content, StandardCharsets.UTF_8)), modified);
            pages.put(file, cached);
        }
        return cached;
    }

    static String policy(String html) {
        var hashes = new TreeSet<String>();
        var scripts = INLINE_SCRIPT.matcher(html);
        while (scripts.find()) {
            try {
                var digest = MessageDigest.getInstance("SHA-256").digest(scripts.group(1).getBytes(StandardCharsets.UTF_8));
                hashes.add("'sha256-" + Base64.getEncoder().encodeToString(digest) + "'");
            } catch (NoSuchAlgorithmException e) {
                throw new IllegalStateException(e);
            }
        }
        return "default-src 'self'; script-src 'self' " + String.join(" ", hashes) + "; style-src 'self' 'unsafe-inline'; img-src 'self' data:; font-src 'self'; "
            + "connect-src 'self'; object-src 'none'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'";
    }
}
