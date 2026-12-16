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
 * Тело запроса — URL-encoded (application/x-www-form-urlencoded),
 * метод POST, путь "/" (см. TranscriptServer.createContext("/", ...)).
 *
 * Отправка асинхронная: сообщения кладутся в ограниченную очередь
 * (BlockingQueue), отдельный поток-демон вычитывает и шлёт по HTTP.
 * Это нужно, чтобы вызов из обработчика HTTP-запроса (AsrHandler) или
 * из потока микрофона не блокировался на сетевых задержках.
 *
 * При переполнении очереди PARTIAL-сообщения вытесняются (они
 * перезаписываются в проекте 2), а RECOGNIZED — не теряются,
 * пока есть место; если очередь совсем забита — RECOGNIZED тоже
 * отбрасывается с предупреждением в лог.
 */
public final class TranscriptClient {

    public enum Kind { PARTIAL, RECOGNIZED }

    private static final int  QUEUE_CAPACITY   = 512;
    private static final int  CONNECT_TIMEOUT  = 3000;   // ms
    private static final int  READ_TIMEOUT     = 3000;   // ms
    private static final long RETRY_DELAY_MS   = 500;    // ms

    private static volatile TranscriptClient INSTANCE = null;

    private final String baseUrl;        // http://host:port
    private final String deviceName;     // имя «устройства» / клиента
    private final BlockingQueue<Msg> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private final Thread worker;
    private final AtomicLong sentOk     = new AtomicLong();
    private final AtomicLong sentFailed = new AtomicLong();
    private volatile boolean running = true;

    private TranscriptClient(String baseUrl, String deviceName) {
        this.baseUrl = baseUrl;
        this.deviceName = deviceName;
        this.worker = new Thread(this::runLoop, "transcript-client-worker");
        this.worker.setDaemon(true);
        this.worker.start();
    }

    public static synchronized TranscriptClient init(String baseUrl, String deviceName) {
        if (INSTANCE != null) {
            return INSTANCE;
        }
        INSTANCE = new TranscriptClient(baseUrl, deviceName);
        Log.info("TranscriptClient initialized → " + baseUrl + " (deviceName='" + deviceName + "')");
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

    public String getDeviceName() { return deviceName; }
    public String getBaseUrl()    { return baseUrl; }
    public long   getSentOk()     { return sentOk.get(); }
    public long   getSentFailed() { return sentFailed.get(); }

    // ------------------------------------------------------------
    //  Публичное API
    // ------------------------------------------------------------

    /** Отправить PARTIAL-сообщение (не блокирует). */
    public void sendPartial(String text) {
        enqueue(Kind.PARTIAL, text);
    }

    /** Отправить RECOGNIZED-сообщение (не блокирует). */
    public void sendRecognized(String text) {
        enqueue(Kind.RECOGNIZED, text);
    }

    private void enqueue(Kind kind, String text) {
        if (text == null) return;
        text = text.trim();
        if (text.isEmpty()) return;

        // Для PARTIAL: если очередь забита — выкидываем самый старый PARTIAL,
        // чтобы освободить место (RECOGNIZED не трогаем).
        if (kind == Kind.PARTIAL && queue.remainingCapacity() == 0) {
            // Пробуем убрать один PARTIAL из очереди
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

        boolean offered = queue.offer(new Msg(kind, text));
        if (!offered) {
            // Очередь всё ещё забита (все RECOGNIZED?) — отбрасываем.
            Log.warn("TranscriptClient: queue full, dropping " + kind + " (" + text.length() + " chars)");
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
                            + " (" + m.text.length() + " chars) → HTTP " + code);
                    return;
                }
                Log.warn("TranscriptClient: HTTP " + code + " on attempt " + attempt);
            } catch (IOException e) {
                Log.warn("TranscriptClient: IO error on attempt " + attempt
                        + ": " + e.getMessage());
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
        // PREFIX = PARTIAL | RECOGNIZED
        String prefix = m.kind == Kind.PARTIAL ? "PARTIAL" : "RECOGNIZED";
        // deviceName уже санитизирован в Config, но на всякий случай уберём скобки.
        String name = deviceName.replace('[', '_').replace(']', '_');
        return "[" + prefix + "][" + name + "]" + m.text;
    }

    private static final class Msg {
        final Kind kind;
        final String text;
        Msg(Kind kind, String text) {
            this.kind = kind;
            this.text = text;
        }
    }
}