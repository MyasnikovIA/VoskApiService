# VoskApiService — сервис офлайн-распознавания речи (ASR) по HTTP

REST-сервис на Java 21, оборачивающий офлайн-движок распознавания речи **Vosk**.

## 💡 Зачем это было реализовано

`VoskApiService` — **отдельный HTTP-сервис офлайн-распознавания речи (ASR)**, который закрывает две задачи в экосистеме `UniversalAgentProxy`:

1. **Голосовой ввод в чате.** `ChatDemoNodeJS` умеет записывать речь в браузере (WAV, 16 kHz mono) и отправляет её на `POST /v1/tools/asr`, чтобы получить текст и вставить в поле ввода. Этот эндпоинт уже есть в шлюзе `DeepseekToOllamaApi`, но там он **встроен в шлюз** — а хотелось иметь возможность вынести ASR **на отдельную машину** (например, ту, к которой физически подключён микрофон), расшарить между несколькими клиентами и не тащить Vosk-модель в каждый экземпляр шлюза.

2. **Стенограф (транскрибация).** Отдельный сценарий — **записывать и расшифровывать речь в реальном времени**: микрофон, весь звук с наушников (созвоны в Zoom/Telegram/Discord) или звук конкретного приложения. Результаты (`[PARTIAL]` / `[RECOGNIZED]`) уходят в `TranscriptServer` (проект `Server_message.git`), который собирает их в общий поток. Это уже не «голосовой ввод», а **инструмент для транскрибации встреч и звонков**.

Отсюда и ключевые требования, определившие дизайн:

- **Полностью офлайн.** Vosk — локальный движок, никаких облачных ASR-сервисов и утечки аудио наружу. Модель (`vosk-model-small-ru-0.22`) лежит рядом, распознавание идёт на CPU.
- **Один сервис — два режима запуска.** Без аргументов открывается **GUI** (выбор модели, микрофона, имени устройства, адреса `TranscriptServer`, галочки «HTTP-сервер» и «захват микрофона») — удобно для настройки на рабочей машине. С аргументами — **headless-сервер** (позиционный `config.json` + оверрайды `--key=value`) — удобно для Docker / systemd / запуска на другом порту без правки файла.
- **Захват не только микрофона.** Поддержаны три источника звука:
  - **MIC** — обычный микрофон;
  - **LOOPBACK** — весь звук с устройства воспроизведения (WASAPI loopback на Windows, `Monitor of …` на Linux, BlackHole на macOS);
  - **PROCESS** — звук **конкретного процесса** (Windows 10 2004+, `ActivateAudioInterfaceAsync` с `AUDIOCLIENT_ACTIVATION_TYPE_PROCESS_LOOPBACK`). Это то, что нужно для «записать только Zoom/Telegram/Discord», не смешивая с музыкой и уведомлениями.
- **Интеграция с проектом 2.** Два пути пересылки в `TranscriptServer`: (а) пересылать результаты HTTP-запросов `/v1/tools/asr` (`forwardToTranscript=true`); (б) при `microphoneEnabled=true` — стримить `[PARTIAL]`/`[RECOGNIZED]` по мере распознавания. Очередь с приоритетом `RECOGNIZED`, ретраи, статистика `sentOk`/`sentFailed` в `/health`.
- **Совместимость с клиентом.** Тот же контракт, что и у ASR-эндпоинта шлюза: `POST /v1/tools/asr` (multipart, поле `file`), `Authorization: Bearer` / `x-api-key`, CORS, `/health`. `ChatDemoNodeJS` может ходить и в шлюз, и в `VoskApiService` — без изменений в коде клиента, только сменой URL.
- **Устойчивость к форматам.** WAV (PCM mono 16-bit) и raw PCM, валидация формата, лимит длины аудио 120 с, лимит тела запроса 256 МБ.

По сути это **вынесенный наружу ASR-движок**: минимальный HTTP-слой вокруг Vosk, который можно поставить рядом с микрофоном (или на машину, где идёт созвон), расшарить на несколько клиентов и подключить к стенографу. Встроенный в шлюз ASR остаётся для «всё в одном», а `VoskApiService` — для случаев, когда распознавание нужно **как отдельный сервис**.

