package ru.miacomsoft.api.vosk_api;

import ru.miacomsoft.api.vosk_api.client.TranscriptClient;
import ru.miacomsoft.api.vosk_api.device.AudioSource;
import ru.miacomsoft.api.vosk_api.device.AudioSources;
import ru.miacomsoft.api.vosk_api.device.WasapiLoopback;
import ru.miacomsoft.api.vosk_api.device.WasapiProcessLoopback;
import ru.miacomsoft.api.vosk_api.device.WindowsVersion;
import ru.miacomsoft.api.vosk_api.gui.GuiApp;
import ru.miacomsoft.api.vosk_api.server.ServerManager;
import ru.miacomsoft.api.vosk_api.vosk.VoskEngine;

import javax.swing.SwingUtilities;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Точка входа.
 *
 * Режимы:
 *   • СЕРВЕРНЫЙ — если в командной строке передан хотя бы один аргумент
 *     (путь к config.json или --key=value оверрайды).
 *     Запускает headless-сервис (HTTP + опционально захват звука).
 *     Модель Vosk загружается сразу при старте.
 *
 *   • GUI — если аргументов нет вообще.
 *     Открывает Swing-окно (GuiApp), в котором модель Vosk тоже
 *     загружается сразу при старте (в фоне) и перезагружается при
 *     изменении пути.
 *
 * Доступность источников звука зависит от ОС:
 *   • Windows 10 2004+ (build ≥ 19041): MIC + LOOPBACK + PROCESS
 *   • Windows 8/10 <2004:               MIC + LOOPBACK
 *   • Linux / macOS:                    MIC (Monitor of … / BlackHole)
 */
public final class Main {

    private Main() {}

    public static void main(String[] args) {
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

        logPlatformCapabilities();

        boolean serverMode = args != null && args.length > 0;
        Log.info("  Mode: " + (serverMode
                ? "SERVER (args present: " + args.length + ")"
                : "GUI (no args)"));

        try {
            Config.load(args);
        } catch (IOException e) {
            Log.error("Failed to load config: " + e.getMessage(), e);
            System.exit(1);
            return;
        }

        if (serverMode) {
            runServerMode();
        } else {
            runGuiMode();
        }
    }

    private static void logPlatformCapabilities() {
        if (!WindowsVersion.isWindows()) {
            Log.info("  Platform: " + System.getProperty("os.name")
                    + " — WASAPI loopback / process-loopback недоступны.");
            Log.info("  Available sources: MIC (javax.sound.sampled), "
                    + "включая Monitor of … / BlackHole.");
            return;
        }
        int build = WindowsVersion.getBuildNumber();
        Log.info("  Platform: Windows build " + build);
        Log.info("  Device loopback (WASAPI): "
                + (WasapiLoopback.isSupported() ? "supported" : "not supported"));
        Log.info("  Process loopback (Win10 2004+): "
                + (WindowsVersion.supportsProcessLoopback() ? "supported" : "not supported"));
    }

    // ============================================================
    //  Серверный режим (headless)
    // ============================================================

