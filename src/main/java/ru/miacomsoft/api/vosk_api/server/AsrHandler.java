package ru.miacomsoft.api.vosk_api.server;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import org.json.JSONObject;
import ru.miacomsoft.api.vosk_api.*;
import ru.miacomsoft.api.vosk_api.client.TranscriptClient;
import ru.miacomsoft.api.vosk_api.vosk.MultipartParser;
import ru.miacomsoft.api.vosk_api.vosk.VoskEngine;
import ru.miacomsoft.api.vosk_api.vosk.WavReader;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * POST /v1/tools/asr
 *
 * Вход:  multipart/form-data, поле "file" (обязательно) — WAV (PCM mono 16-bit 16kHz).
 * Выход: 200 { "text": "…" }
 *       400 { "error": { "message": "…" } } — bad request / invalid audio
 *       401 { "error": { "message": "unauthorized…" } }
 *       413 { "error": { "message": "request too large" } }
 *       500 { "error": { "message": "asr failed: …" } }
 *
 * CORS: открыт (клиент проекта 1 может быть на другом origin).
 * Auth: Authorization: Bearer <key> (или x-api-key).
 *
 * Интеграция с проектом 2:
 *   Если в config.json "forwardToTranscript": true, то после успешного
 *   распознавания текст отправляется на TranscriptServer как
 *   [RECOGNIZED][<deviceName>]text.
 */
public final class AsrHandler implements HttpHandler {

    @Override
    public void handle(HttpExchange ex) throws IOException {
        try {
            setCors(ex);
            String method = ex.getRequestMethod().toUpperCase();
            String path = ex.getRequestURI().getPath();
            Log.info("<<< ВХОДЯЩИЙ ЗАПРОС: " + method + " " + path);

            Log.info("Incoming request: " + method + " " + path);
            if ("OPTIONS".equals(method)) {
                Log.info("<<< CORS PREFLIGHT (OPTIONS)");
                emptyOk(ex);
                return;
            }
            if (!"POST".equals(method)) {
                writeError(ex, 405, "method not allowed");
                return;
            }

            if (!checkAuth(ex)) {
                writeError(ex, 401, "unauthorized: missing or invalid API key");
                return;
            }

            // Content-Type
            String contentType = ex.getRequestHeaders().getFirst("Content-Type");
            if (contentType == null || !contentType.toLowerCase().startsWith("multipart/form-data")) {
                writeError(ex, 400, "expected multipart/form-data");
                return;
            }
            String boundary = MultipartParser.extractBoundary(contentType);
            if (boundary == null || boundary.isEmpty()) {
                writeError(ex, 400, "missing multipart boundary");
                return;
            }

            // Body
            byte[] body;
            try (InputStream in = ex.getRequestBody()) {
                body = readAllBytesWithLimit(in, Config.get().getMaxBodyBytes());
            } catch (SizeLimitExceeded e) {
                writeError(ex, 413, "request body too large (max "
                        + Config.get().getMaxBodyBytes() + " bytes)");
                return;
            } catch (IOException e) {
                writeError(ex, 500, "read body failed: " + e.getMessage());
                return;
            }

            // Multipart
            Map<String, MultipartParser.Part> parts;
            try {
                parts = MultipartParser.parse(body, boundary);
            } catch (IOException e) {
                writeError(ex, 400, "invalid multipart: " + e.getMessage());
                return;
            }

            MultipartParser.Part file = parts.get("file");
            if (file == null || file.data.length == 0) {
                writeError(ex, 400, "missing or empty 'file' part");
                return;
            }

            // WAV → PCM
            byte[] pcm;
            try {
                pcm = WavReader.readPcm(file.data);
            } catch (IOException e) {
                writeError(ex, 400, "invalid audio: " + e.getMessage());
                return;
            }
            if (pcm.length < 2) {
                writeError(ex, 400, "empty audio after decoding");
                return;
            }

            // Vosk
            long t0 = System.nanoTime();
            String text;
            try {
                text = VoskEngine.transcribe(pcm);
            } catch (IOException e) {
                Log.warn("ASR failed: " + e.getMessage());
                writeError(ex, 500, "asr failed: " + e.getMessage());
                return;
            }
            double ms = (System.nanoTime() - t0) / 1_000_000.0;

            Log.info(String.format("ASR: %d bytes PCM (%.2f s audio) → %d chars, %.0f ms%s",
                    pcm.length,
                    pcm.length / 2.0 / VoskEngine.getSampleRate(),
                    text.length(),
                    ms,
                    file.filename == null ? "" : " [" + file.filename + "]"));

            // ---- Интеграция с проектом 2: пересылка результата ----
            forwardToTranscriptIfEnabled(text);

            // Response
            JSONObject resp = new JSONObject();
            resp.put("text", text);
            writeJson(ex, 200, resp);

        } catch (Throwable t) {
            Log.error("AsrHandler crash: " + t.getMessage(), t);
            try {
                if (ex.getResponseCode() < 0) {
                    writeError(ex, 500, "internal error: " + t.getMessage());
                }
            } catch (Exception ignored) {
                // заголовки уже отправлены — сделать ничего нельзя
            }
        }
    }

