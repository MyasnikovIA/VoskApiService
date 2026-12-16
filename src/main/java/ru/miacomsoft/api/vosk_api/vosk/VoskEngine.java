package ru.miacomsoft.api.vosk_api.vosk;

import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;
import ru.miacomsoft.api.vosk_api.Config;
import ru.miacomsoft.api.vosk_api.Log;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Обёртка над Vosk.
 *
 * Два режима использования:
 *   1. СТАТИЧЕСКИЙ «HTTP-ДВИЖОК» — один экземпляр для однократного
 *      распознавания POST /v1/tools/asr:
 *        VoskEngine.init(modelPath, rate);
 *        String text = VoskEngine.transcribe(pcm);
 *        VoskEngine.Stream s = VoskEngine.newStream(); // ← static
 *        VoskEngine.close();
 *
 *   2. ЭКЗЕМПЛЯРЫ (createInstance) — для многоканального захвата звука.
 *      Каждый экземпляр загружает СВОЮ копию модели, даже если путь
 *      совпадает с другим экземпляром.
 *
 *      VoskEngine engine = VoskEngine.createInstance(modelPath, rate);
 *      try (VoskEngine.Stream stream = engine.createStream()) { ... }
 *      engine.closeInstance();
 */
public final class VoskEngine {

    public static final int MAX_SECONDS = 120;

    // ---- Статический «HTTP-движок» ----
    private static volatile VoskEngine httpInstance;
    private static final AtomicInteger activeRequests = new AtomicInteger();

    // ---- Экземпляр ----
    private final Model model;
    private final int sampleRate;
    private final String modelPath;
    private volatile boolean closed = false;

    private VoskEngine(String modelPath, int rate) throws IOException {
        Path path = Paths.get(modelPath);
        if (!Files.isDirectory(path)) {
            throw new IOException("Vosk model directory not found: " + path.toAbsolutePath());
        }
        long t0 = System.nanoTime();
        Log.info("Loading Vosk model from: " + path.toAbsolutePath());
        this.model = new Model(path.toString());
        this.sampleRate = rate;
        this.modelPath = path.toAbsolutePath().toString();
        double sec = (System.nanoTime() - t0) / 1_000_000_000.0;
        Log.info(String.format("Vosk model loaded in %.2f sec (sampleRate=%d, path=%s)",
                sec, sampleRate, this.modelPath));
    }

    // ============================================================
    //  Статический HTTP-API (для AsrHandler / HealthHandler / Main / GuiApp)
    // ============================================================

    public static synchronized void init(String modelPath, int rate) throws IOException {
        if (httpInstance != null && !httpInstance.closed) return;
        httpInstance = new VoskEngine(modelPath, rate);
    }

    public static boolean isReady() {
        VoskEngine inst = httpInstance;
        return inst != null && !inst.closed;
    }

    public static int getSampleRate() {
        VoskEngine inst = httpInstance;
        return inst == null ? Config.DEFAULT_SAMPLE_RATE : inst.sampleRate;
    }

    public static int getActiveRequests() {
        return activeRequests.get();
    }

    public static String transcribe(byte[] pcm) throws IOException {
        VoskEngine inst = httpInstance;
        if (inst == null || inst.closed) {
            throw new IOException("Vosk model is not initialized");
        }
        return inst.transcribeInternal(pcm);
    }

    /**
     * Статический newStream — используется в одиночном режиме
     * (AudioSource создан с engine == null).
     * Делегирует в httpInstance.createStream().
     */
    public static Stream newStream() throws IOException {
        VoskEngine inst = httpInstance;
        if (inst == null || inst.closed) {
            throw new IOException("Vosk model is not initialized");
        }
        return inst.createStream();
    }

    public static synchronized void close() {
        VoskEngine inst = httpInstance;
        if (inst != null) {
            inst.closeInstance();
            httpInstance = null;
        }
    }

    // ============================================================
    //  Инстанс-API (многоканальный захват)
    // ============================================================

