package ru.miacomsoft.api.vosk_api;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Конфигурация сервиса «Voice input» (ASR).
 *
 * Файл config.json ищется в таком порядке:
 *   1) системное свойство  -Dconfig=/abs/path/to/config.json
 *   2) первый CLI-аргумент, не начинающийся с "-":
 *        java -jar VoskApiService.jar /abs/path/to/config.json
 *   3) ./config.json относительно рабочего каталога
 *
 * Если файла нет — он создаётся С КОММЕНТАРИЯМИ (пример — DEFAULT_CONFIG_TEMPLATE).
 * Если родительских каталогов нет — они создаются автоматически.
 * Путь по умолчанию указывает на модели из проекта 3, но пользователь может
 * поменять modelPath на любой другой каталог с моделью Vosk.
 */
public final class Config {

    public static final int    DEFAULT_PORT          = 8087;
    public static final int    DEFAULT_SAMPLE_RATE   = 16000;
    public static final long   DEFAULT_MAX_BODY      = 268_435_456L; // 256 MB

    /**
     * Путь к модели Vosk по умолчанию. Ссылается на каталог с моделями
     * из проекта 3 (VoskStenographer). Прямые слэши — работают и на Windows,
     * и на Linux/macOS. Пользователь может переопределить это поле в
     * config.json, если модель лежит в другом месте.
     */
    public static final String DEFAULT_MODEL_PATH =
            "C:\\JavaProject\\VoskApiService_git\\vosk-model\\vosk-model-small-ru-0.22";

