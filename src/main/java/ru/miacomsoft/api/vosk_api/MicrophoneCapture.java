package ru.miacomsoft.api.vosk_api;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.Line;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.TargetDataLine;
import java.util.ArrayList;
import java.util.List;

/**
 * Захват звука с микрофона / системного звука (loopback),
 * потоковое распознавание через VoskEngine.Stream и отправка
 * PARTIAL/RECOGNIZED сообщений на TranscriptServer (проект 2).
 *
 * Поддерживает:
 *   • выбор устройства по имени (audioDevice);
 *   • устройства, не поддерживающие 16k/16-bit/mono (Stereo Mix, Monitor of ...);
 *   • автоматический даунмикс стерео→моно и ресемплинг в sampleRate.
 */
public final class MicrophoneCapture {

    private static final int CHUNK_MS = 100;

    private final int sampleRate;
    private final String audioDevice;
    private volatile boolean running = true;
    private Thread thread;
    private TargetDataLine line;

    public MicrophoneCapture(int sampleRate) {
        this(sampleRate, "");
    }

    public MicrophoneCapture(int sampleRate, String audioDevice) {
        this.sampleRate = sampleRate;
        this.audioDevice = audioDevice == null ? "" : audioDevice.trim();
    }

    public void start() {
        thread = new Thread(this::runLoop, "microphone-capture");
        thread.setDaemon(true);
        thread.start();
        Log.info("MicrophoneCapture started (sampleRate=" + sampleRate
                + ", device='" + (audioDevice.isEmpty() ? "<default>" : audioDevice) + "')");
    }

    public void stop() {
        running = false;
        try {
            if (line != null) {
                line.stop();
                line.close();
            }
        } catch (Exception ignored) {}
        if (thread != null) thread.interrupt();
        Log.info("MicrophoneCapture stopped");
    }

    public boolean isRunning() { return running && thread != null && thread.isAlive(); }

    // ------------------------------------------------------------
    //  Список доступных входных устройств (для GUI)
    // ------------------------------------------------------------