    /**
     * Создать независимый экземпляр VoskEngine с СВОЕЙ копией модели.
     */
    public static VoskEngine createInstance(String modelPath, int rate) throws IOException {
        return new VoskEngine(modelPath, rate);
    }

    public boolean isInstanceReady() { return !closed; }
    public int getInstanceSampleRate() { return sampleRate; }
    public String getModelPath() { return modelPath; }

    /**
     * Создать потоковый распознаватель В ЭТОМ экземпляре.
     * Используется многоканальным режимом (ChannelRuntime).
     */
    public Stream createStream() throws IOException {
        if (closed) throw new IOException("Vosk engine is closed");
        if (Log.isDebugEnabled()) {
            Log.debug("[stream] new recognizer created (" + modelPath + ")");
        }
        return new Stream(new Recognizer(model, sampleRate));
    }

    /**
     * Однократное распознавание в рамках этого экземпляра.
     */
    public String transcribeInternal(byte[] pcm) throws IOException {
        if (closed) throw new IOException("Vosk engine is closed");
        if (pcm == null || pcm.length < 2) return "";

        long maxBytes = (long) MAX_SECONDS * sampleRate * 2;
        if (pcm.length > maxBytes) {
            throw new IOException("audio too long: " + (pcm.length / (sampleRate * 2)) + "s");
        }

        try {
            Files.write(Paths.get("debug_asr.raw"), pcm);
            Log.info("DEBUG: Saved incoming PCM to debug_asr.raw (" + pcm.length + " bytes)");
        } catch (Exception e) {
            Log.warn("DEBUG: Failed to save debug_asr.raw: " + e.getMessage());
        }

        long sum = 0;
        for (int i = 0; i < pcm.length; i += 2) {
            short sample = (short) ((pcm[i + 1] << 8) | (pcm[i] & 0xFF));
            sum += sample * sample;
        }
        double rms = Math.sqrt((double) sum / (pcm.length / 2));
        double db = 20 * Math.log10(rms / 32768.0);
        Log.info(String.format("DEBUG: Audio RMS: %.2f dB", db));

        activeRequests.incrementAndGet();
        try (Recognizer recognizer = new Recognizer(model, sampleRate)) {
            recognizer.setWords(false);

            StringBuilder fullText = new StringBuilder();
            final int chunk = 4096;

            for (int off = 0; off < pcm.length; off += chunk) {
                int len = Math.min(chunk, pcm.length - off);
                byte[] slice = new byte[len];
                System.arraycopy(pcm, off, slice, 0, len);

                short[] shorts = new short[len / 2];
                for (int i = 0; i < shorts.length; i++) {
                    shorts[i] = (short) ((slice[i * 2] & 0xFF) | (slice[i * 2 + 1] << 8));
                }

                if (recognizer.acceptWaveForm(shorts, shorts.length)) {
                    String res = recognizer.getResult();
                    if (res != null && !res.isEmpty()) {
                        try {
                            JSONObject obj = new JSONObject(res);
                            String t = obj.optString("text", "").trim();
                            t = fixMojibake(t);
                            if (!t.isEmpty()) {
                                if (fullText.length() > 0) fullText.append(" ");
                                fullText.append(t);
                            }
                        } catch (Exception e) {
                            Log.warn("Failed to parse Vosk result: " + e.getMessage());
                        }
                    }
                }
            }

            String finalJson = recognizer.getFinalResult();
            if (finalJson != null && !finalJson.isEmpty()) {
                try {
                    JSONObject obj = new JSONObject(finalJson);
                    String t = obj.optString("text", "").trim();
                    t = fixMojibake(t);
                    if (!t.isEmpty()) {
                        if (fullText.length() > 0) fullText.append(" ");
                        fullText.append(t);
                    }
                } catch (Exception e) {
                    Log.warn("Failed to parse final Vosk JSON: " + e.getMessage());
                }
            }

            return fullText.toString().trim();
        } finally {
            activeRequests.decrementAndGet();
        }
    }

    /** Закрыть экземпляр (освободить нативную модель). */
    public void closeInstance() {
        if (closed) return;
        closed = true;
        try { model.close(); } catch (Exception e) {}
    }

