package ru.miacomsoft.api.vosk_api;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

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

        String text = ""
                + "Voice input (ASR) service\n"
                + "=========================\n"
                + "\n"
                + "Endpoints:\n"
                + "  POST /v1/tools/asr   — распознавание речи\n"
                + "                          multipart/form-data, поле \"file\" (WAV, PCM mono 16-bit 16 kHz)\n"
                + "  GET  /health         — статус сервиса\n"
                + "  GET  /               — эта справка\n"
                + "\n"
                + "Authorization: Bearer <api-key>\n"
                + "CORS: enabled\n";

        byte[] b = text.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        ex.sendResponseHeaders(200, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
        ex.close();
    }
}