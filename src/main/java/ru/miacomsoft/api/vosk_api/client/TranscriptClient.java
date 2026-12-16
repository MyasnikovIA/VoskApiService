package ru.miacomsoft.api.vosk_api.client;

import ru.miacomsoft.api.vosk_api.Log;

import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Клиент для отправки сообщений на TranscriptServer (Server_message.git).
 *
 * Формат сообщения (как его ждёт TranscriptHandler в проекте 2):
 *   [PARTIAL][<deviceName>]<text>
 *   [RECOGNIZED][<deviceName>]<text>
 *
 * ВАЖНО (многоканальный режим):
 *   • Один TranscriptClient обслуживает ВСЕ каналы (одна очередь + один
 *     HTTP-воркер).
 *   • deviceName передаётся НА УРОВНЕ СООБЩЕНИЯ — каждый канал шлёт под
 *     своим именем:
 *        tc.sendRecognized(text, "room-1");
 *        tc.sendRecognized(text, "room-2");
 *   • Старые методы без deviceName используют defaultDeviceName,
 *     заданный при init(...) — для одиночного режима и AsrHandler.
 *
 * Тело запроса — URL-encoded (application/x-www-form-urlencoded),
 * метод POST, путь "/".
 *
 * Отправка асинхронная: сообщения кладутся в ограниченную очередь
 * (BlockingQueue), отдельный поток-демон вычитывает и шлёт по HTTP.
 */
public final class TranscriptClient {

    public enum Kind { PARTIAL, RECOGNIZED }

    private static final int  QUEUE_CAPACITY   = 1024;
    private static final int  CONNECT_TIMEOUT  = 3000;   // ms
    private static final int  READ_TIMEOUT     = 3000;   // ms
    private static final long RETRY_DELAY_MS   = 500;    // ms

    private static volatile TranscriptClient INSTANCE = null;

    private final String baseUrl;              // http://host:port
    private final String defaultDeviceName;    // для старых методов без имени
    private final BlockingQueue<Msg> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private final Thread worker;
    private final AtomicLong sentOk     = new AtomicLong();
    private final AtomicLong sentFailed = new AtomicLong();
    private volatile boolean running = true;

    private TranscriptClient(String baseUrl, String defaultDeviceName) {
        this.baseUrl = baseUrl;
        this.defaultDeviceName = defaultDeviceName == null ? "" : defaultDeviceName;
        this.worker = new Thread(this::runLoop, "transcript-client-worker");
        this.worker.setDaemon(true);
        this.worker.start();
    }

    public static synchronized TranscriptClient init(String baseUrl, String deviceName) {
        if (INSTANCE != null) {
            return INSTANCE;
        }
        INSTANCE = new TranscriptClient(baseUrl, deviceName);
        Log.info("TranscriptClient initialized → " + baseUrl
                + " (defaultDeviceName='" + deviceName + "')");
        return INSTANCE;
    }

    public static TranscriptClient get() {
        return INSTANCE;
    }

    public static synchronized void close() {
        TranscriptClient c = INSTANCE;
        if (c != null) {
            c.running = false;
            c.worker.interrupt();
            INSTANCE = null;
        }
    }

    public String getDeviceName()    { return defaultDeviceName; }
    public String getBaseUrl()       { return baseUrl; }
    public long   getSentOk()        { return sentOk.get(); }
    public long   getSentFailed()    { return sentFailed.get(); }

    // ------------------------------------------------------------
    //  Публичное API
    // ------------------------------------------------------------

    /** Отправить PARTIAL под defaultDeviceName. */
    public void sendPartial(String text) {
        sendPartial(text, defaultDeviceName);
    }

    /** Отправить PARTIAL под указанным deviceName (многоканальный режим). */
    public void sendPartial(String text, String deviceName) {
        enqueue(Kind.PARTIAL, text, deviceName);
    }

    /** Отправить RECOGNIZED под defaultDeviceName. */
    public void sendRecognized(String text) {
        sendRecognized(text, defaultDeviceName);
    }