    /**
     * Альтернативные каталоги моделей проекта 3, которые перечислены
     * в комментариях config.json. НЕ используются автоматически —
     * только как подсказка для пользователя при редактировании.
     */
    public static final String[] MODEL_SUGGESTIONS = new String[] {
            "C:\\JavaProject\\VoskApiService_git\\vosk-model\\vosk-model-small-ru-0.22",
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

    private Config(int port, String modelPath, int sampleRate,
                   List<String> apiKeys, long maxBodyBytes,
                   Path sourcePath, boolean debug) {
        this.port = port;
        this.modelPath = modelPath;
        this.sampleRate = sampleRate;
        this.apiKeys = Collections.unmodifiableList(apiKeys);
        this.maxBodyBytes = maxBodyBytes;
        this.sourcePath = sourcePath;
        this.debug = debug;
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
        Path path = resolvePath(args);

        // Нет ни -Dconfig, ни CLI-аргумента, ни ./config.json.
        if (path == null) {
            Log.warn("config.json not found — running with built-in defaults. "
                    + "Pass -Dconfig=/path/to/config.json or an absolute path "
                    + "as the first CLI argument to use a custom config.");
            INSTANCE = defaults(null);
            return;
        }

        // Если файла нет — создаём с комментариями.
        if (!Files.isRegularFile(path)) {
            Path parent = path.toAbsolutePath().getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Log.warn("config.json not found at " + path.toAbsolutePath()
                    + " — creating default config WITH COMMENTS");
            Files.writeString(path, DEFAULT_CONFIG_TEMPLATE, StandardCharsets.UTF_8);
        }

        // Читаем и парсим.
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

        INSTANCE = new Config(
                port, modelPath, sampleRate, apiKeys, maxBodyBytes,
                path.toAbsolutePath(), debug);
        Log.setDebug(debug);

        Log.info("Config loaded from: " + path.toAbsolutePath());
        Log.info("  port        = " + port);
        Log.info("  modelPath   = " + modelPath);
        Log.info("  sampleRate  = " + sampleRate);
        Log.info("  apiKeys     = " + (apiKeys.isEmpty() ? "<any non-empty>" : apiKeys.size() + " key(s)"));
        Log.info("  maxBodyBytes= " + maxBodyBytes);
        Log.info("  debug       = " + debug);
    }

    // ============================================================
    //  Поиск пути к config.json
    // ============================================================

    /**
     * Возвращает путь к конфигу или null, если не задан ни один вариант
     * и ./config.json не существует.
     *
     * Порядок:
     *   1) -Dconfig=/abs/path
     *   2) первый CLI-аргумент (не начинается с "-")
     *   3) ./config.json (если существует)
     */
    private static Path resolvePath(String[] args) {
        String sysProp = System.getProperty("config");
        if (sysProp != null && !sysProp.isBlank()) {
            Path p = Paths.get(sysProp.trim());
            Log.info("Config path from -Dconfig: " + p.toAbsolutePath());
            return p;
        }
        if (args != null) {
            for (String a : args) {
                if (a == null || a.isBlank() || a.startsWith("-")) {
                    continue;
                }
                Path p = Paths.get(a.trim());
                Log.info("Config path from CLI argument: " + p.toAbsolutePath());
                return p;
            }
        }
        Path cwd = Paths.get("config.json");
        if (Files.isRegularFile(cwd)) {
            Log.info("Config path from working directory: " + cwd.toAbsolutePath());
            return cwd;
        }
        return null;
    }

    private static Config defaults(Path sourcePath) {
        return new Config(
                DEFAULT_PORT,
                DEFAULT_MODEL_PATH,
                DEFAULT_SAMPLE_RATE,
                List.of(),
                DEFAULT_MAX_BODY,
                sourcePath,
                false
        );
    }

    // ============================================================
    //  strip комментариев (// и /* */), как в проекте 3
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
    //  Шаблон config.json по умолчанию (с комментариями)
    // ============================================================

    private static final String DEFAULT_CONFIG_TEMPLATE = buildDefaultConfigTemplate();

    private static String buildDefaultConfigTemplate() {
        // Все строковые значения прогоняем через JSONObject.quote(),
        // чтобы обратные слэши в путях Windows корректно экранировались.
        String qModel       = JSONObject.quote(DEFAULT_MODEL_PATH);
        String qSuggest1    = JSONObject.quote(MODEL_SUGGESTIONS[0]);
        String qSuggest2    = JSONObject.quote(MODEL_SUGGESTIONS[1]);
        String qSuggest3    = JSONObject.quote(MODEL_SUGGESTIONS[2]);

        return "{\n"
                + "    // ============================================================\n"
                + "    //  HTTP-сервер\n"
                + "    // ============================================================\n"
                + "    // Порт, на котором сервис «Voice input» (ASR) слушает запросы.\n"
                + "    // Клиент проекта 1 обращается сюда по адресу вида\n"
                + "    //   http://localhost:8087\n"
                + "    // который задаётся в настройках браузера → «Speech-to-Text Service URL».\n"
                + "    \"port\": " + DEFAULT_PORT + ",\n"
                + "\n"
                + "    // ============================================================\n"
                + "    //  Vosk: каталог с моделью\n"
                + "    // ============================================================\n"
                + "    // По умолчанию — модель из проекта 3 (VoskStenographer):\n"
                + "    //   " + DEFAULT_MODEL_PATH + "\n"
                + "    //\n"
                + "    // Другие модели из проекта 3 (пути можно скопировать сюда):\n"
                + "    //   " + MODEL_SUGGESTIONS[0] + "\n"
                + "    //   " + MODEL_SUGGESTIONS[1] + "\n"
                + "    //   " + MODEL_SUGGESTIONS[2] + "\n"
                + "    //\n"
                + "    // Также можно указать свой путь к модели — каталог, содержащий\n"
                + "    // am.conf, conf/, graph/, ivector/, ... .\n"
                + "    // Поддерживаются оба стиля слэшей: \"/\" и \"\\\\\".\n"
                + "    \"modelPath\": " + qModel + ",\n"
                + "\n"
                + "    // Частота дискретизации, ожидаемая моделью. Должна совпадать\n"
                + "    // с моделью Vosk и с тем, что присылает клиент (16 кГц — стандарт).\n"
                + "    \"sampleRate\": " + DEFAULT_SAMPLE_RATE + ",\n"
                + "\n"
                + "    // ============================================================\n"
                + "    //  Аутентификация\n"
                + "    // ============================================================\n"
                + "    // Список допустимых API-ключей (заголовок Authorization: Bearer …).\n"
                + "    // Пустой массив [] — принимается ЛЮБОЙ непустой ключ (удобно локально).\n"
                + "    \"apiKeys\": [],\n"
                + "\n"
                + "    // ============================================================\n"
                + "    //  Ограничения запроса\n"
                + "    // ============================================================\n"
                + "    // Максимальный размер тела запроса, байт.\n"
                + "    // 256 МБ — с большим запасом для 120-секундного WAV\n"
                + "    // (16 кГц / моно / 16 бит ≈ 3.8 МБ).\n"
                + "    \"maxBodyBytes\": " + DEFAULT_MAX_BODY + ",\n"
                + "\n"
                + "    // Печатать DEBUG-сообщения.\n"
                + "    \"debug\": false\n"
                + "}\n";
    }

    // ============================================================
    //  Геттеры
    // ============================================================

    public int         getPort()          { return port; }
    public String      getModelPath()     { return modelPath; }
    public int         getSampleRate()    { return sampleRate; }
    public List<String> getApiKeys()      { return apiKeys; }
    public long        getMaxBodyBytes()  { return maxBodyBytes; }
    public Path        getSourcePath()    { return sourcePath; }
    public boolean     isDebug()          { return debug; }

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
                '}';
    }
}