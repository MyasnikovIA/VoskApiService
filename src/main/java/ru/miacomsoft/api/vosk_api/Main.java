package ru.miacomsoft.api.vosk_api;

import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.Executors;

public final class Main {

    private Main() {}

    public static void main(String[] args) {
        // ВАЖНО: Заставляем JNA (библиотеку для связи с нативным Vosk)
        // использовать UTF-8, иначе на Windows русские буквы превращаются в кракозябры.
        System.setProperty("jna.encoding", "UTF-8");

        Log.info("========================================");
        Log.info("  Voice input (ASR) service");
        Log.info("========================================");
        Log.info("  JVM: " + System.getProperty("java.version")
                + " (" + System.getProperty("java.vendor") + ")");
        Log.info("  OS:  " + System.getProperty("os.name")
                + " " + System.getProperty("os.version")
                + " / " + System.getProperty("os.arch"));
        Log.info("  user.dir: " + System.getProperty("user.dir"));

        try {
            Config.load(args);
        } catch (IOException e) {
            Log.error("Failed to load config: " + e.getMessage(), e);
            System.exit(1);
            return;
        }
        Config cfg = Config.get();

        Path configSource = cfg.getSourcePath();
        if (configSource == null) {
            Log.warn("Config source: <built-in defaults> "
                    + "(no config.json, no -Dconfig, no CLI argument)");
        } else {
            Log.info("Config source: " + configSource);
        }

        Path modelPath = resolveModelPath(cfg.getModelPath());
        Log.info("Vosk model path (resolved): " + modelPath);

        if (!Files.exists(modelPath)) {
            Log.error("Vosk model directory does not exist: " + modelPath);
            Log.error("Update \"modelPath\" in config.json — or pass -Dconfig=<path>.");
            Log.error("Model directories from project 3:");
            for (String s : Config.MODEL_SUGGESTIONS) {
                Log.error("  " + s);
            }
            System.exit(1);
        }
        if (!Files.isDirectory(modelPath)) {
            Log.error("Vosk model path is not a directory: " + modelPath);
            System.exit(1);
        }
        Log.info("Vosk model directory exists (" + humanSize(dirSize(modelPath)) + ")");

        try {
            VoskEngine.init(modelPath.toString(), cfg.getSampleRate());
        } catch (IOException e) {
            Log.error("Failed to initialize Vosk model: " + e.getMessage(), e);
            System.exit(1);
        }

        HttpServer server;
        try {
            server = HttpServer.create(new InetSocketAddress(cfg.getPort()), 0);
        } catch (IOException e) {
            Log.error("Failed to bind port " + cfg.getPort() + ": " + e.getMessage(), e);
            Log.error("Is another instance already running?");
            System.exit(1);
            return;
        }
        server.setExecutor(Executors.newCachedThreadPool());

        server.createContext("/v1/tools/asr", new AsrHandler());
        server.createContext("/health",       new HealthHandler());
        server.createContext("/",             new RootHandler());

        server.start();
        Log.info("========================================");
        Log.info("  Ready on http://127.0.0.1:" + cfg.getPort());
        Log.info("  POST /v1/tools/asr  — распознавание речи");
        Log.info("  GET  /health        — статус");
        Log.info("  GET  /              — справка");
        Log.info("========================================");

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            Log.info("Shutting down...");
            try {
                server.stop(0);
            } catch (Exception ignored) {}
            VoskEngine.close();
            Log.info("Stopped.");
        }, "asr-shutdown"));
    }

    private static Path resolveModelPath(String raw) {
        if (raw == null || raw.isBlank()) {
            raw = Config.DEFAULT_MODEL_PATH;
        }
        Path p = Paths.get(raw);
        if (!p.isAbsolute()) {
            p = Paths.get(System.getProperty("user.dir", ".")).resolve(p);
        }
        return p.normalize().toAbsolutePath();
    }

    private static long dirSize(Path dir) {
        try (var stream = Files.walk(dir)) {
            return stream
                    .filter(Files::isRegularFile)
                    .mapToLong(p -> {
                        try {
                            return Files.size(p);
                        } catch (IOException e) {
                            return 0L;
                        }
                    })
                    .sum();
        } catch (IOException e) {
            return 0L;
        }
    }

    private static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format("%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format("%.1f MB", mb);
        return String.format("%.2f GB", mb / 1024.0);
    }
}