    /**
     * Если в конфиге включён forwardToTranscript и есть текст —
     * отправить его на TranscriptServer (проект 2) как RECOGNIZED.
     * Не блокирует: TranscriptClient кладёт сообщение в очередь.
     */
    private static void forwardToTranscriptIfEnabled(String text) {
        if (text == null || text.isEmpty()) return;
        Config cfg;
        try {
            cfg = Config.get();
        } catch (Exception e) {
            return;
        }
        if (!cfg.isForwardToTranscript()) return;

        TranscriptClient tc = TranscriptClient.get();
        if (tc == null) {
            Log.warn("forwardToTranscript=true, но TranscriptClient не инициализирован");
            return;
        }
        tc.sendRecognized(text);
        Log.debug("ASR → TranscriptServer: " + text.length() + " chars");
    }

    // ============================================================
    //  Auth
    // ============================================================

    private static boolean checkAuth(HttpExchange ex) {
        List<String> allowed = Config.get().getApiKeys();

        String key = extractKey(ex);
        if (key == null || key.isEmpty()) {
            return false;
        }
        if (allowed == null || allowed.isEmpty()) {
            return true; // принимаем любой непустой ключ
        }
        return allowed.contains(key);
    }

    private static String extractKey(HttpExchange ex) {
        String xKey = ex.getRequestHeaders().getFirst("x-api-key");
        if (xKey != null && !xKey.isBlank()) {
            return xKey.trim();
        }
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        if (auth != null && auth.length() > 7
                && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return auth.substring(7).trim();
        }
        return null;
    }

    // ============================================================
    //  HTTP helpers
    // ============================================================

    private static void setCors(HttpExchange ex) {
        ex.getResponseHeaders().set("Access-Control-Allow-Origin", "*");
        ex.getResponseHeaders().set("Access-Control-Allow-Methods", "POST, OPTIONS");
        ex.getResponseHeaders().set("Access-Control-Allow-Headers",
                "Content-Type, Authorization, x-api-key, Accept");
    }

    private static void emptyOk(HttpExchange ex) throws IOException {
        ex.sendResponseHeaders(204, -1);
        ex.close();
    }

    private static void writeJson(HttpExchange ex, int status, JSONObject obj) throws IOException {
        byte[] b = obj.toString().getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
        ex.close();
    }

    private static void writeError(HttpExchange ex, int status, String message) throws IOException {
        JSONObject inner = new JSONObject();
        inner.put("message", message == null ? "error" : message);
        JSONObject body = new JSONObject();
        body.put("error", inner);
        writeJson(ex, status, body);
    }

    // ============================================================
    //  Body reading with limit
    // ============================================================

    private static final class SizeLimitExceeded extends IOException {
        SizeLimitExceeded() {
            super("size limit exceeded");
        }
    }

    private static byte[] readAllBytesWithLimit(InputStream in, long limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        long total = 0;
        int n;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > limit) {
                throw new SizeLimitExceeded();
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }
}