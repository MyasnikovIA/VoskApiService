package ru.miacomsoft.api.vosk_api;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Конфигурация сервиса «Voice input» (ASR).
 *
 * Порядок поиска config.json:
 *   1) системное свойство  -Dconfig=/abs/path/to/config.json
 *   2) первый CLI-аргумент, не начинающийся с "-"
 *   3) файл config.json рядом с .jar (или в target/classes при запуске из IDEA)
 *   4) файл ./config.json в текущем рабочем каталоге
 *   5) если нигде нет — создается config.json по умолчанию с комментариями
 *      (рядом с .jar или в корне проекта).
 *
 * Оверрайды через CLI (в серверном режиме):
 *   --port=8088
 *   --modelPath=/path/to/model
 *   --sampleRate=16000
 *   --apiKeys=key1,key2
 *   --maxBodyBytes=268435456
 *   --deviceName=my-pc
 *   --transcriptServerUrl=http://localhost:8080
 *   --forwardToTranscript=true
 *   --microphoneEnabled=true
 *   --serverEnabled=true
 *   --audioDevice=USB Microphone
 *   --audioDevice="mic:USB Microphone"
 *   --audioDevice="loopback:{0.0.0.00000000}.{...}"
 *   --audioDevice="process:12345"
 *   --debug=true
 *
 * Формат "audioDevice":
 *   ""                     — default MIC
 *   "mic:<name>"           — конкретный микрофон по имени микшера
 *   "loopback:<endpointId>" — весь звук с устройства воспроизведения
 *                             (только Windows, WASAPI)
 *   "process:<pid>"        — звук конкретного процесса
 *                             (только Windows 10 2004+ / build 19041+)
 */
public final class Config {

    public static final int    DEFAULT_PORT          = 8087;
    public static final int    DEFAULT_SAMPLE_RATE   = 16000;
    public static final long   DEFAULT_MAX_BODY      = 268_435_456L; // 256 MB

    public static final String DEFAULT_DEVICE_NAME   = "vosk-api-server";
    public static final String DEFAULT_TRANSCRIPT_SERVER_URL = "http://localhost:8080";

    public static final String DEFAULT_MODEL_PATH =
            "C:/JavaProject/VoskStenographerConsole_003/vosk-model/vosk-model-small-ru-0.22";

    public static final String[] MODEL_SUGGESTIONS = new String[] {
            "C:/JavaProject/VoskStenographerConsole_003/vosk-model/vosk-model-small-ru-0.22",
            "C:/JavaProject/VoskStenographerConsole_003/vosk-model/vosk-model-ru-0.10",
            "/home/myasnikov/IdeaProjects/vosk-stenographer-java/vosk-model-ru-0.10"
    };

    private static volatile Config INSTANCE = null;

    private final int          port;
    private final String       modelPath;
    private final int          sampleRate;
    private final List<String> apiKeys;
    private final long         maxBodyBytes;
    private final Path         sourcePath;
    private final boolean      debug;
    private final String       deviceName;
    private final String       transcriptServerUrl;
    private final boolean      forwardToTranscript;
    private final boolean      microphoneEnabled;
    private final boolean      serverEnabled;
    private final String       audioDevice;

    private Config(int port, String modelPath, int sampleRate,
                   List<String> apiKeys, long maxBodyBytes,
                   Path sourcePath, boolean debug,
                   String deviceName, String transcriptServerUrl,
                   boolean forwardToTranscript, boolean microphoneEnabled,
                   boolean serverEnabled, String audioDevice) {
        this.port = port;
        this.modelPath = modelPath;
        this.sampleRate = sampleRate;
        this.apiKeys = Collections.unmodifiableList(apiKeys);
        this.maxBodyBytes = maxBodyBytes;
        this.sourcePath = sourcePath;
        this.debug = debug;
        this.deviceName = deviceName;
        this.transcriptServerUrl = transcriptServerUrl;
        this.forwardToTranscript = forwardToTranscript;
        this.microphoneEnabled = microphoneEnabled;
        this.serverEnabled = serverEnabled;
        this.audioDevice = audioDevice;
    }

