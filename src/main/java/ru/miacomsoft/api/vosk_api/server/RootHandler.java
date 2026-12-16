package ru.miacomsoft.api.vosk_api.server;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import ru.miacomsoft.api.vosk_api.Config;
import ru.miacomsoft.api.vosk_api.client.TranscriptClient;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * GET /  — краткая справка о сервисе.
 */
public final class RootHandler implements HttpHandler {

    @Override
    public void handle(HttpExchange ex) throws IOException {
        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");

        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(405, -1);
            ex.close();
            return;
        }

        StringBuilder sb = new StringBuilder();
        sb.append("Voice input (ASR) service\n");
        sb.append("=========================\n");
        sb.append("\n");
        sb.append("Endpoints:\n");
        sb.append("  POST /v1/tools/asr   — распознавание речи\n");
        sb.append("                          multipart/form-data, поле \"file\" (WAV, PCM mono 16-bit 16 kHz)\n");
        sb.append("  GET  /health         — статус сервиса\n");
        sb.append("  GET  /               — эта справка\n");
        sb.append("\n");
        sb.append("Authorization: Bearer <api-key>\n");
        sb.append("CORS: enabled\n");

        // ---- Информация об интеграции с проектом 2 ----
        try {
            Config cfg = Config.get();
            sb.append("\n");
            sb.append("Transcript integration (project 2):\n");
            sb.append("  deviceName:           ").append(cfg.getDeviceName()).append("\n");
            sb.append("  transcriptServerUrl:  ").append(cfg.getTranscriptServerUrl()).append("\n");
            sb.append("  forwardToTranscript:  ").append(cfg.isForwardToTranscript()).append("\n");
            sb.append("  microphoneEnabled:    ").append(cfg.isMicrophoneEnabled()).append("\n");

            TranscriptClient tc = TranscriptClient.get();
            if (tc != null) {
                sb.append("  client:               active")
                        .append(" (sentOk=").append(tc.getSentOk())
                        .append(", sentFailed=").append(tc.getSentFailed())
                        .append(")\n");
            } else {
                sb.append("  client:               disabled\n");
            }

            sb.append("\n");
            sb.append("How it works:\n");
            sb.append("  • If forwardToTranscript=true, every successful POST /v1/tools/asr\n");
            sb.append("    result is also sent to TranscriptServer as\n");
            sb.append("      [RECOGNIZED][<deviceName>]<text>\n");
            sb.append("  • If microphoneEnabled=true, this service captures the local\n");
            sb.append("    microphone, recognizes speech in real time via Vosk and sends\n");
            sb.append("      [PARTIAL][<deviceName>]<text>\n");
            sb.append("      [RECOGNIZED][<deviceName>]<text>\n");
            sb.append("    to TranscriptServer.\n");
        } catch (Exception ignored) {
            // Config ещё не загружен — не критично
        }

        String text = sb.toString();
        byte[] b = text.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        ex.sendResponseHeaders(200, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
        ex.close();
    }
}