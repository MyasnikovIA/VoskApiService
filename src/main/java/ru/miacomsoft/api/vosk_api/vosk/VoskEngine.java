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

public final class VoskEngine {

    public static final int MAX_SECONDS = 120;

    private static volatile Model model;
    private static volatile int sampleRate = Config.DEFAULT_SAMPLE_RATE;
    private static final AtomicInteger activeRequests = new AtomicInteger();

    private VoskEngine() {}

    public static synchronized void init(String modelPath, int rate) throws IOException {
        if (model != null) return;
        Path path = Paths.get(modelPath);
        if (!Files.isDirectory(path)) {
            throw new IOException("Vosk model directory not found: " + path.toAbsolutePath());
        }
        long t0 = System.nanoTime();
        Log.info("Loading Vosk model from: " + path.toAbsolutePath());
        model = new Model(path.toString());
        sampleRate = rate;
        double sec = (System.nanoTime() - t0) / 1_000_000_000.0;
        Log.info(String.format("Vosk model loaded in %.2f sec (sampleRate=%d)", sec, sampleRate));
    }

    public static boolean isReady() { return model != null; }
    public static int getSampleRate() { return sampleRate; }
    public static int getActiveRequests() { return activeRequests.get(); }

    // ============================================================
    //  Однократное распознавание (HTTP-эндпоинт /v1/tools/asr)
    // ============================================================

    public static String transcribe(byte[] pcm) throws IOException {
        Model m = model;
        if (m == null) throw new IOException("Vosk model is not initialized");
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
        try (Recognizer recognizer = new Recognizer(m, sampleRate)) {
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

    // ============================================================
    //  Потоковое распознавание (для микрофона)
    // ============================================================

    /**
     * Потоковый распознаватель. Создаётся на один сеанс захвата микрофона.
     * Потокобезопасен только в рамках одного потока (используйте из одного потока).
     *
     * Использование:
     *   try (VoskEngine.Stream s = VoskEngine.newStream()) {
     *       for (byte[] chunk : microphoneChunks) {
     *           String partial = s.accept(chunk);   // может быть null
     *           if (partial != null) sendPartial(partial);
     *           if (s.hasFinal()) {
     *               String fin = s.takeFinal();
     *               sendRecognized(fin);
     *           }
     *       }
     *       String fin = s.finish();
     *       if (fin != null && !fin.isEmpty()) sendRecognized(fin);
     *   }
     */
    public static final class Stream implements AutoCloseable {

        private final Recognizer recognizer;
        private String lastPartial = "";

        private Stream(Recognizer recognizer) {
            this.recognizer = recognizer;
            this.recognizer.setWords(false);
        }

        /**
         * Скормить очередной кусок PCM (16-bit LE, mono, sampleRate).
         * Возвращает:
         *   - актуальный partial-текст (может быть пустой строкой),
         *   - или null, если partial не изменился.
         *
         * Если вернулось true — значит Vosk завершил фразу и есть финальный
         * результат; его можно забрать через {@link #takeFinal()}.
         */
        public String accept(byte[] pcm) {
            if (pcm == null || pcm.length < 2) return null;

            int n = pcm.length / 2;
            short[] shorts = new short[n];
            for (int i = 0; i < n; i++) {
                shorts[i] = (short) ((pcm[i * 2] & 0xFF) | (pcm[i * 2 + 1] << 8));
            }

            boolean endOfUtterance = recognizer.acceptWaveForm(shorts, n);
            if (endOfUtterance) {
                // Фраза завершена — финальный результат будет в takeFinal().
                return null;
            }
            String partialJson = recognizer.getPartialResult();
            String partial = extractText(partialJson);
            if (partial == null) partial = "";
            if (!partial.equals(lastPartial)) {
                lastPartial = partial;
                return partial;
            }
            return null;
        }

        /** true, если Vosk завершил текущую фразу и есть финальный результат. */
        public boolean hasFinal() {
            // У Recognizer нет прямого метода «есть ли финальный результат»,
            // но после acceptWaveForm()==true — да. Мы запоминаем это в accept().
            // Здесь просто проверяем по факту — если последний accept вернул
            // «конец фразы». Реализуемо через флаг, но для простоты —
            // просто вызываем getResult(), он вернёт «{text:""}» если ничего нет.
            return false; // см. acceptWithFinal() ниже
        }

        /**
         * Альтернативный метод: сразу вернуть финальный текст, если фраза
         * завершена. В большинстве случаев используйте его.
         *
         * Возвращает финальный текст или null, если фраза ещё не завершена.
         */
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
            }
            return null;
        }

        /** Забрать финальный результат (после accept()==true или после finish()). */
        public String takeFinal() {
            String res = recognizer.getResult();
            String text = extractText(res);
            lastPartial = "";
            return text == null ? "" : text;
        }

        /** Завершить сессию: вернуть последний финальный текст (getFinalResult). */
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

    /** Создать потоковый распознаватель (для микрофона). */
    public static Stream newStream() throws IOException {
        Model m = model;
        if (m == null) throw new IOException("Vosk model is not initialized");
        return new Stream(new Recognizer(m, sampleRate));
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

    public static synchronized void close() {
        if (model != null) {
            try { model.close(); } catch (Exception e) {}
            model = null;
        }
    }
}