    private static void runServerMode() {
        Config cfg = Config.get();

        Path configSource = cfg.getSourcePath();
        if (configSource == null) {
            Log.warn("Config source: <built-in defaults> "
                    + "(no config.json, no -Dconfig, no CLI argument)");
        } else {
            Log.info("Config source: " + configSource);
        }

        Log.info("Device name:          " + cfg.getDeviceName());
        Log.info("Transcript server:    " + cfg.getTranscriptServerUrl());
        Log.info("Forward to transcript:" + cfg.isForwardToTranscript());
        Log.info("Audio capture enabled:" + cfg.isMicrophoneEnabled());
        Log.info("Server enabled:       " + cfg.isServerEnabled());
        Log.info("Audio source:         '" + cfg.getAudioDevice() + "'");
        Log.info("Model path (config):  " + cfg.getModelPath());

        if (!cfg.isServerEnabled() && !cfg.isMicrophoneEnabled()) {
            Log.warn("Nothing to do: serverEnabled=false and microphoneEnabled=false");
            return;
        }

        // ---- Проверка доступности выбранного источника на этой ОС ----
        if (cfg.isMicrophoneEnabled()) {
            String audioSpec = cfg.getAudioDevice();
            if (audioSpec != null && audioSpec.startsWith("process:")
                    && !WindowsVersion.supportsProcessLoopback()) {
                Log.error("Audio source '" + audioSpec + "' requires "
                        + "Application Loopback API (Windows 10 2004+ / build "
                        + WindowsVersion.MIN_BUILD_PROCESS_LOOPBACK + "+).");
                Log.error("This OS is: " + System.getProperty("os.name")
                        + " / build " + WindowsVersion.getBuildNumber());
                Log.error("Use MIC or (on Windows) LOOPBACK instead — "
                        + "update audioDevice in config.json.");
                System.exit(1);
            }
            if (audioSpec != null && audioSpec.startsWith("loopback:")
                    && !WasapiLoopback.isSupported()) {
                Log.error("Audio source '" + audioSpec + "' requires WASAPI loopback "
                        + "(Windows).");
                Log.error("This OS is: " + System.getProperty("os.name"));
                Log.error("Use MIC (e.g. 'Monitor of ...' on Linux, "
                        + "BlackHole on macOS) — update audioDevice in config.json.");
                System.exit(1);
            }
        }

        // ---- Модель Vosk: загрузка при старте ----
        Path modelPath = resolveModelPath(cfg.getModelPath());
        Log.info("Vosk model path (resolved): " + modelPath);

        if (!Files.exists(modelPath)) {
            Log.error("Vosk model directory does not exist: " + modelPath);
            Log.error("Update \"modelPath\" in config.json — or pass --modelPath=<path>.");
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
        if (Log.isDebugEnabled()) {
            Log.debug("[model] directory: " + modelPath
                    + " (" + humanSize(dirSize(modelPath)) + ")");
        }

        try {
            long t0 = System.nanoTime();
            VoskEngine.init(modelPath.toString(), cfg.getSampleRate());
            double ms = (System.nanoTime() - t0) / 1_000_000.0;
            Log.info(String.format("[model] ready: %s (%.0f ms)",
                    modelPath.getFileName(), ms));
        } catch (IOException e) {
            Log.error("Failed to initialize Vosk model: " + e.getMessage(), e);
            System.exit(1);
        }

        // TranscriptClient — если пересылаем или захватываем звук
        if (cfg.isForwardToTranscript() || cfg.isMicrophoneEnabled()) {
            TranscriptClient.init(cfg.getTranscriptServerUrl(), cfg.getDeviceName());
        } else {
            Log.info("TranscriptClient disabled "
                    + "(forwardToTranscript=false, microphoneEnabled=false)");
        }

        // Источник звука (MIC / LOOPBACK / PROCESS) — если включён
        AudioSource source = null;
        if (cfg.isMicrophoneEnabled()) {
            try {
                source = AudioSources.createFromConfigString(
                        cfg.getAudioDevice(), cfg.getSampleRate());
                source.start();
                Log.info("AudioSource started: type=" + describeSourceType(source)
                        + ", spec='" + cfg.getAudioDevice() + "'");
            } catch (Throwable t) {
                Log.error("Failed to start audio source: " + t.getMessage(), t);
                TranscriptClient.close();
                System.exit(1);
                return;
            }
        }

        // HTTP-сервер — если включён
        ServerManager serverManager = new ServerManager();
        if (cfg.isServerEnabled()) {
            try {
                serverManager.start(cfg.getPort());
            } catch (IOException e) {
                Log.error("Failed to start HTTP server: " + e.getMessage(), e);
                if (source != null) try { source.stop(); } catch (Exception ignored) {}
                TranscriptClient.close();
                System.exit(1);
                return;
            }
        }

        Log.info("========================================");
        if (cfg.isServerEnabled()) {
            Log.info("  HTTP server ready on http://127.0.0.1:" + cfg.getPort());
            Log.info("  POST /v1/tools/asr  — распознавание речи");
            Log.info("  GET  /health        — статус");
            Log.info("  GET  /              — справка");
        }
        if (cfg.isMicrophoneEnabled()) {
            Log.info("  Audio capture active");
            Log.info("  → " + cfg.getTranscriptServerUrl()
                    + " as '" + cfg.getDeviceName() + "'");
        }
        Log.info("========================================");

        final AudioSource sourceRef = source;
        final ServerManager serverRef = serverManager;
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            Log.info("Shutting down...");
            if (sourceRef != null) try { sourceRef.stop(); } catch (Exception ignored) {}
            if (serverRef != null) try { serverRef.stop(); } catch (Exception ignored) {}
            TranscriptClient.close();
            VoskEngine.close();
            Log.info("Stopped.");
        }, "asr-shutdown"));
    }

    private static String describeSourceType(AudioSource source) {
        if (source instanceof WasapiProcessLoopback) return "PROCESS";
        if (source instanceof WasapiLoopback)        return "LOOPBACK";
        return "MIC";
    }

    // ============================================================
    //  GUI-режим
    // ============================================================

    private static void runGuiMode() {
        Log.info("Launching GUI...");
        SwingUtilities.invokeLater(() -> {
            try {
                GuiApp app = new GuiApp();
                app.setVisible(true);
            } catch (Throwable t) {
                Log.error("Failed to launch GUI: " + t.getMessage(), t);
                System.exit(1);
            }
        });
    }

    // ============================================================
    //  Helpers
    // ============================================================

    public static Path resolveModelPath(String raw) {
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
                        try { return Files.size(p); }
                        catch (IOException e) { return 0L; }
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