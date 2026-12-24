package opd.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.Set;

public final class StaticFiles implements HttpHandler {
    private static final Set<String> ALLOWED_FILES = Set.of(
            "index.html",
            "favicon.svg",
            "styles.css",
            "js/api.js",
            "js/app.js",
            "js/dom.js",
            "js/labels.js",
            "js/components/clock-bar.js",
            "js/components/registration-panel.js",
            "js/components/pending-list.js",
            "js/components/source-queues.js",
            "js/components/final-queue.js",
            "js/components/patient-profile.js",
            "js/components/consultation-panel.js",
            "js/components/suspended-panel.js",
            "js/components/completed-panel.js",
            "js/components/audit-log.js",
            "js/components/dialogs.js",
            "js/components/demo-controls.js");
    private static final String SECURITY_POLICY =
            "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self'; "
                    + "connect-src 'self'; base-uri 'none'; frame-ancestors 'none'; "
                    + "form-action 'self'";

    private final Path root;
    private final Path realRoot;

    public StaticFiles(Path root) throws IOException {
        this.root = Objects.requireNonNull(root, "root").toAbsolutePath().normalize();
        this.realRoot = this.root.toRealPath();
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        try {
            if (!"GET".equals(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Allow", "GET");
                sendText(exchange, 405, "仅支持 GET");
                return;
            }
            String requested = exchange.getRequestURI().getPath();
            String relative = "/".equals(requested)
                    ? "index.html"
                    : requested.startsWith("/") ? requested.substring(1) : "";
            if (!ALLOWED_FILES.contains(relative)) {
                sendText(exchange, 404, "未找到资源");
                return;
            }

            Path candidate = root.resolve(relative).normalize();
            if (!candidate.startsWith(root) || !Files.isRegularFile(candidate)) {
                sendText(exchange, 404, "未找到资源");
                return;
            }
            Path realFile = candidate.toRealPath();
            if (!realFile.startsWith(realRoot)) {
                sendText(exchange, 404, "未找到资源");
                return;
            }

            byte[] body = Files.readAllBytes(realFile);
            exchange.getResponseHeaders().set("Content-Type", contentType(relative));
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
            exchange.getResponseHeaders().set("Content-Security-Policy", SECURITY_POLICY);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        } finally {
            exchange.close();
        }
    }

    private static String contentType(String relative) {
        if (relative.endsWith(".html")) {
            return "text/html; charset=utf-8";
        }
        if (relative.endsWith(".svg")) {
            return "image/svg+xml; charset=utf-8";
        }
        if (relative.endsWith(".css")) {
            return "text/css; charset=utf-8";
        }
        return "application/javascript; charset=utf-8";
    }

    private static void sendText(HttpExchange exchange, int status, String message)
            throws IOException {
        byte[] body = message.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(body);
        }
    }
}