И, как и остальные проекты репозитория, это ещё и **способ разобраться в технологии руками**: как устроен Vosk-стрим, как захватить системный звук через WASAPI loopback, как вытащить звук конкретного процесса через `ActivateAudioInterfaceAsync` + фиктивный COM-callback, как собрать из этого рабочий сервис с GUI и headless-режимом.


Два режима запуска:

- **GUI-режим** — запускается **без аргументов**. Открывается окно с настройками:
  путь к модели, выбор микрофона, имя устройства, адрес `TranscriptServer`,
  галочки «включить HTTP-сервер» и «захватывать микрофон».
- **Серверный режим** — запускается, если передан **хотя бы один аргумент**
  (позиционный путь к `config.json` или оверрайды `--key=value`).
  Работает headless: HTTP-сервер + опционально микрофон.

---

## Содержание

- [Возможности](#возможности)
- [Требования](#требования)
- [Сборка и запуск](#сборка-и-запуск)
    - [GUI-режим (без аргументов)](#gui-режим-без-аргументов)
    - [Серверный режим (с аргументами)](#серверный-режим-с-аргументами)
    - [CLI-оверрайды](#cli-оверрайды)
- [Конфигурация](#конфигурация)
- [HTTP API](#http-api)
- [Интеграция с проектом 2 (TranscriptServer)](#интеграция-с-проектом-2-transcriptserver)
- [Архитектура](#архитектура)
- [Устранение неполадок](#устранение-неполадок)

---

## Возможности

- **Полностью офлайн** — распознавание локально через Vosk.
- **Два режима запуска**: GUI (без аргументов) и серверный (с аргументами).
- **CLI-оверрайды** `--key=value` — переопределяют значения из `config.json`
  без правки файла (удобно для запуска в Docker / systemd / на разных портах).
- **GUI-панель управления** — выбор модели, микрофона, имени устройства,
  адреса `TranscriptServer`, вкл/выкл HTTP-сервера и захвата микрофона.
- **Сохранение настроек в `config.json`** из GUI (кнопка «Сохранить»).
- **Поддержка WAV и raw PCM**, валидация формата (PCM mono 16-bit).
- **Ограничение длины аудио** — 120 секунд.
- **Ограничение размера запроса** — 256 МБ по умолчанию.
- **Аутентификация** — `Authorization: Bearer` или `x-api-key`.
- **CORS** — открыт.
- **Health-check** — `/health` со статусом и статистикой интеграции.
- **Логи с уровнями** — `INFO/WARN/ERROR/DEBUG`.
- **Интеграция с проектом 2** — пересылка результатов в `TranscriptServer`.
- **Захват микрофона** — опционально, с выбором устройства по имени.

---

## Требования

- **JDK 21**.
- **Maven 3.9+**.
- **Vosk-модель** — каталог вида `vosk-model-small-ru-0.22`.
- **Локальные библиотеки** в `lib/`:
    - `vosk-0.3.45.jar`
    - `jna-5.13.0.jar`
- **Для GUI-режима** — графическое окружение (X11 / Windows / macOS).
- **Для захвата микрофона** — микрофон и работающий `TranscriptServer`.

---

## Сборка и запуск

### Сборка

```bash
mvn -q clean package
```

Результат: `target/VoskApiService.jar`.

### GUI-режим (без аргументов)

```bash
java -cp "VoskApiService.jar:lib/*" \
     -Djna.encoding=UTF-8 \
     ru.miacomsoft.api.vosk_api.Main
```

На Windows:

```bat
java -cp "VoskApiService.jar;lib/*" ^
     -Djna.encoding=UTF-8 ^
     ru.miacomsoft.api.vosk_api.Main
```

Открывается окно:

```
┌─ VoskApiService — панель управления ─────────────────────────────┐
│                                                                  │
│  ┌─ Модель Vosk ──────────────────────────────────────────────┐  │
│  │ [C:/.../vosk-model-small-ru-0.22           ] [ Обзор... ]  │  │
│  │ ✓ Модель найдена                                           │  │
│  └────────────────────────────────────────────────────────────┘  │
│                                                                  │
│  ┌─ Источник звука (микрофон) ────────────────────────────────┐  │
│  │ Устройство: [(по умолчанию) ▼] [↻]                         │  │
│  │ [ ] Захватывать микрофон (потоковое распознавание)         │  │
│  └────────────────────────────────────────────────────────────┘  │
│                                                                  │
│  ┌─ Стенограф (Server_message.git) ─────────────────────────────────────┐  │
│  │ Имя устройства: [my-pc              ]                      │  │
│  │ Адрес сервера:  [http://localhost:8080]                    │  │
│  │ [ ] Пересылать результат POST /v1/tools/asr в стенограф    │  │
│  └────────────────────────────────────────────────────────────┘  │
│                                                                  │
│  ┌─ HTTP-сервер ──────────────────────────────────────────────┐  │
│  │ [x] Включить HTTP-сервер /v1/tools/asr                     │  │
│  │ Порт:     [8087]                                           │  │
│  │ API-ключи:[               ]                                │  │
│  └────────────────────────────────────────────────────────────┘  │
│                                                                  │
│  ┌─ Дополнительно ────────────────────────────────────────────┐  │
│  │ [ ] DEBUG-логи                                             │  │
│  └────────────────────────────────────────────────────────────┘  │
│                                                                  │
│  ● Готово к запуску                                              │
│                                       [💾 Сохранить] [▶ Запустить] [■ Остановить] │
└──────────────────────────────────────────────────────────────────┘
```

**Что делает GUI:**
- **Обзор...** — выбор каталога модели через файловый диалог.
- **↻** — обновить список входных аудиоустройств.
- **💾 Сохранить** — собрать значения из полей и записать в `config.json`.
- **▶ Запустить** — сохранить настройки, загрузить модель Vosk,
  поднять HTTP-сервер (если включён) и/или запустить захват микрофона.
- **■ Остановить** — остановить HTTP-сервер и микрофон (модель Vosk
  остаётся загруженной; при смене пути к модели и повторном запуске —
  перезагружается).
- При закрытии окна настройки автоматически сохраняются в `config.json`.

Индикатор модели (`✓ Модель найдена` / `✗ Каталог не существует` / `⚠ ...`)
обновляется на лету при редактировании пути.

### Серверный режим (с аргументами)

```bash
java -cp "VoskApiService.jar:lib/*" \
     -Djna.encoding=UTF-8 \
     ru.miacomsoft.api.vosk_api.Main \
     /path/to/config.json
```

или с оверрайдами:

```bash
java -cp "VoskApiService.jar:lib/*" \
     -Djna.encoding=UTF-8 \
     ru.miacomsoft.api.vosk_api.Main \
     --port=8088 \
     --deviceName=room-1 \
     --transcriptServerUrl=http://192.168.1.10:8080 \
     --microphoneEnabled=true \
     --audioDevice="USB Microphone"
```

Серверный режим **не открывает окно** — работает в консоли.

### CLI-оверрайды

Работают только в серверном режиме (при наличии аргументов).
Переопределяют значения из `config.json` **на время запуска**;
файл `config.json` не изменяется.

| Оверрайд | Пример | Описание |
|---|---|---|
| `--port=NNNN` | `--port=8088` | Порт HTTP-сервера |
| `--modelPath=/path` | `--modelPath=C:/models/vosk-ru` | Каталог модели Vosk |
| `--sampleRate=NNNN` | `--sampleRate=16000` | Частота дискретизации |
| `--apiKeys=k1,k2` | `--apiKeys=secret1,secret2` | Список ключей через запятую (пусто = любой непустой) |
| `--maxBodyBytes=NNNN` | `--maxBodyBytes=100000000` | Лимит тела запроса |
| `--deviceName=name` | `--deviceName=room-1` | Имя устройства в сообщениях для проекта 2 |
| `--transcriptServerUrl=url` | `--transcriptServerUrl=http://host:8080` | URL `TranscriptServer` |
| `--forwardToTranscript=true\|false` | `--forwardToTranscript=true` | Пересылать ли результаты HTTP-запросов |
| `--microphoneEnabled=true\|false` | `--microphoneEnabled=true` | Захватывать ли микрофон |
| `--serverEnabled=true\|false` | `--serverEnabled=false` | Запускать ли HTTP-сервер |
| `--audioDevice=name` | `--audioDevice=USB Microphone` | Имя входного аудиоустройства |
| `--debug=true\|false` | `--debug=true` | DEBUG-логи |

Булевы значения: `true/1/yes/on` и `false/0/no/off` (case-insensitive).

Позиционный аргумент без `-` — путь к `config.json`:

```bash
java -cp ... Main /etc/vosk-api/config.json --port=9000
```

---

## Конфигурация

`config.json` (поддерживает `//` и `/* */` комментарии):

```jsonc
{
  "port": 8087,
  "modelPath": "C:/JavaProject/VoskStenographerConsole_003/vosk-model/vosk-model-small-ru-0.22",
  "sampleRate": 16000,
  "apiKeys": [],
  "maxBodyBytes": 268435456,

  // ---- Интеграция с проектом 2 ----
  "deviceName": "vosk-api-server",
  "transcriptServerUrl": "http://localhost:8080",
  "forwardToTranscript": false,
  "microphoneEnabled": false,

  // ---- Сервер / GUI ----
  "serverEnabled": true,
  "audioDevice": "",

  "debug": false
}
```

| Параметр | По умолчанию | Описание |
|---|---|---|
| `port` | `8087` | Порт HTTP-сервера |
| `modelPath` | `DEFAULT_MODEL_PATH` | Путь к модели Vosk |
| `sampleRate` | `16000` | Частота дискретизации (Гц) |
| `apiKeys` | `[]` | Допустимые ключи. `[]` — любой непустой ключ |
| `maxBodyBytes` | `268435456` | Лимит тела запроса (256 МБ) |
| `deviceName` | имя хоста / `vosk-api-server` | Имя «устройства» в сообщениях для проекта 2 |
| `transcriptServerUrl` | `http://localhost:8080` | URL `TranscriptServer` |
| `forwardToTranscript` | `false` | Пересылать ли результаты `/v1/tools/asr` в проект 2 |
| `microphoneEnabled` | `false` | Запускать ли захват микрофона |
| `serverEnabled` | `true` | Запускать ли HTTP-сервер (в GUI — галочка) |
| `audioDevice` | `""` | Имя входного аудиоустройства. `""` — по умолчанию |
| `debug` | `false` | DEBUG-логи |

> При запуске из GUI кнопка «Сохранить» записывает `config.json` **без комментариев**
> (чистый JSON). Комментарии из исходного шаблона при этом теряются — это нормально,
> они нужны только как подсказка при первом создании файла.

## Источники звука

Зависит от ОС. GUI показывает только доступные на текущей платформе.

| Платформа | MIC | LOOPBACK (весь звук с наушников) | PROCESS (звук одной программы) |
|---|---|---|---|
| **Windows 10 2004+** (build ≥ 19041) | ✅ | ✅ | ✅ |
| **Windows 8 / 10 < 2004** | ✅ | ✅ | ❌ |
| **Windows 7** | ✅ | ❌ (WASAPI есть, но без loopback-флага) | ❌ |
| **Linux** (PulseAudio/PipeWire) | ✅ (включая `Monitor of …`) | ❌ | ❌ |
| **macOS** | ✅ (с BlackHole / Soundflower) | ❌ | ❌ |

### Формат `audioDevice` в `config.json`

| Значение | Источник |
|---|---|
| `""` | микрофон по умолчанию |
| `"mic:<name>"` | конкретный микрофон / Stereo Mix / Monitor of … / BlackHole |
| `"loopback:<endpointId>"` | весь звук с выбранного устройства воспроизведения (Windows) |
| `"process:<pid>"` | звук конкретного процесса (Windows 10 2004+) |

### Как это работает

**LOOPBACK (Windows, любой билд с WASAPI)** — `WasapiLoopback`:
- `IMMDeviceEnumerator::EnumAudioEndpoints(eRender, DEVICE_STATE_ACTIVE)`
- `IAudioClient::Initialize(SHARED, AUDCLNT_STREAMFLAGS_LOOPBACK, 500ms, mixFormat)`
- `IAudioCaptureClient::GetBuffer` → конвертация в 16-bit LE mono `sampleRate` → Vosk.

**PROCESS (Windows 10 2004+)** — `WasapiProcessLoopback`:
- `mmdevapi!ActivateAudioInterfaceAsync(L"VAD\\Process_Loopback", IID_IAudioClient, &propVariant, completionHandler, &op)`
- `propVariant` — `VT_BLOB`, содержит `AUDIOCLIENT_ACTIVATION_PARAMS`:
  - `ActivationType = AUDIOCLIENT_ACTIVATION_TYPE_PROCESS_LOOPBACK`
  - `TargetProcessId = PID`
  - `ProcessLoopbackMode = PROCESS_LOOPBACK_MODE_INCLUDE_TARGET_PROCESS_TREE`
- Фиктивный COM-объект `IActivateAudioInterfaceCompletionHandler` (vtable из 4 указателей) — ловит `ActivateCompleted`.
- В callback: `IActivateAudioInterfaceAsyncOperation::GetActivateResult` → `IAudioClient*`.
- Дальше — как в LOOPBACK.

### Что выбрать

- **«Только голос из Zoom/Telegram/Discord»** → PROCESS с PID этого приложения.
- **«Весь звук с наушников»** → LOOPBACK (или MIC с `Monitor of …` на Linux / BlackHole на macOS).
- **«Микрофон»** → MIC.

### Отличие PROCESS от LOOPBACK

PROCESS захватывает **только** звук указанного процесса и его дочерних процессов (`INCLUDE_TARGET_PROCESS_TREE`).
LOOPBACK захватывает **всё**, что играет на выбранном устройстве воспроизведения:
музыка, уведомления, реклама, голоса созвонов, системные звуки — всё вместе.

### Проверка поддержки

В `/health` есть блок `platform`:

```json
"platform": {
  "os": "Windows 11",
  "windows": true,
  "windowsBuild": 22631,
  "deviceLoopback": true,
  "processLoopback": true
}

---

## HTTP API

Базовый URL: `http://127.0.0.1:8087` (порт из `config.json` / `--port`).

### `POST /v1/tools/asr`

**Заголовки:** `Content-Type: multipart/form-data`, `Authorization: Bearer <key>` (или `x-api-key`).

**Тело:** поле `file` — WAV (PCM mono 16-bit) или raw PCM.

**200:** `{ "text": "привет мир" }`

**Ошибки:** `400` / `401` / `405` / `413` / `500` — формат `{ "error": { "message": "..." } }`.

### `GET /health`

```json
{
  "status": "ok",
  "ready": true,
  "sampleRate": 16000,
  "activeRequests": 0,
  "port": 8087,
  "transcript": {
    "enabled": true,
    "deviceName": "my-pc",
    "serverUrl": "http://localhost:8080",
    "forwardToTranscript": true,
    "microphoneEnabled": false,
    "sentOk": 12,
    "sentFailed": 0
  }
}
```

### `GET /`

Текстовая справка `text/plain; charset=utf-8` с текущими параметрами интеграции.

---

## Интеграция с проектом 2 (TranscriptServer)

`TranscriptServer` (Server_message.git) принимает `POST /` с URL-encoded телом:

```
[PARTIAL][clientName]text
[RECOGNIZED][clientName]text
```

`VoskApiService` отправляет такие сообщения в двух случаях:

### Режим 1: пересылка результатов HTTP-запросов (`forwardToTranscript=true`)

1. Клиент шлёт WAV на `POST /v1/tools/asr`.
2. Сервис распознаёт текст через Vosk.
3. Текст возвращается клиенту **и** отправляется в `TranscriptServer` как
   `[RECOGNIZED][<deviceName>]text`.

### Режим 2: захват микрофона (`microphoneEnabled=true`)

1. Сервис открывает `TargetDataLine` (микрофон на машине сервиса)
   в формате PCM signed 16-bit LE mono `sampleRate`.
2. Звук режется на чанки по 100 мс → `VoskEngine.Stream`.
3. Partial → `[PARTIAL][<deviceName>]text`, финал → `[RECOGNIZED][<deviceName>]text`.
4. Устройство выбирается по `audioDevice` (точное или частичное совпадение имени
   микшера); пусто — устройство по умолчанию.

### Очередь и ретраи

`TranscriptClient` — ограниченная очередь (512 сообщений) + поток-демон.
`PARTIAL` вытесняются при переполнении; `RECOGNIZED` приоритетнее.
При сетевой ошибке — 1 ретрай (500 мс). Статистика `sentOk`/`sentFailed`
доступна в `/health`.

---

## Архитектура

```
Main
 ├─ args.length > 0 ?  runServerMode()  :  runGuiMode()
 │
 ├─ SERVER MODE
 │   • Config.load(args)  (с CLI-оверрайдами)
 │   • VoskEngine.init(modelPath)
 │   • TranscriptClient.init(...)     (если forward/mic)
 │   • MicrophoneCapture(audioDevice) (если mic)
 │   • ServerManager.start(port)      (если serverEnabled)
 │   • shutdown hook: mic.stop + server.stop + client.close + vosk.close
 │
 └─ GUI MODE
     • GuiApp (Swing)
       ├─ выбор модели / микрофона / deviceName / transcriptUrl
       ├─ галочки: serverEnabled, microphoneEnabled, forwardToTranscript
       ├─ 💾 Сохранить → Config.save()
       ├─ ▶ Запустить → VoskEngine.init (+ reload при смене пути)
       │                ServerManager.start / MicrophoneCapture.start
       └─ ■ Остановить → ServerManager.stop / MicrophoneCapture.stop
                         (модель Vosk остаётся загруженной)
```

---

## Устранение неполадок

| Симптом | Причина / решение |
|---|---|
| `Vosk model directory does not exist` | Неверный `modelPath`. Проверьте путь в GUI или `--modelPath=...` |
| `Failed to bind port 8087` | Порт занят. Смените в GUI или `--port=...` |
| GUI не открывается (серверный режим) | Переданы аргументы → запущен headless. Уберите аргументы |
| `Nothing to do: serverEnabled=false and microphoneEnabled=false` | В серверном режиме оба режима выключены — включите хотя бы один |
| `microphoneEnabled=true, но TranscriptClient не инициализирован` | Внутренняя ошибка — проверьте `Main` |
| `MicrophoneCapture: device not found ... falling back to default` | Указанного `audioDevice` нет. GUI покажет реальный список по кнопке ↻ |
| `MicrophoneCapture: line not supported for format` | Нет микрофона / ОС не поддерживает `TargetDataLine` |
| `TranscriptClient: queue full, dropping ...` | `TranscriptServer` недоступен, очередь переполнена |
| Русский текст «кракозябрами» | Запускайте с `-Djna.encoding=UTF-8` (Main уже ставит это свойство) |
| `{"text":""}` при непустом аудио | Тишина/шум, неверная модель или частота. Смотрите `DEBUG: Audio RMS` |
| Сообщения в проекте 2 под одним именем | Несколько экземпляров используют одинаковый `deviceName`. Задайте уникальные |
| GUI: `⚠ Каталог существует, но не похож на модель Vosk` | В каталоге нет `am.conf` / `conf/` / `graph/` — это не модель Vosk |
| GUI: после смены модели и «Запустить» — старая модель | Модель перезагружается автоматически при смене пути (см. лог `model path changed → reloading`) |
