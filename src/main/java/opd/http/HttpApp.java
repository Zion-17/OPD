package opd.http;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import opd.application.OpdService;

public final class HttpApp implements AutoCloseable {
    private final HttpServer server;
    private final ExecutorService executor;

    public HttpApp(int port, OpdService service, Path webRoot) throws IOException {
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("端口范围是 0..65535");
        }
        Objects.requireNonNull(service, "service");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        AtomicInteger threadIndex = new AtomicInteger();
        executor = Executors.newFixedThreadPool(8, runnable -> {
            Thread thread = new Thread(runnable,
                    "opd-http-" + threadIndex.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
        server.setExecutor(executor);
        int actualPort = server.getAddress().getPort();
        server.createContext("/api", new ApiHandler(service, actualPort));
        server.createContext("/", new StaticFiles(webRoot));
    }

    public void start() {
        server.start();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