    /**
     * Вернуть список имён входных аудиоустройств.
     * Перечисляем ВСЕ микшеры, у которых есть хотя бы одна TargetDataLine —
     * без привязки к формату. Сюда попадут и микрофоны, и Stereo Mix,
     * и PulseAudio "Monitor of ...", и BlackHole.
     * Первый элемент — "" (псевдоним устройства по умолчанию).
     */
    public static List<String> listInputDevices() {
        List<String> result = new ArrayList<>();
        result.add(""); // "" = default

        Mixer.Info[] mixers = AudioSystem.getMixerInfo();
        for (Mixer.Info mi : mixers) {
            try {
                Mixer mixer = AudioSystem.getMixer(mi);
                if (mixer.getTargetLineInfo().length > 0) {
                    String name = mi.getName();
                    if (name != null && !name.isBlank() && !result.contains(name)) {
                        result.add(name);
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return result;
    }

    // ------------------------------------------------------------
    //  Основной цикл захвата
    // ------------------------------------------------------------

    private void runLoop() {
        try {
            AudioFormat preferred = new AudioFormat(
                    AudioFormat.Encoding.PCM_SIGNED,
                    sampleRate, 16, 1, 2, sampleRate, false);

            // ---- Выбор устройства ----
            if (audioDevice.isEmpty()) {
                DataLine.Info info = new DataLine.Info(TargetDataLine.class, preferred);
                if (AudioSystem.isLineSupported(info)) {
                    line = (TargetDataLine) AudioSystem.getLine(info);
                    line.open(preferred);
                } else {
                    // fallback: любая TargetDataLine в любом формате
                    line = openDefaultAnyFormat();
                    if (line == null) {
                        Log.error("MicrophoneCapture: no usable input device found");
                        return;
                    }
                }
            } else {
                line = openNamedDevice(audioDevice, preferred);
                if (line == null) {
                    Log.error("MicrophoneCapture: device not found: '" + audioDevice
                            + "' — falling back to default");
                    DataLine.Info info = new DataLine.Info(TargetDataLine.class, preferred);
                    if (AudioSystem.isLineSupported(info)) {
                        line = (TargetDataLine) AudioSystem.getLine(info);
                        line.open(preferred);
                    } else {
                        line = openDefaultAnyFormat();
                    }
                    if (line == null) {
                        Log.error("MicrophoneCapture: no usable input device found");
                        return;
                    }
                }
            }

            AudioFormat actual = line.getFormat();
            boolean needConvert = !isTargetFormat(actual, sampleRate);
            if (needConvert) {
                Log.info("MicrophoneCapture: device format " + actual
                        + " → converting to " + sampleRate + " Hz mono 16-bit LE");
            }

            line.start();
            Log.info("MicrophoneCapture: line opened, capturing... format=" + actual);

            // Размер чанка считаем по фактической частоте устройства,
            // чтобы 100 мс звука — примерно одинаково по времени.
            int bytesPerSample = actual.getSampleSizeInBits() / 8;
            int frameSize = actual.getFrameSize();
            int srcRate = (int) actual.getSampleRate();
            int framesPerChunk = Math.max(1, srcRate * CHUNK_MS / 1000);
            byte[] buffer = new byte[framesPerChunk * frameSize];

            TranscriptClient tc = TranscriptClient.get();

            try (VoskEngine.Stream stream = VoskEngine.newStream()) {
                while (running) {
                    int n = line.read(buffer, 0, buffer.length);
                    if (n <= 0) continue;

                    byte[] chunk = (n == buffer.length) ? buffer : slice(buffer, n);
                    if (needConvert) {
                        chunk = convertToTargetFormat(chunk, actual, sampleRate);
                    }

                    String finalText = stream.acceptAndMaybeFinal(chunk);

                    if (finalText != null && !finalText.isEmpty()) {
                        Log.info("MicrophoneCapture: RECOGNIZED (" + finalText.length()
                                + " chars): " + shorten(finalText));
                        if (tc != null) tc.sendRecognized(finalText);
                    } else {
                        String partial = stream.getLastPartial();
                        if (partial != null && !partial.isEmpty()) {
                            if (tc != null) tc.sendPartial(partial);
                        }
                    }
                }

                String tail = stream.finish();
                if (tail != null && !tail.isEmpty()) {
                    Log.info("MicrophoneCapture: RECOGNIZED (tail): " + shorten(tail));
                    if (tc != null) tc.sendRecognized(tail);
                }
            }

        } catch (LineUnavailableException e) {
            Log.error("MicrophoneCapture: line unavailable: " + e.getMessage(), e);
        } catch (Exception e) {
            Log.error("MicrophoneCapture: error: " + e.getMessage(), e);
        } finally {
            try {
                if (line != null) {
                    line.stop();
                    line.close();
                }
            } catch (Exception ignored) {}
        }
    }

    // ------------------------------------------------------------
    //  Открытие устройств
    // ------------------------------------------------------------

    private TargetDataLine openDefaultAnyFormat() {
        try {
            DataLine.Info info = new DataLine.Info(TargetDataLine.class, (AudioFormat) null);
            TargetDataLine l = (TargetDataLine) AudioSystem.getLine(info);
            l.open();
            return l;
        } catch (Exception e) {
            Log.warn("MicrophoneCapture: default open failed: " + e.getMessage());
            return null;
        }
    }

    private TargetDataLine openNamedDevice(String deviceName, AudioFormat preferred) {
        Mixer.Info[] mixers = AudioSystem.getMixerInfo();

        // 1) точное совпадение
        for (Mixer.Info mi : mixers) {
            if (deviceName.equals(mi.getName())) {
                TargetDataLine l = tryOpen(mi, preferred);
                if (l != null) return l;
            }
        }
        // 2) частичное совпадение (case-insensitive)
        String needle = deviceName.toLowerCase();
        for (Mixer.Info mi : mixers) {
            String name = mi.getName() == null ? "" : mi.getName().toLowerCase();
            if (name.contains(needle)) {
                TargetDataLine l = tryOpen(mi, preferred);
                if (l != null) return l;
            }
        }
        return null;
    }

    private TargetDataLine tryOpen(Mixer.Info mi, AudioFormat preferred) {
        try {
            Mixer mixer = AudioSystem.getMixer(mi);

            // 1. Пробуем предпочтительный формат (16k mono 16-bit LE)
            DataLine.Info preferredInfo = new DataLine.Info(TargetDataLine.class, preferred);
            if (mixer.isLineSupported(preferredInfo)) {
                try {
                    TargetDataLine l = (TargetDataLine) mixer.getLine(preferredInfo);
                    l.open(preferred);
                    return l;
                } catch (Exception ignored) {}
            }

            // 2. Пробуем любые форматы, которые поддерживает микшер
            Line.Info[] infos = mixer.getTargetLineInfo();
            for (Line.Info li : infos) {
                if (!(li instanceof DataLine.Info)) continue;
                DataLine.Info dli = (DataLine.Info) li;
                AudioFormat[] formats = dli.getFormats();
                for (AudioFormat fmt : formats) {
                    try {
                        TargetDataLine l = (TargetDataLine) mixer.getLine(dli);
                        l.open(fmt);
                        Log.info("MicrophoneCapture: opened '" + mi.getName()
                                + "' in fallback format: " + fmt);
                        return l;
                    } catch (Exception ignored) {}
                }
                // 3. Последний шанс — открыть с форматом по умолчанию
                try {
                    TargetDataLine l = (TargetDataLine) mixer.getLine(dli);
                    l.open();
                    Log.info("MicrophoneCapture: opened '" + mi.getName()
                            + "' in default format: " + l.getFormat());
                    return l;
                } catch (Exception ignored) {}
            }
        } catch (Exception e) {
            Log.warn("MicrophoneCapture: cannot open '" + mi.getName() + "': " + e.getMessage());
        }
        return null;
    }

    // ------------------------------------------------------------
    //  Конвертация формата (даунмикс + ресемплинг)
    // ------------------------------------------------------------

    private static boolean isTargetFormat(AudioFormat f, int targetRate) {
        return f.getEncoding() == AudioFormat.Encoding.PCM_SIGNED
                && f.getSampleSizeInBits() == 16
                && f.getChannels() == 1
                && (int) f.getSampleRate() == targetRate
                && !f.isBigEndian();
    }

    /**
     * Привести произвольный PCM (16-bit signed, любое число каналов,
     * любая частота, LE/BE) к целевому формату: 16-bit signed LE mono
     * на частоте targetRate.
     *
     * Ограничение: поддерживаются только 16-bit сэмплы (Stereo Mix,
     * Monitor of ..., BlackHole — почти всегда 16-bit или 24-bit;
     * для 24-bit нужен отдельный код — здесь не реализовано).
     */
    private static byte[] convertToTargetFormat(byte[] raw, AudioFormat src, int targetRate) {
        int channels = src.getChannels();
        int srcRate = (int) src.getSampleRate();
        boolean bigEndian = src.isBigEndian();
        int bytesPerSample = src.getSampleSizeInBits() / 8;

        if (bytesPerSample != 2) {
            // 8-bit / 24-bit / 32-bit — не поддерживаем в этой версии.
            // Вернём как есть, чтобы не падать; распознавание, скорее всего,
            // будет мусорным. Лучше явно залогировать.
            Log.warn("MicrophoneCapture: unsupported sample size "
                    + src.getSampleSizeInBits() + " bit — passthrough");
            return raw;
        }

        int frames = raw.length / (bytesPerSample * channels);
        if (frames == 0) return new byte[0];

        // 1) Декодируем в short[] (interleaved)
        short[] srcSamples = new short[frames * channels];
        for (int i = 0; i < srcSamples.length; i++) {
            int p = i * 2;
            short s;
            if (bigEndian) {
                s = (short) ((raw[p] << 8) | (raw[p + 1] & 0xFF));
            } else {
                s = (short) ((raw[p + 1] << 8) | (raw[p] & 0xFF));
            }
            srcSamples[i] = s;
        }

        // 2) Даунмикс в моно
        short[] mono = new short[frames];
        if (channels == 1) {
            System.arraycopy(srcSamples, 0, mono, 0, frames);
        } else {
            for (int i = 0; i < frames; i++) {
                int sum = 0;
                for (int c = 0; c < channels; c++) {
                    sum += srcSamples[i * channels + c];
                }
                mono[i] = (short) (sum / channels);
            }
        }

        // 3) Ресемплинг (линейная интерполяция)
        if (srcRate == targetRate) {
            return shortsToBytes(mono);
        }

        double ratio = (double) srcRate / targetRate;
        int outLen = (int) Math.round(mono.length / ratio);
        if (outLen <= 0) return new byte[0];
        short[] out = new short[outLen];

        for (int i = 0; i < outLen; i++) {
            double pos = i * ratio;
            int idx = (int) pos;
            double frac = pos - idx;
            if (idx + 1 < mono.length) {
                double v = mono[idx] * (1 - frac) + mono[idx + 1] * frac;
                out[i] = (short) Math.max(Short.MIN_VALUE,
                        Math.min(Short.MAX_VALUE, Math.round(v)));
            } else {
                out[i] = mono[Math.min(idx, mono.length - 1)];
            }
        }
        return shortsToBytes(out);
    }

    private static byte[] shortsToBytes(short[] samples) {
        byte[] out = new byte[samples.length * 2];
        for (int i = 0; i < samples.length; i++) {
            out[i * 2]     = (byte) (samples[i] & 0xFF);
            out[i * 2 + 1] = (byte) ((samples[i] >> 8) & 0xFF);
        }
        return out;
    }

    private static byte[] slice(byte[] src, int len) {
        byte[] dst = new byte[len];
        System.arraycopy(src, 0, dst, 0, len);
        return dst;
    }

    private static String shorten(String s) {
        if (s == null) return "";
        return s.length() > 80 ? s.substring(0, 80) + "..." : s;
    }
}