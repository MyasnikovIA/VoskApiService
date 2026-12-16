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
import java.util.ArrayList;
import java.util.List;

/**
 * Точка входа.
 *
 * Серверный режим (есть аргументы):
 *   • если в config.json есть массив "channels" с включёнными карточками —
 *     запускается MultiChannelManager (каждый канал = свой VoskEngine-инстанс
 *     + свой AudioSource + своё deviceName);
 *   • иначе используется старый одиночный режим (microphoneEnabled).
 *
 * GUI-режим (нет аргументов): GuiApp с карточками каналов.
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

        boolean hasChannels = cfg.hasEnabledChannels();

        Log.info("Device name (global):  " + cfg.getDeviceName());
        Log.info("Transcript server:     " + cfg.getTranscriptServerUrl());
        Log.info("Forward to transcript: " + cfg.isForwardToTranscript());
        Log.info("Server enabled:        " + cfg.isServerEnabled());
        Log.info("Channels configured:   " + cfg.getChannels().size()
                + " (enabled=" + countEnabledChannels(cfg) + ")");

        if (!cfg.isServerEnabled() && !cfg.isMicrophoneEnabled() && !hasChannels) {
            Log.warn("Nothing to do: serverEnabled=false, microphoneEnabled=false, channels empty");
            return;
        }

        // ---- Проверка доступности источников на этой ОС ----
        if (hasChannels) {
            for (ChannelConfig ch : cfg.getChannels()) {
                if (!ch.enabled) continue;
                validateAudioDevice(ch.audioDevice, "channel '" + ch.deviceName + "'");
                Path mp = resolveModelPath(ch.modelPath);
                if (!Files.isDirectory(mp)) {
                    Log.error("Channel '" + ch.deviceName
                            + "': Vosk model directory does not exist: " + mp);
                    System.exit(1);
                }
            }
        } else if (cfg.isMicrophoneEnabled()) {
            validateAudioDevice(cfg.getAudioDevice(), "single microphone");
        }

        // ---- Модель Vosk для HTTP-сервера (статический движок) ----
        if (cfg.isServerEnabled()) {
            Path modelPath = resolveModelPath(cfg.getModelPath());
            Log.info("Vosk model path (HTTP, resolved): " + modelPath);

            if (!Files.exists(modelPath)) {
                Log.error("Vosk model directory does not exist: " + modelPath);
                Log.error("Update \"modelPath\" in config.json — or pass --modelPath=<path>.");
                for (String s : Config.MODEL_SUGGESTIONS) {
                    Log.error("  " + s);
                }
                System.exit(1);
            }
            if (!Files.isDirectory(modelPath)) {
                Log.error("Vosk model path is not a directory: " + modelPath);
                System.exit(1);
            }
            try {
                long t0 = System.nanoTime();
                VoskEngine.init(modelPath.toString(), cfg.getSampleRate());
                double ms = (System.nanoTime() - t0) / 1_000_000.0;
                Log.info(String.format("[model] HTTP ready: %s (%.0f ms)",
                        modelPath.getFileName(), ms));
            } catch (IOException e) {
                Log.error("Failed to initialize Vosk model: " + e.getMessage(), e);
                System.exit(1);
            }
        }

        // ---- TranscriptClient ----
        if (cfg.isForwardToTranscript() || cfg.isMicrophoneEnabled() || hasChannels) {
            TranscriptClient.init(cfg.getTranscriptServerUrl(), cfg.getDeviceName());
        } else {
            Log.info("TranscriptClient disabled");
        }

        // ---- Многоканальный или одиночный захват звука ----
        MultiChannelManager multiManager = null;
        AudioSource singleSource = null;

        if (hasChannels) {
            multiManager = new MultiChannelManager(cfg.getSampleRate());
            int started = multiManager.start(cfg.getChannels());
            if (started == 0) {
                Log.error("No channels started — see log above");
                TranscriptClient.close();
                System.exit(1);
            }
            Log.info("MultiChannelManager started " + started + " channel(s)");
        } else if (cfg.isMicrophoneEnabled()) {
            try {
                singleSource = AudioSources.createFromConfigString(
                        cfg.getAudioDevice(), cfg.getSampleRate());
                singleSource.start();
                Log.info("AudioSource started: type=" + describeSourceType(singleSource)
                        + ", spec='" + cfg.getAudioDevice() + "'");
            } catch (Throwable t) {
                Log.error("Failed to start audio source: " + t.getMessage(), t);
                TranscriptClient.close();
                System.exit(1);
                return;
            }
        }

        // ---- HTTP-сервер ----
        ServerManager serverManager = new ServerManager();
        if (cfg.isServerEnabled()) {
            try {
                serverManager.start(cfg.getPort());
            } catch (IOException e) {
                Log.error("Failed to start HTTP server: " + e.getMessage(), e);
                if (multiManager != null) try { multiManager.stop(); } catch (Exception ignored) {}
                if (singleSource != null) try { singleSource.stop(); } catch (Exception ignored) {}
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
        if (hasChannels) {
            Log.info("  Multi-channel capture active: "
                    + countEnabledChannels(cfg) + " channel(s)");
        } else if (cfg.isMicrophoneEnabled()) {
            Log.info("  Audio capture active");
        }
        Log.info("========================================");

        final MultiChannelManager fMulti = multiManager;
        final AudioSource fSource = singleSource;
        final ServerManager fServer = serverManager;

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            Log.info("Shutting down...");
            if (fMulti != null) try { fMulti.stop(); } catch (Exception ignored) {}
            if (fSource != null) try { fSource.stop(); } catch (Exception ignored) {}
            if (fServer != null) try { fServer.stop(); } catch (Exception ignored) {}
            TranscriptClient.close();
            VoskEngine.close();
            Log.info("Stopped.");
        }, "asr-shutdown"));
    }

    private static void validateAudioDevice(String audioSpec, String what) {
        if (audioSpec == null) return;
        if (audioSpec.startsWith("process:")
                && !WindowsVersion.supportsProcessLoopback()) {
            Log.error(what + ": audio source '" + audioSpec + "' requires "
                    + "Application Loopback API (Windows 10 2004+ / build "
                    + WindowsVersion.MIN_BUILD_PROCESS_LOOPBACK + "+).");
            System.exit(1);
        }
        if (audioSpec.startsWith("loopback:")
                && !WasapiLoopback.isSupported()) {
            Log.error(what + ": audio source '" + audioSpec + "' requires WASAPI loopback (Windows).");
            System.exit(1);
        }
    }

    private static int countEnabledChannels(Config cfg) {
        int n = 0;
        for (ChannelConfig c : cfg.getChannels()) {
            if (c.enabled) n++;
        }
        return n;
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
}