    // ============================================================
    //  Потоковое распознавание
    // ============================================================

    public static final class Stream implements AutoCloseable {

        private final Recognizer recognizer;
        private String lastPartial = "";

        private Stream(Recognizer recognizer) {
            this.recognizer = recognizer;
            this.recognizer.setWords(false);
        }

        public String accept(byte[] pcm) {
            if (pcm == null || pcm.length < 2) return null;

            int n = pcm.length / 2;
            short[] shorts = new short[n];
            for (int i = 0; i < n; i++) {
                shorts[i] = (short) ((pcm[i * 2] & 0xFF) | (pcm[i * 2 + 1] << 8));
            }

            boolean endOfUtterance = recognizer.acceptWaveForm(shorts, n);
            if (endOfUtterance) {
                return null;
            }
            String partialJson = recognizer.getPartialResult();
            String partial = extractText(partialJson);
            if (partial == null) partial = "";
            if (!partial.equals(lastPartial)) {
                lastPartial = partial;
                if (Log.isDebugEnabled() && !partial.isEmpty()) {
                    Log.debug("[partial] " + partial);
                }
                return partial;
            }
            return null;
        }

        public boolean hasFinal() {
            return false;
        }

        public String acceptAndMaybeFinal(byte[] pcm) {
            if (pcm == null || pcm.length < 2) return null;
            int n = pcm.length / 2;
            short[] shorts = new short[n];
            for (int i = 0; i < n; i++) {
                shorts[i] = (short) ((pcm[i * 2] & 0xFF) | (pcm[i * 2 + 1] << 8));
            }
            if (recognizer.acceptWaveForm(shorts, n)) {
                String res = recognizer.getResult();
                String text = extractText(res);
                lastPartial = "";
                return text == null ? "" : text;
            }
            String partialJson = recognizer.getPartialResult();
            String partial = extractText(partialJson);
            if (partial == null) partial = "";
            if (!partial.equals(lastPartial)) {
                lastPartial = partial;
                if (Log.isDebugEnabled() && !partial.isEmpty()) {
                    Log.debug("[partial] " + partial);
                }
            }
            return null;
        }

        public String takeFinal() {
            String res = recognizer.getResult();
            String text = extractText(res);
            lastPartial = "";
            return text == null ? "" : text;
        }

        public String finish() {
            String res = recognizer.getFinalResult();
            String text = extractText(res);
            lastPartial = "";
            return text == null ? "" : text;
        }

        public String getLastPartial() {
            return lastPartial;
        }

        @Override
        public void close() {
            if (Log.isDebugEnabled()) {
                Log.debug("[stream] recognizer closed");
            }
            try { recognizer.close(); } catch (Exception ignored) {}
        }

        private static String extractText(String json) {
            if (json == null || json.isEmpty()) return null;
            try {
                JSONObject obj = new JSONObject(json);
                String t = obj.optString("text", "").trim();
                t = fixMojibake(t);
                return t;
            } catch (Exception e) {
                Log.warn("Failed to parse Vosk JSON: " + e.getMessage());
                return null;
            }
        }
    }

    // ============================================================
    //  КОСТЫЛЬ ДЛЯ WINDOWS: mojibake
    // ============================================================

    private static String fixMojibake(String text) {
        if (text == null || text.isEmpty()) return text;
        if (text.matches(".*[а-яА-ЯёЁ].*")) {
            return text;
        }
        try {
            byte[] bytes = text.getBytes("Windows-1251");
            String fixed = new String(bytes, StandardCharsets.UTF_8);
            if (fixed.matches(".*[а-яА-ЯёЁ].*")) {
                return fixed;
            }
        } catch (Exception ignored) {}

        try {
            byte[] bytes = text.getBytes(StandardCharsets.ISO_8859_1);
            String fixed = new String(bytes, StandardCharsets.UTF_8);
            if (fixed.matches(".*[а-яА-ЯёЁ].*")) {
                return fixed;
            }
        } catch (Exception ignored) {}

        return text;
    }
}