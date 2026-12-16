package ru.miacomsoft.api.vosk_api.vosk;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Минимальный парсер multipart/form-data.
 *
 * Возвращает Map<name, Part>, где Part содержит filename, contentType и data.
 * Поддерживается ровно то, что присылает клиент проекта 1: одно поле "file".
 * Никаких вложенных multipart / quoted-printable / Content-Transfer-Encoding.
 */
public final class MultipartParser {

    private MultipartParser() {}

    public static final class Part {
        public final String name;
        public final String filename;
        public final String contentType;
        public final byte[] data;

        Part(String name, String filename, String contentType, byte[] data) {
            this.name = name;
            this.filename = filename;
            this.contentType = contentType;
            this.data = data;
        }
    }

    /**
     * Извлечь boundary из заголовка Content-Type.
     * Пример: "multipart/form-data; boundary=----WebKitFormBoundaryABC123"
     */
    public static String extractBoundary(String contentType) {
        if (contentType == null) {
            return null;
        }
        for (String token : contentType.split(";")) {
            String t = token.trim();
            if (t.toLowerCase().startsWith("boundary=")) {
                String b = t.substring("boundary=".length()).trim();
                if (b.length() >= 2 && b.startsWith("\"") && b.endsWith("\"")) {
                    b = b.substring(1, b.length() - 1);
                }
                return b;
            }
        }
        return null;
    }

    /**
     * Распарсить тело multipart-запроса.
     */
    public static Map<String, Part> parse(byte[] body, String boundary) throws IOException {
        if (body == null || body.length == 0) {
            throw new IOException("empty multipart body");
        }
        if (boundary == null || boundary.isEmpty()) {
            throw new IOException("missing multipart boundary");
        }

        byte[] delimiter = ("--" + boundary).getBytes(StandardCharsets.US_ASCII);
        byte[] crlf = new byte[]{'\r', '\n'};
        byte[] headerSep = new byte[]{'\r', '\n', '\r', '\n'};

        Map<String, Part> parts = new HashMap<>();
        int pos = 0;

        // Пропускаем первый разделитель.
        int first = indexOf(body, delimiter, pos);
        if (first < 0) {
            throw new IOException("boundary not found");
        }
        pos = first + delimiter.length;

        while (pos < body.length) {
            // "--" → конец.
            if (pos + 2 <= body.length && body[pos] == '-' && body[pos + 1] == '-') {
                break;
            }
            // Съедаем CRLF после разделителя.
            if (pos + 2 <= body.length && body[pos] == '\r' && body[pos + 1] == '\n') {
                pos += 2;
            }

            // Заголовки части.
            int headerEnd = indexOf(body, headerSep, pos);
            if (headerEnd < 0) {
                throw new IOException("part headers not terminated");
            }
            String headersText = new String(body, pos, headerEnd - pos, StandardCharsets.UTF_8);
            int bodyStart = headerEnd + 4;

            // Ищем следующий разделитель: CRLF + "--boundary".
            byte[] nextDelim = new byte[crlf.length + delimiter.length];
            System.arraycopy(crlf, 0, nextDelim, 0, crlf.length);
            System.arraycopy(delimiter, 0, nextDelim, crlf.length, delimiter.length);

            int nextIdx = indexOf(body, nextDelim, bodyStart);
            if (nextIdx < 0) {
                throw new IOException("next boundary not found");
            }

            byte[] data = new byte[nextIdx - bodyStart];
            System.arraycopy(body, bodyStart, data, 0, data.length);

            String name = null;
            String filename = null;
            String contentType = null;
            for (String line : headersText.split("\r\n")) {
                int colon = line.indexOf(':');
                if (colon < 0) {
                    continue;
                }
                String headerName = line.substring(0, colon).trim().toLowerCase();
                String headerValue = line.substring(colon + 1).trim();

                if ("content-disposition".equals(headerName)) {
                    name = extractParam(headerValue, "name");
                    filename = extractParam(headerValue, "filename");
                } else if ("content-type".equals(headerName)) {
                    contentType = headerValue;
                }
            }

            if (name != null && !name.isEmpty()) {
                parts.put(name, new Part(name, filename, contentType, data));
            }

            pos = nextIdx + nextDelim.length;
        }

        if (parts.isEmpty()) {
            throw new IOException("no parts found in multipart body");
        }
        return parts;
    }

    private static String extractParam(String header, String key) {
        String needle = key + "=\"";
        int idx = header.indexOf(needle);
        if (idx < 0) {
            return null;
        }
        int start = idx + needle.length();
        int end = header.indexOf('"', start);
        if (end < 0) {
            return null;
        }
        return header.substring(start, end);
    }

    private static int indexOf(byte[] haystack, byte[] needle, int from) {
        if (needle.length == 0) {
            return from;
        }
        outer:
        for (int i = from; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }
}