    /** Публичная фабрика — используется GUI при сохранении. */
    public static Config create(int port, String modelPath, int sampleRate,
                                List<String> apiKeys, long maxBodyBytes,
                                Path sourcePath, boolean debug,
                                String deviceName, String transcriptServerUrl,
                                boolean forwardToTranscript, boolean microphoneEnabled,
                                boolean serverEnabled, String audioDevice) {
        return new Config(port, modelPath, sampleRate, apiKeys, maxBodyBytes,
                sourcePath, debug, deviceName, transcriptServerUrl,
                forwardToTranscript, microphoneEnabled, serverEnabled, audioDevice);
    }

    /** Заменить текущий INSTANCE (используется GUI). */
    public static synchronized void set(Config c) {
        INSTANCE = c;
        if (c != null) {
            Log.setDebug(c.debug);
        }
    }

    public static Config get() {
        Config c = INSTANCE;
        if (c == null) {
            throw new IllegalStateException("Config not loaded. Call Config.load(args) first.");
        }
        return c;
    }

    // ============================================================
    //  Загрузка
    // ============================================================

    public static synchronized void load(String[] args) throws IOException {
        Map<String, String> overrides = parseOverrides(args);
        Path path = findConfigPath(args);

        if (path == null) {
            path = chooseDefaultPath();
            Path abs = path.toAbsolutePath();
            try {
                Path parent = abs.getParent();
                if (parent != null) Files.createDirectories(parent);
                Files.writeString(path, defaultConfigContent(), StandardCharsets.UTF_8);
                Log.info("config.json не найден — создан по умолчанию: " + abs);
            } catch (IOException e) {
                Log.warn("Не удалось создать " + abs + ": " + e.getMessage());
                INSTANCE = defaults(null);
                return;
            }
        }

        String raw = Files.readString(path, StandardCharsets.UTF_8);
        String json = stripJsonComments(raw);

        JSONObject obj;
        try {
            obj = new JSONObject(json);
        } catch (JSONException e) {
            throw new IOException("invalid config.json (" + path.toAbsolutePath()
                    + "): " + e.getMessage(), e);
        }

        int port = obj.optInt("port", DEFAULT_PORT);
        if (port <= 0 || port > 65535) {
            Log.warn("invalid port " + port + " — using " + DEFAULT_PORT);
            port = DEFAULT_PORT;
        }

        String modelPath = obj.optString("modelPath", DEFAULT_MODEL_PATH).trim();
        if (modelPath.isEmpty()) {
            modelPath = DEFAULT_MODEL_PATH;
        }

        int sampleRate = obj.optInt("sampleRate", DEFAULT_SAMPLE_RATE);
        if (sampleRate <= 0) {
            sampleRate = DEFAULT_SAMPLE_RATE;
        }

        List<String> apiKeys = new ArrayList<>();
        JSONArray keysArr = obj.optJSONArray("apiKeys");
        if (keysArr != null) {
            for (int i = 0; i < keysArr.length(); i++) {
                String k = keysArr.optString(i, "").trim();
                if (!k.isEmpty()) {
                    apiKeys.add(k);
                }
            }
        }

        long maxBodyBytes = obj.optLong("maxBodyBytes", DEFAULT_MAX_BODY);
        if (maxBodyBytes <= 0) {
            maxBodyBytes = DEFAULT_MAX_BODY;
        }

        boolean debug = obj.optBoolean("debug", false);

        String deviceName = obj.optString("deviceName", DEFAULT_DEVICE_NAME).trim();
        if (deviceName.isEmpty()) {
            deviceName = defaultDeviceName();
        }
        deviceName = sanitizeDeviceName(deviceName);

        String transcriptServerUrl = obj.optString(
                "transcriptServerUrl", DEFAULT_TRANSCRIPT_SERVER_URL).trim();
        if (transcriptServerUrl.isEmpty()) {
            transcriptServerUrl = DEFAULT_TRANSCRIPT_SERVER_URL;
        }
        while (transcriptServerUrl.endsWith("/")) {
            transcriptServerUrl = transcriptServerUrl.substring(0, transcriptServerUrl.length() - 1);
        }

        boolean forwardToTranscript = obj.optBoolean("forwardToTranscript", false);
        boolean microphoneEnabled   = obj.optBoolean("microphoneEnabled", false);
        boolean serverEnabled       = obj.optBoolean("serverEnabled", true);
        String  audioDevice         = obj.optString("audioDevice", "").trim();

        // 5. Применяем CLI-оверрайды (переопределяют config.json)
        if (!overrides.isEmpty()) {
            Log.info("Applying CLI overrides (" + overrides.size() + "): " + overrides.keySet());

            port = parseIntOverride(overrides, "port", port);
            if (port <= 0 || port > 65535) port = DEFAULT_PORT;

            if (overrides.containsKey("modelPath")) {
                String v = overrides.get("modelPath").trim();
                if (!v.isEmpty()) modelPath = v;
            }

            sampleRate = parseIntOverride(overrides, "sampleRate", sampleRate);
            if (sampleRate <= 0) sampleRate = DEFAULT_SAMPLE_RATE;

            if (overrides.containsKey("apiKeys")) {
                apiKeys = new ArrayList<>();
                String v = overrides.get("apiKeys").trim();
                if (!v.isEmpty()) {
                    for (String k : v.split(",")) {
                        k = k.trim();
                        if (!k.isEmpty()) apiKeys.add(k);
                    }
                }
            }

            maxBodyBytes = parseLongOverride(overrides, "maxBodyBytes", maxBodyBytes);
            if (maxBodyBytes <= 0) maxBodyBytes = DEFAULT_MAX_BODY;

            if (overrides.containsKey("deviceName")) {
                String v = overrides.get("deviceName").trim();
                if (!v.isEmpty()) deviceName = sanitizeDeviceName(v);
            }

            if (overrides.containsKey("transcriptServerUrl")) {
                String v = overrides.get("transcriptServerUrl").trim();
                if (!v.isEmpty()) {
                    while (v.endsWith("/")) v = v.substring(0, v.length() - 1);
                    transcriptServerUrl = v;
                }
            }

            forwardToTranscript = parseBoolOverride(overrides, "forwardToTranscript", forwardToTranscript);
            microphoneEnabled   = parseBoolOverride(overrides, "microphoneEnabled", microphoneEnabled);
            serverEnabled       = parseBoolOverride(overrides, "serverEnabled", serverEnabled);
            debug               = parseBoolOverride(overrides, "debug", debug);

            if (overrides.containsKey("audioDevice")) {
                audioDevice = overrides.get("audioDevice").trim();
            }
        }

        INSTANCE = new Config(
                port, modelPath, sampleRate, apiKeys, maxBodyBytes,
                path.toAbsolutePath(), debug,
                deviceName, transcriptServerUrl,
                forwardToTranscript, microphoneEnabled, serverEnabled, audioDevice);
        Log.setDebug(debug);

        Log.info("Config loaded from: " + path.toAbsolutePath());
    }

