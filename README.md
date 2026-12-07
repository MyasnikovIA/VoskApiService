# VoskApiService — сервис офлайн-распознавания речи (ASR) по HTTP

REST-сервис на Java 21, оборачивающий офлайн-движок распознавания речи **Vosk** и предоставляющий простой HTTP API для преобразования аудио (WAV, PCM mono 16-bit 16 kHz) в текст.

Сервис предназначен для использования совместно с браузерным клиентом (проект 1), который записывает речь через `MediaRecorder` / `AudioWorklet`, кодирует её в WAV (`recorder.ts → encodeWav`) и отправляет на распознавание.

---

## Содержание

- [Возможности](#возможности)
- [Требования](#требования)
- [Сборка и запуск](#сборка-и-запуск)
- [Конфигурация](#конфигурация)
- [HTTP API](#http-api)
    - [`POST /v1/tools/asr` — распознавание речи](#post-v1toolsasr--распознавание-речи)
    - [`GET /health` — статус сервиса](#get-health--статус-сервиса)
    - [`GET /` — справка](#get---справка)
- [Примеры использования](#примеры-использования)
- [Архитектура](#архитектура)
- [Особенности и известные нюансы](#особенности-и-известные-нюансы)
- [Устранение неполадок](#устранение-неполадок)

---

## Возможности

- **Полностью офлайн** — никаких обращений к внешним API, всё распознавание идёт локально через Vosk.
- **Поддержка WAV и raw PCM** — если входные данные не начинаются с `RIFF`, они трактуются как raw PCM (16-bit LE, mono).
- **Валидация формата** — WAV должен быть PCM (`format=1`), mono, 16-bit; иначе клиент получит `400 Bad Request`.
- **Ограничение длины аудио** — максимум 120 секунд (защита от OOM).
- **Ограничение размера запроса** — по умолчанию 256 МБ, настраивается.
- **Аутентификация по API-ключу** — `Authorization: Bearer <key>` или заголовок `x-api-key`.
- **CORS** — открыт для любых origin (клиент может быть на другом порту/домене).
- **Автоматическое создание `config.json`** — если файла нет, он будет создан рядом с `.jar` (или в корне проекта при запуске из IDE) с подробными комментариями.
- **Поддержка комментариев в `config.json`** — парсер вырезает `//` и `/* */` перед стандартным JSON-разбором.
- **Health-check** — `/health` отдаёт статус готовности, частоту дискретизации и число активных запросов.
- **Логи с уровнями** — `INFO`/`WARN`/`ERROR`/`DEBUG`, переключается через `config.json`.

---

## Требования

- **JDK 21** (в `pom.xml` указаны `maven.compiler.source/target = 21`).
- **Maven 3.9+**.
- **Vosk-модель** — каталог вида `vosk-model-small-ru-0.22` (или другой модели Vosk).  
  Примеры путей — в константе `Config.MODEL_SUGGESTIONS`:
  ```
  C:/JavaProject/VoskStenographerConsole_003/vosk-model/vosk-model-small-ru-0.22
  C:/JavaProject/VoskStenographerConsole_003/vosk-model/vosk-model-ru-0.10
  /home/.../vosk-model-ru-0.10
  ```
- **Локальные библиотеки** в каталоге `lib/`:
    - `vosk-0.3.45.jar`
    - `jna-5.13.0.jar`

  Они подключены в `pom.xml` как `system`-зависимости, поэтому должны лежать именно там.

---

## Сборка и запуск

### Сборка

```bash
mvn -q clean package
```

Результат: `target/VoskApiService.jar` (см. `<finalName>` в `pom.xml`).

> Jar не является «uber-jar» — зависимости (`vosk`, `jna`, `json`) нужно положить рядом с jar или в classpath при запуске.

### Запуск

```bash
java -cp "VoskApiService.jar:lib/*" \
     -Djna.encoding=UTF-8 \
     ru.miacomsoft.api.vosk_api.Main
```

На Windows — разделитель `;`:

```bat
java -cp "VoskApiService.jar;lib/*" ^
     -Djna.encoding=UTF-8 ^
     ru.miacomsoft.api.vosk_api.Main
```

Параметр `-Djna.encoding=UTF-8` важен на Windows — без него нативные строки из Vosk могут приходить как кракозябры (см. [Особенности](#особенности-и-известные-нюансы)).

После запуска в консоли будет:

```
========================================
  Voice input (ASR) service
========================================
  JVM: 21.0.x ...
  OS:  Windows 10 ... / amd64
  user.dir: ...
Config loaded from: C:\...\config.json
Vosk model path (resolved): C:\...\vosk-model-small-ru-0.22
Vosk model directory exists (47.3 MB)
Loading Vosk model from: ...
Vosk model loaded in 1.23 sec (sampleRate=16000)
========================================
  Ready on http://127.0.0.1:8087
  POST /v1/tools/asr  — распознавание речи
  GET  /health        — статус
  GET  /              — справка
========================================
```

### Указание конфига

Порядок поиска `config.json`:

1. `-Dconfig=/abs/path/to/config.json`
2. Первый CLI-аргумент, не начинающийся с `-`:
   ```bash
   java -jar VoskApiService.jar /path/to/config.json
   ```
3. Файл `config.json` рядом с `.jar` (или в `target/classes` при запуске из IDE).
4. `./config.json` в текущем рабочем каталоге.
5. Если нигде нет — создаётся по умолчанию (см. ниже).

---

## Конфигурация

`config.json` (поддерживает `//` и `/* */` комментарии):

```jsonc
{
  // HTTP-сервер
  "port": 8087,

  // Путь к модели Vosk (каталог с am.conf, conf/, graph/, ivector/, ...)
  "modelPath": "C:/JavaProject/VoskStenographerConsole_003/vosk-model/vosk-model-small-ru-0.22",

  // Частота дискретизации (должна совпадать с моделью и клиентом)
  "sampleRate": 16000,

  // Список допустимых API-ключей. [] — принимается любой непустой ключ.
  "apiKeys": [],

  // Максимальный размер тела запроса, байт
  "maxBodyBytes": 268435456, // 256 MB

  // Печатать DEBUG-сообщения
  "debug": false
}
```

| Параметр       | По умолчанию | Описание                                                                 |
|----------------|--------------|--------------------------------------------------------------------------|
| `port`         | `8087`       | Порт HTTP-сервера                                                        |
| `modelPath`    | константа `DEFAULT_MODEL_PATH` | Абсолютный или относительный путь к модели Vosk        |
| `sampleRate`   | `16000`      | Частота дискретизации (Гц)                                               |
| `apiKeys`      | `[]`         | Массив допустимых ключей. Пустой массив — разрешён любой непустой ключ   |
| `maxBodyBytes` | `268435456`  | Максимальный размер тела запроса (256 МБ)                                |
| `debug`        | `false`      | Включает `[DEBUG]`-логи                                                  |

---

## HTTP API

Базовый URL по умолчанию: `http://127.0.0.1:8087`.

### `POST /v1/tools/asr` — распознавание речи

**Заголовки:**

| Заголовок        | Обязателен | Значение                                            |
|------------------|------------|-----------------------------------------------------|
| `Content-Type`   | да         | `multipart/form-data; boundary=...`                 |
| `Authorization`  | да*        | `Bearer <api-key>`                                  |
| `x-api-key`      | да*        | `<api-key>` (альтернатива `Authorization`)          |

\* Если в `config.apiKeys` пустой массив — принимается любой непустой ключ.

**Тело запроса:** `multipart/form-data`, одно поле `file` — WAV или raw PCM.

**Успешный ответ `200`:**

```json
{ "text": "привет как дела" }
```

**Ответы с ошибками:**

| Код   | Когда возвращается                                                       |
|-------|--------------------------------------------------------------------------|
| `400` | не `multipart/form-data`; нет boundary; нет поля `file`; битый WAV; неподходящий формат (не PCM/mono/16-bit); пустое аудио |
| `401` | отсутствует или неверный API-ключ                                       |
| `405` | метод не `POST`/`OPTIONS`                                               |
| `413` | тело запроса больше `maxBodyBytes`                                      |
| `500` | ошибка чтения тела; ошибка распознавания; внутренняя ошибка             |

Формат ошибки:

```json
{ "error": { "message": "..." } }
```

**CORS:** `Access-Control-Allow-Origin: *`, разрешены методы `POST, OPTIONS` и заголовки `Content-Type, Authorization, x-api-key, Accept`.

**Валидация аудио:**

- Если данные начинаются с `RIFF` — парсится как WAV:
    - поддерживается только `audioFormat=1` (PCM);
    - `channels=1` (mono);
    - `bitsPerSample=16`;
    - `data`-чанк не должен быть обрезан.
- Если не `RIFF` — трактуется как **raw PCM** (16-bit LE, mono, `sampleRate`).
- Максимальная длина — **120 секунд** (`VoskEngine.MAX_SECONDS`).

---

### `GET /health` — статус сервиса

**Ответ `200` (готов):**

```json
{
  "status": "ok",
  "ready": true,
  "sampleRate": 16000,
  "activeRequests": 0,
  "port": 8087
}
```

**Ответ `503` (модель не загружена):**

```json
{ "status": "not ready", "ready": false, "sampleRate": 16000, "activeRequests": 0 }
```

Метод, отличный от `GET`, — `405`.

---

### `GET /` — справка

Возвращает текстовую справку в `text/plain; charset=utf-8`:

```
Voice input (ASR) service
=========================

Endpoints:
  POST /v1/tools/asr   — распознавание речи
                          multipart/form-data, поле "file" (WAV, PCM mono 16-bit 16 kHz)
  GET  /health         — статус сервиса
  GET  /               — эта справка

Authorization: Bearer <api-key>
CORS: enabled
```

---

## Примеры использования

### `curl` — WAV-файл

```bash
curl -X POST http://127.0.0.1:8087/v1/tools/asr \
  -H "Authorization: Bearer my-secret-key" \
  -F "file=@audio.wav"
```

Ответ:

```json
{"text":"привет мир"}
```

### `curl` — raw PCM

```bash
curl -X POST http://127.0.0.1:8087/v1/tools/asr \
  -H "x-api-key: my-secret-key" \
  -H "Content-Type: multipart/form-data" \
  -F "file=@audio.raw"
```

### JavaScript (браузер)

```javascript
async function transcribe(blob, apiKey) {
  const fd = new FormData();
  fd.append('file', blob, 'audio.wav');

  const resp = await fetch('http://127.0.0.1:8087/v1/tools/asr', {
    method: 'POST',
    headers: { 'Authorization': `Bearer ${apiKey}` },
    body: fd,
  });

  if (!resp.ok) {
    const err = await resp.json().catch(() => ({}));
    throw new Error(err?.error?.message || `HTTP ${resp.status}`);
  }
  return (await resp.json()).text;
}
```

### Проверка готовности перед отправкой

```javascript
const health = await fetch('http://127.0.0.1:8087/health').then(r => r.json());
if (!health.ready) throw new Error('ASR service is not ready');
```

---

## Архитектура

```
┌─────────────────────────────────────────────────────────────────────┐
│                          Main (точка входа)                         │
│  • -Djna.encoding=UTF-8                                             │
│  • Config.load(args)                                                │
│  • Проверка каталога модели                                         │
│  • VoskEngine.init(modelPath, sampleRate)                           │
│  • HttpServer на порту cfg.port                                     │
│  • Маршруты: /v1/tools/asr, /health, /                        │
│  • Shutdown hook: server.stop + VoskEngine.close                    │
└─────────────────────────────────────────────────────────────────────┘
        │
        ├── AsrHandler      ──► MultipartParser, WavReader, VoskEngine
        │     • CORS, OPTIONS → 204
        │     • Auth: Bearer / x-api-key
        │     • Чтение тела с лимитом (readAllBytesWithLimit)
        │     • Разбор multipart → Part "file"
        │     • WavReader.readPcm → PCM
        │     • VoskEngine.transcribe → String
        │     • JSON { "text": "..." }
        │
        ├── HealthHandler   ──► VoskEngine, Config
        │     • { status, ready, sampleRate, activeRequests, port }
        │
        ├── RootHandler     ──► text/plain справка
        │
        ├── Config           — загрузка/парсинг config.json (с комментариями)
        │
        ├── VoskEngine       — Model + Recognizer (по одному на запрос)
        │     • MAX_SECONDS = 120
        │     • activeRequests (AtomicInteger)
        │     • fixMojibake (Windows/JNA)
        │
        ├── WavReader        — RIFF/WAVE → PCM (или raw PCM как есть)
        │
        └── Log              — уровни INFO/WARN/ERROR/DEBUG
```

**Потокобезопасность:** `Model` Vosk потокобезопасен и разделяется между запросами; `Recognizer` создаётся на каждый запрос в `try-with-resources`. `activeRequests` — `AtomicInteger` для мониторинга.

**Чтение тела:** в `AsrHandler` реализовано `readAllBytesWithLimit(InputStream, long)`, которое бросает `SizeLimitExceeded` при превышении лимита — ответ `413`.

**Разбор multipart:** `MultipartParser` — минимальный, поддерживает только то, что присылает клиент проекта 1 (одно поле `file`, без вложенных multipart, без `Content-Transfer-Encoding`).

---

## Особенности и известные нюансы

### 1. Mojibake на Windows (JNA + UTF-8)

`Main` устанавливает `System.setProperty("jna.encoding", "UTF-8")` до загрузки Vosk. Это лечит основную проблему с русскими буквами. Дополнительно `VoskEngine.fixMojibake` — «костыль», который пытается перекодировать текст, если в нём нет кириллицы, но есть подозрение на неверную интерпретацию UTF-8 как Windows-1251 или ISO-8859-1.

Если вы видите «кракозябры» в ответах:
- убедитесь, что JVM запущена с `-Djna.encoding=UTF-8`;
- проверьте, что модель Vosk русскоязычная;
- как временная мера — включите `debug: true` и посмотрите на сырой вывод Vosk в логе.

### 2. `debug_asr.raw`

`VoskEngine.transcribe` сохраняет **каждый** входящий PCM в файл `debug_asr.raw` в текущем рабочем каталоге. Это удобно для отладки, но:

- файл перезаписывается на каждом запросе;
- в продакшене это лишний I/O — при желании уберите блок `Files.write(Paths.get("debug_asr.raw"), pcm)`.

Также в лог печатается RMS-уровень аудио в дБ (`DEBUG: Audio RMS: ... dB`) — полезно, если распознавание «молчит»: возможно, клиент присылает тишину.

### 3. Ограничение 120 секунд

`VoskEngine.MAX_SECONDS = 120` — при превышении `transcribe` бросает `IOException("audio too long: …")`, что даёт клиенту `500`. Если нужно больше — увеличьте константу и, при необходимости, `maxBodyBytes`.

### 4. `maxBodyBytes` и размер WAV

По умолчанию 256 МБ — с большим запасом: 120 секунд 16 кГц / mono / 16 бит ≈ 3.8 МБ, плюс запас на multipart-обёртку. Лимит защищает от случайной отправки гигабайтных файлов.

### 5. Пустой `apiKeys`

Если `config.apiKeys` пуст (`[]`), сервис принимает **любой непустой** ключ. Это удобно для локальной разработки, но небезопасно при выставлении сервиса в сеть. Задайте список ключей перед продакшеном.

### 6. Jar не uber-jar

`pom.xml` собирает обычный jar с `Main-Class`. Зависимости `vosk` и `jna` подключены как `system` и должны лежать в `lib/`. При запуске передавайте `-cp "VoskApiService.jar:lib/*"` (или `;` на Windows).

### 7. `Config.MODEL_SUGGESTIONS`

Константы с примерами путей к моделям проекта 3 — используются:
- при создании `config.json` по умолчанию (в комментариях);
- в сообщении об ошибке, если каталог модели не существует.

Если у вас другая структура каталогов — поправьте `DEFAULT_MODEL_PATH` и `MODEL_SUGGESTIONS` в `Config.java` перед сборкой.

---

## Устранение неполадок

| Симптом | Причина / решение |
|---|---|
| `Config not loaded. Call Config.load(args) first.` | Где-то до `Config.load` вызван `Config.get()`. Обычно означает ошибку в `Main` или нестандартную точку входа. |
| `Vosk model directory does not exist: ...` | Неверный `modelPath` в `config.json`. Проверьте путь, наличие `am.conf`, `conf/`, `graph/`, `ivector/`. |
| `Failed to bind port 8087` | Порт занят. Измените `port` в `config.json` или остановите другой экземпляр. |
| `unsupported WAV format: 3 (expected PCM=1)` | WAV сжат (например, IEEE float или ADPCM). Клиент должен присылать PCM. |
| `unsupported WAV channels: 2` | Стерео. Клиент должен даунмиксить в mono. |
| `unsupported WAV bits: 24` | 24-битный WAV. Клиент должен конвертировать в 16-bit. |
| `audio too long: NN s` | Аудио длиннее 120 секунд. Увеличьте `MAX_SECONDS` или режьте на клиенте. |
| `request body too large (max ...)` | Превышен `maxBodyBytes`. Увеличьте лимит или сожмите аудио. |
| Ответ `{"text":""}` при явно непустом аудио | Тишина/шум, неверная модель, неверная частота дискретизации или mojibake. Смотрите `DEBUG: Audio RMS` в логе; проверьте `sampleRate` и язык модели. |
| Русский текст приходит «кракозябрами» | См. [Особенности → 1](#1-mojibake-на-windows-jna--utf-8). |
| `invalid multipart: ...` | Клиент формирует multipart нестандартно. Парсер минимальный — поддерживается только одно поле `file`. |

---

## Лицензия

Не указана в репозитории. Уточните у автора проекта.

## Связанные проекты

- **Проект 1** — браузерный клиент (запись + `recorder.ts` / `encodeWav`), отправляет аудио на этот сервис.
- **Проект 3** — `VoskStenographerConsole`, откуда берутся модели Vosk и примеры путей.