    /** Отправить RECOGNIZED под указанным deviceName (многоканальный режим). */
    public void sendRecognized(String text, String deviceName) {
        enqueue(Kind.RECOGNIZED, text, deviceName);
    }

    private void enqueue(Kind kind, String text, String deviceName) {
        if (text == null) return;
        text = text.trim();
        if (text.isEmpty()) return;

        String name = (deviceName == null || deviceName.isBlank())
                ? defaultDeviceName
                : deviceName;

        // Для PARTIAL: если очередь забита — выкидываем самый старый PARTIAL,
        // чтобы освободить место (RECOGNIZED не трогаем).
        if (kind == Kind.PARTIAL && queue.remainingCapacity() == 0) {
            Msg toRemove = null;
            for (Msg m : queue) {
                if (m.kind == Kind.PARTIAL) {
                    toRemove = m;
                    break;
                }
            }
            if (toRemove != null) {
                queue.remove(toRemove);
            }
        }

        boolean offered = queue.offer(new Msg(kind, text, name));
        if (!offered) {
            Log.warn("TranscriptClient: queue full, dropping " + kind
                    + " [" + name + "] (" + text.length() + " chars)");
            sentFailed.incrementAndGet();
        }
    }

    // ------------------------------------------------------------
    //  Worker
    // ------------------------------------------------------------

    private void runLoop() {
        while (running) {
            try {
                Msg m = queue.poll(500, TimeUnit.MILLISECONDS);
                if (m == null) continue;
                sendBlocking(m);
            } catch (InterruptedException e) {
                if (!running) return;
            } catch (Throwable t) {
                Log.warn("TranscriptClient worker error: " + t.getMessage());
            }
        }
    }

    private void sendBlocking(Msg m) {
        String payload = formatPayload(m);
        String encoded;
        try {
            encoded = URLEncoder.encode(payload, StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            Log.warn("TranscriptClient: encode failed: " + e.getMessage());
            sentFailed.incrementAndGet();
            return;
        }

        byte[] body = encoded.getBytes(StandardCharsets.UTF_8);

        // Пытаемся отправить, при ошибке — 1 ретрай.
        for (int attempt = 1; attempt <= 2; attempt++) {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(baseUrl + "/");
                conn = (HttpURLConnection) url.openConnection();
                conn.setRequestMethod("POST");
                conn.setConnectTimeout(CONNECT_TIMEOUT);
                conn.setReadTimeout(READ_TIMEOUT);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type",
                        "application/x-www-form-urlencoded; charset=UTF-8");
                conn.setRequestProperty("Content-Length", String.valueOf(body.length));
                conn.setFixedLengthStreamingMode(body.length);

                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body);
                }

                int code = conn.getResponseCode();
                if (code >= 200 && code < 300) {
                    sentOk.incrementAndGet();
                    Log.debug("TranscriptClient: sent " + m.kind
                            + " [" + m.deviceName + "] (" + m.text.length()
                            + " chars) → HTTP " + code);
                    return;
                }
                Log.warn("TranscriptClient: HTTP " + code + " on attempt " + attempt
                        + " [" + m.deviceName + "]");
            } catch (IOException e) {
                Log.warn("TranscriptClient: IO error on attempt " + attempt
                        + " [" + m.deviceName + "]: " + e.getMessage());
            } finally {
                if (conn != null) conn.disconnect();
            }

            // Пауза перед повтором
            if (attempt < 2) {
                try {
                    Thread.sleep(RETRY_DELAY_MS);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    sentFailed.incrementAndGet();
                    return;
                }
            }
        }
        sentFailed.incrementAndGet();
    }

    private String formatPayload(Msg m) {
        // Формат: [PREFIX][deviceName]text
        String prefix = m.kind == Kind.PARTIAL ? "PARTIAL" : "RECOGNIZED";
        String name = m.deviceName.replace('[', '_').replace(']', '_');
        return "[" + prefix + "][" + name + "]" + m.text;
    }

    private static final class Msg {
        final Kind   kind;
        final String text;
        final String deviceName;
        Msg(Kind kind, String text, String deviceName) {
            this.kind = kind;
            this.text = text;
            this.deviceName = deviceName;
        }
    }
}