    // ============================================================
    //  Сохранение
    // ============================================================

    public void save() throws IOException {
        Path target = sourcePath;
        if (target == null) {
            target = chooseDefaultPath();
        }
        Path abs = target.toAbsolutePath();
        Path parent = abs.getParent();
        if (parent != null) Files.createDirectories(parent);
        Files.writeString(abs, toJsonString(), StandardCharsets.UTF_8);
        Log.info("Config saved to: " + abs);
    }

    private String toJsonString() {
        JSONObject obj = new JSONObject();
        obj.put("port", port);
        obj.put("modelPath", modelPath);
        obj.put("sampleRate", sampleRate);
        obj.put("apiKeys", new JSONArray(apiKeys));
        obj.put("maxBodyBytes", maxBodyBytes);
        obj.put("deviceName", deviceName);
        obj.put("transcriptServerUrl", transcriptServerUrl);
        obj.put("forwardToTranscript", forwardToTranscript);
        obj.put("microphoneEnabled", microphoneEnabled);
        obj.put("serverEnabled", serverEnabled);
        obj.put("audioDevice", audioDevice);
        obj.put("debug", debug);
        return obj.toString(2);
    }

    // ============================================================
    //  CLI overrides
    // ============================================================

    private static Map<String, String> parseOverrides(String[] args) {
        Map<String, String> result = new HashMap<>();
        if (args == null) return result;
        for (String a : args) {
            if (a == null || a.isBlank()) continue;
            if (a.startsWith("--") && a.contains("=")) {
                int eq = a.indexOf('=');
                if (eq > 2) {
                    String key = a.substring(2, eq).trim();
                    String val = a.substring(eq + 1);
                    result.put(key, val);
                }
            }
        }
        return result;
    }

