package ru.miacomsoft.api.vosk_api.server;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import org.json.JSONObject;
import ru.miacomsoft.api.vosk_api.Config;
import ru.miacomsoft.api.vosk_api.client.TranscriptClient;
import ru.miacomsoft.api.vosk_api.device.WasapiLoopback;
import ru.miacomsoft.api.vosk_api.device.WindowsVersion;
import ru.miacomsoft.api.vosk_api.vosk.VoskEngine;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * GET /health
 *
 * 200 { "status": "ok", "ready": true, "sampleRate": 16000, "activeRequests": 0,
 *       "port": 8087,
 *       "platform": {
 *         "os": "Windows 11",
 *         "windows": true,
 *         "windowsBuild": 22631,
 *         "deviceLoopback": true,
 *         "processLoopback": true
 *       },
 *       "transcript": {
 *         "enabled": true,
 *         "deviceName": "...",
 *         "serverUrl": "http://localhost:8080",
 *         "forwardToTranscript": true,
 *         "microphoneEnabled": false,
 *         "audioDevice": "loopback:{0.0.0.00000000}.{...}",
 *         "sentOk": 12,
 *         "sentFailed": 0
 *       } }
 *
 * 503 { "status": "not ready", "ready": false, ... }
 */
public final class HealthHandler implements HttpHandler {

    @Override
    public void handle(HttpExchange ex) throws IOException {
        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");

        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(405, -1);
            ex.close();
            return;
        }

        boolean ready = VoskEngine.isReady();
        JSONObject resp = new JSONObject();
        resp.put("status", ready ? "ok" : "not ready");
        resp.put("ready", ready);
        resp.put("sampleRate", VoskEngine.getSampleRate());
        resp.put("activeRequests", VoskEngine.getActiveRequests());

        // ---- Платформа ----
        JSONObject platform = new JSONObject();
        platform.put("os", System.getProperty("os.name", "?"));
        platform.put("osVersion", System.getProperty("os.version", "?"));
        platform.put("arch", System.getProperty("os.arch", "?"));
        boolean win = WindowsVersion.isWindows();
        platform.put("windows", win);
        platform.put("windowsBuild", win ? WindowsVersion.getBuildNumber() : -1);
        platform.put("deviceLoopback", WasapiLoopback.isSupported());
        platform.put("processLoopback", WindowsVersion.supportsProcessLoopback());
        resp.put("platform", platform);

        Config cfg = null;
        try {
            cfg = Config.get();
        } catch (Exception ignored) {}

        if (cfg != null) {
            resp.put("port", cfg.getPort());

            JSONObject tr = new JSONObject();
            boolean clientActive = TranscriptClient.get() != null;
            tr.put("enabled", clientActive);
            tr.put("deviceName", cfg.getDeviceName());
            tr.put("serverUrl", cfg.getTranscriptServerUrl());
            tr.put("forwardToTranscript", cfg.isForwardToTranscript());
            tr.put("microphoneEnabled", cfg.isMicrophoneEnabled());
            tr.put("audioDevice", cfg.getAudioDevice());

            TranscriptClient tc = TranscriptClient.get();
            if (tc != null) {
                tr.put("sentOk", tc.getSentOk());
                tr.put("sentFailed", tc.getSentFailed());
            }
            resp.put("transcript", tr);
        }

        byte[] b = resp.toString().getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(ready ? 200 : 503, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
        ex.close();
    }
}