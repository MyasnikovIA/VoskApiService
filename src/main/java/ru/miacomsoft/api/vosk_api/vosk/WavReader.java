package ru.miacomsoft.api.vosk_api.vosk;

import ru.miacomsoft.api.vosk_api.Log;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Минимальный парсер WAV (RIFF/WAVE, несжатый PCM).
 *
 * Клиент проекта 1 (recorder.ts → encodeWav) всегда генерирует
 * корректный WAV: RIFF, WAVE, fmt  (PCM=1, mono, 16kHz, 16-bit LE), data.
 *
 * Если входные данные не начинаются с "RIFF" — считаем, что это raw PCM
 * (16-bit LE, mono, sampleRate), и возвращаем как есть.
 */
public final class WavReader {

    private WavReader() {}

    /**
     * Извлечь PCM-байты из WAV.
     *
     * @throws IOException если формат WAV не тот, что нужен Vosk.
     */
    public static byte[] readPcm(byte[] wav) throws IOException {
        if (wav == null || wav.length < 12) {
            throw new IOException("empty or truncated audio");
        }

        // Не WAV → считаем raw PCM.
        if (!startsWithRiff(wav)) {
            Log.debug("Payload is not RIFF, treating as raw PCM: " + wav.length + " bytes");
            return wav;
        }

        ByteBuffer buf = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN);

        // RIFF header: "RIFF" size "WAVE"
        buf.position(0);
        expectTag(buf, "RIFF");
        buf.getInt();                    // chunk size — не доверяем, читаем по чанкам
        expectTag(buf, "WAVE");

        int audioFormat = -1;
        int channels = -1;
        int sampleRate = -1;
        int bitsPerSample = -1;
        int dataOffset = -1;
        int dataLength = -1;

        // Обход чанков.
        while (buf.remaining() >= 8) {
            String id = readTag(buf);
            int size = buf.getInt();
            int next = buf.position() + size + (size & 1); // padding

            switch (id) {
                case "fmt " -> {
                    if (size < 16) {
                        throw new IOException("invalid 'fmt ' chunk");
                    }
                    audioFormat = buf.getShort() & 0xFFFF;
                    channels = buf.getShort() & 0xFFFF;
                    sampleRate = buf.getInt();
                    buf.getInt();                // byte rate
                    buf.getShort();              // block align
                    bitsPerSample = buf.getShort() & 0xFFFF;
                    // остальное (extensible) — игнорируем
                }
                case "data" -> {
                    dataOffset = buf.position();
                    dataLength = size;
                }
                default -> {
                    // пропускаем
                }
            }

            if (next > wav.length) {
                // Не хватает — выходим, если уже нашли data.
                if (dataOffset >= 0 && dataLength >= 0) {
                    break;
                }
                throw new IOException("truncated WAV chunk: " + id);
            }
            buf.position(next);
        }

        if (audioFormat != 1) {
            throw new IOException("unsupported WAV format: " + audioFormat
                    + " (expected PCM=1)");
        }
        if (channels != 1) {
            throw new IOException("unsupported WAV channels: " + channels
                    + " (expected mono=1)");
        }
        if (bitsPerSample != 16) {
            throw new IOException("unsupported WAV bits: " + bitsPerSample
                    + " (expected 16)");
        }
        if (dataOffset < 0 || dataLength < 0) {
            throw new IOException("WAV has no 'data' chunk");
        }
        if (dataOffset + dataLength > wav.length) {
            throw new IOException("WAV 'data' chunk truncated: declared "
                    + dataLength + ", available " + (wav.length - dataOffset));
        }

        Log.debug(String.format("WAV parsed: %d Hz, %d ch, %d bit, %d bytes PCM",
                sampleRate, channels, bitsPerSample, dataLength));

        byte[] pcm = new byte[dataLength];
        System.arraycopy(wav, dataOffset, pcm, 0, dataLength);
        return pcm;
    }

    private static boolean startsWithRiff(byte[] data) {
        return data.length >= 4
                && data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F';
    }

    private static void expectTag(ByteBuffer buf, String tag) throws IOException {
        if (buf.remaining() < 4) {
            throw new IOException("truncated RIFF header");
        }
        byte[] b = new byte[4];
        buf.get(b);
        String got = new String(b, StandardCharsets.US_ASCII);
        if (!tag.equals(got)) {
            throw new IOException("expected '" + tag + "' but got '" + got + "'");
        }
    }

    private static String readTag(ByteBuffer buf) throws IOException {
        if (buf.remaining() < 4) {
            throw new IOException("truncated chunk header");
        }
        byte[] b = new byte[4];
        buf.get(b);
        return new String(b, StandardCharsets.US_ASCII);
    }
}