    private static int parseIntOverride(Map<String, String> m, String key, int def) {
        if (!m.containsKey(key)) return def;
        try { return Integer.parseInt(m.get(key).trim()); }
        catch (Exception e) { return def; }
    }

    private static long parseLongOverride(Map<String, String> m, String key, long def) {
        if (!m.containsKey(key)) return def;
        try { return Long.parseLong(m.get(key).trim()); }
        catch (Exception e) { return def; }
    }

    private static boolean parseBoolOverride(Map<String, String> m, String key, boolean def) {
        if (!m.containsKey(key)) return def;
        String v = m.get(key).trim().toLowerCase();
        if ("true".equals(v) || "1".equals(v) || "yes".equals(v) || "on".equals(v)) return true;
        if ("false".equals(v) || "0".equals(v) || "no".equals(v) || "off".equals(v)) return false;
        return def;
    }

    // ============================================================
    //  Пути
    // ============================================================

    private static Path findConfigPath(String[] args) {
        String sysProp = System.getProperty("config");
        if (sysProp != null && !sysProp.isBlank()) {
            return Paths.get(sysProp.trim());
        }
        if (args != null) {
            for (String a : args) {
                if (a == null || a.isBlank() || a.startsWith("-")) continue;
                return Paths.get(a.trim());
            }
        }
        Path jarConfig = jarDir().resolve("config.json");
        if (Files.isRegularFile(jarConfig)) {
            return jarConfig;
        }
        Path cwdConfig = Paths.get("config.json");
        if (Files.isRegularFile(cwdConfig)) {
            return cwdConfig;
        }
        return null;
    }

    private static Path chooseDefaultPath() {
        Path jar = jarDir();
        String name = jar.getFileName() == null ? "" : jar.getFileName().toString();
        if ("classes".equals(name) || "test-classes".equals(name)) {
            return Paths.get("config.json");
        }
        return jar.resolve("config.json");
    }

