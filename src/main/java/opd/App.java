package opd;

import java.nio.file.Path;
import opd.application.OpdService;
import opd.http.HttpApp;
import opd.infrastructure.persistence.FileStateRepository;

public final class App {
    private static final int DEFAULT_PORT = 8080;
    private static final Path DEFAULT_DATA_DIR = Path.of("data");
    private static final Path DEFAULT_WEB_DIR = Path.of("web");

    private App() {
    }

    public static void main(String[] args) throws Exception {
        Config config = parseConfig(args);
        OpdService service = new OpdService(new FileStateRepository(config.dataDir()));
        if (service.loadNotice() != null) {
            System.out.println("状态恢复提示: " + service.loadNotice());
        }
        HttpApp app = new HttpApp(config.port(), service, config.webDir());
        app.start();
        Runtime.getRuntime().addShutdownHook(new Thread(app::close, "opd-shutdown"));
        System.out.printf("OPD P4 listening on http://127.0.0.1:%d/ (data=%s)%n",
                app.port(), config.dataDir().toAbsolutePath());
    }

    private record Config(int port, Path dataDir, Path webDir) {
    }

    private static Config parseConfig(String[] args) {
        int port = DEFAULT_PORT;
        Path dataDir = DEFAULT_DATA_DIR;
        Path webDir = DEFAULT_WEB_DIR;
        for (int index = 0; index < args.length; index += 2) {
            if (index + 1 >= args.length) {
                throw usage();
            }
            String name = args[index];
            String value = args[index + 1];
            if ("--port".equals(name)) {
                port = parsePort(value);
            } else if ("--data-dir".equals(name)) {
                if (value.isBlank()) {
                    throw usage();
                }
                dataDir = Path.of(value);
            } else if ("--web-dir".equals(name)) {
                if (value.isBlank()) {
                    throw usage();
                }
                webDir = Path.of(value);
            } else {
                throw usage();
            }
        }
        return new Config(port, dataDir, webDir);
    }

    private static int parsePort(String text) {
        try {
            int port = Integer.parseInt(text);
            if (port >= 1 && port <= 65535) {
                return port;
            }
        } catch (NumberFormatException ignored) {
            // Report the same usage error for malformed and out-of-range ports.
        }
        throw usage();
    }

    private static IllegalArgumentException usage() {
        return new IllegalArgumentException(
                "用法：opd.App [--port 1..65535] [--data-dir 目录] [--web-dir 目录]");
    }
}