    private static Path jarDir() {
        try {
            Path p = Paths.get(Config.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return Files.isDirectory(p) ? p : p.getParent();
        } catch (URISyntaxException e) {
            return Paths.get(".");
        }
    }

    private static Config defaults(Path sourcePath) {
        return new Config(
                DEFAULT_PORT,
                DEFAULT_MODEL_PATH,
                DEFAULT_SAMPLE_RATE,
                List.of(),
                DEFAULT_MAX_BODY,
                sourcePath,
                false,
                defaultDeviceName(),
                DEFAULT_TRANSCRIPT_SERVER_URL,
                false,
                false,
                true,
                ""
        );
    }

    // ============================================================
    //  deviceName
    // ============================================================

    private static String defaultDeviceName() {
        try {
            String host = java.net.InetAddress.getLocalHost().getHostName();
            if (host != null && !host.isBlank()) {
                return sanitizeDeviceName(host.trim());
            }
        } catch (Exception ignored) {}
        return DEFAULT_DEVICE_NAME;
    }

    private static String sanitizeDeviceName(String raw) {
        if (raw == null) return DEFAULT_DEVICE_NAME;
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (Character.isLetterOrDigit(c) || c == '-' || c == '_' || c == '.') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        String s = sb.toString();
        return s.isEmpty() ? DEFAULT_DEVICE_NAME : s;
    }

    // ============================================================
    //  strip комментариев
    // ============================================================

    static String stripJsonComments(String src) {
        if (src == null || src.isEmpty()) {
            return src;
        }
        StringBuilder out = new StringBuilder(src.length());
        int i = 0, n = src.length();
        boolean inString = false;
        while (i < n) {
            char c = src.charAt(i);
            if (inString) {
                out.append(c);
                if (c == '\\' && i + 1 < n) {
                    out.append(src.charAt(i + 1));
                    i += 2;
                    continue;
                }
                if (c == '"') {
                    inString = false;
                }
                i++;
                continue;
            }
            if (c == '"') {
                inString = true;
                out.append(c);
                i++;
                continue;
            }
            if (c == '/' && i + 1 < n) {
                char c2 = src.charAt(i + 1);
                if (c2 == '/') {
                    i += 2;
                    while (i < n && src.charAt(i) != '\n') {
                        i++;
                    }
                    continue;
                }
                if (c2 == '*') {
                    i += 2;
                    while (i + 1 < n && !(src.charAt(i) == '*' && src.charAt(i + 1) == '/')) {
                        if (src.charAt(i) == '\n') {
                            out.append('\n');
                        }
                        i++;
                    }
                    i = Math.min(i + 2, n);
                    continue;
                }
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    // ============================================================
    //  Шаблон config.json по умолчанию
    // ============================================================

    private static String defaultConfigContent() {
        String qModel       = JSONObject.quote(DEFAULT_MODEL_PATH);
        String qDeviceName  = JSONObject.quote(DEFAULT_DEVICE_NAME);
        String qTranscriptUrl = JSONObject.quote(DEFAULT_TRANSCRIPT_SERVER_URL);

        return "{\n"
                + "    // ============================================================\n"
                + "    //  HTTP-сервер\n"
                + "    // ============================================================\n"
                + "    \"port\": " + DEFAULT_PORT + ",\n"
                + "\n"
                + "    // ============================================================\n"
                + "    //  Vosk: каталог с моделью\n"
                + "    // ============================================================\n"
                + "    // Примеры моделей:\n"
                + "    //   " + MODEL_SUGGESTIONS[0] + "\n"
                + "    //   " + MODEL_SUGGESTIONS[1] + "\n"
                + "    //   " + MODEL_SUGGESTIONS[2] + "\n"
                + "    \"modelPath\": " + qModel + ",\n"
                + "\n"
                + "    \"sampleRate\": " + DEFAULT_SAMPLE_RATE + ",\n"
                + "\n"
                + "    // Список допустимых API-ключей. [] — принимается любой непустой ключ.\n"
                + "    \"apiKeys\": [],\n"
                + "\n"
                + "    // Максимальный размер тела запроса, байт.\n"
                + "    \"maxBodyBytes\": " + DEFAULT_MAX_BODY + ",\n"
                + "\n"
                + "    // ============================================================\n"
                + "    //  Интеграция с сервером стенографа (Server_message)\n"
                + "    // ============================================================\n"
                + "    // Имя «устройства» — идентификатор этого экземпляра сервиса.\n"
                + "    // Используется в сообщениях вида [RECOGNIZED][<deviceName>]text.\n"
                + "    \"deviceName\": " + qDeviceName + ",\n"
                + "\n"
                + "    // URL сервера стенографа. Формат: http://host:port\n"
                + "    \"transcriptServerUrl\": " + qTranscriptUrl + ",\n"
                + "\n"
                + "    // Пересылать ли результат POST /v1/tools/asr на TranscriptServer.\n"
                + "    \"forwardToTranscript\": false,\n"
                + "\n"
                + "    // Захватывать ли звук с audioDevice (потоковое распознавание).\n"
                + "    \"microphoneEnabled\": false,\n"
                + "\n"
                + "    // Запускать ли HTTP-сервер /v1/tools/asr (в GUI-режиме — галочка).\n"
                + "    \"serverEnabled\": true,\n"
                + "\n"
                + "    // ============================================================\n"
                + "    //  Источник звука (audioDevice)\n"
                + "    // ============================================================\n"
                + "    // Форматы:\n"
                + "    //   \"\"                      — микрофон по умолчанию\n"
                + "    //   \"mic:<name>\"            — конкретный микрофон / Stereo Mix / Monitor of ...\n"
                + "    //   \"loopback:<endpointId>\" — весь звук с устройства воспроизведения\n"
                + "    //                             (только Windows, WASAPI)\n"
                + "    //   \"process:<pid>\"         — звук конкретного процесса\n"
                + "    //                             (только Windows 10 2004+ / build 19041+,\n"
                + "    //                              Application Loopback API)\n"
                + "    //\n"
                + "    // На Linux/macOS: только MIC (для системного звука используйте\n"
                + "    // 'Monitor of ...' в PulseAudio/PipeWire или BlackHole в macOS —\n"
                + "    // они появятся в списке как обычные MIC-устройства).\n"
                + "    // На Windows < 2004: доступны MIC и LOOPBACK; process-loopback недоступен.\n"
                + "    //\n"
                + "    // Примеры:\n"
                + "    //   \"audioDevice\": \"\"\n"
                + "    //   \"audioDevice\": \"mic:Микрофон (USB Audio Device)\"\n"
                + "    //   \"audioDevice\": \"loopback:{0.0.0.00000000}.{75782296-...}\"\n"
                + "    //   \"audioDevice\": \"process:12345\"\n"
                + "    \"audioDevice\": \"\",\n"
                + "\n"
                + "    // Печатать DEBUG-сообщения.\n"
                + "    \"debug\": false\n"
                + "}\n";
    }

    // ============================================================
    //  Геттеры
    // ============================================================

    public int          getPort()                { return port; }
    public String       getModelPath()           { return modelPath; }
    public int          getSampleRate()          { return sampleRate; }
    public List<String> getApiKeys()             { return apiKeys; }
    public long         getMaxBodyBytes()        { return maxBodyBytes; }
    public Path         getSourcePath()          { return sourcePath; }
    public boolean      isDebug()                { return debug; }
    public String       getDeviceName()          { return deviceName; }
    public String       getTranscriptServerUrl() { return transcriptServerUrl; }
    public boolean      isForwardToTranscript()  { return forwardToTranscript; }
    public boolean      isMicrophoneEnabled()    { return microphoneEnabled; }
    public boolean      isServerEnabled()        { return serverEnabled; }
    public String       getAudioDevice()         { return audioDevice; }

    @Override
    public String toString() {
        return "Config{" +
                "port=" + port +
                ", modelPath='" + modelPath + '\'' +
                ", sampleRate=" + sampleRate +
                ", apiKeys=" + (apiKeys.isEmpty() ? "<empty>" : apiKeys.size() + " key(s)") +
                ", maxBodyBytes=" + maxBodyBytes +
                ", source=" + (sourcePath == null ? "<defaults>" : sourcePath) +
                ", debug=" + debug +
                ", deviceName='" + deviceName + '\'' +
                ", transcriptServerUrl='" + transcriptServerUrl + '\'' +
                ", forwardToTranscript=" + forwardToTranscript +
                ", microphoneEnabled=" + microphoneEnabled +
                ", serverEnabled=" + serverEnabled +
                ", audioDevice='" + audioDevice + '\'' +
                '}';
    }
}