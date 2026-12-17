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
  карточки каналов (источники звука), параметры HTTP-сервера, адрес `TranscriptServer`.
- **Серверный режим** — запускается, если передан **хотя бы один аргумент**
  (любой, не имеет значения). Работает headless: HTTP-сервер + опционально
  захват звука.

> Путь к `config.json` задаётся системным свойством `-Dconfig=/abs/path.json`.
> Позиционные аргументы **не** являются путём к `config.json` — они лишь
> включают серверный режим. Без `-Dconfig` файл ищется рядом с `.jar`,
> затем в рабочем каталоге, иначе создаётся по умолчанию.

---

## Содержание

- [Возможности](#возможности)
- [Требования](#требования)
- [Сборка и запуск](#сборка-и-запуск)
    - [GUI-режим (без аргументов)](#gui-режим-без-аргументов)
    - [Серверный режим (с аргументами)](#серверный-режим-с-аргументами)
    - [CLI-оверрайды](#cli-оверрайды)
- [Конфигурация](#конфигурация)
- [Многоканальный режим (channels)](#многоканальный-режим-channels)
- [Источники звука](#источники-звука)
- [HTTP API](#http-api)
- [Интеграция с проектом 2 (TranscriptServer)](#интеграция-с-проектом-2-transcriptserver)
- [Архитектура](#архитектура)
- [Устранение неполадок](#устранение-неполадок)

---

## Возможности

- **Полностью офлайн** — распознавание локально через Vosk.
- **Два режима запуска**: GUI (без аргументов) и серверный (с аргументами).
- **CLI-оверрайды** `--key=value` — переопределяют значения из `config.json`
  без правки файла.
- **Многоканальный захват** — массив `channels` в `config.json` и карточки в GUI.
  Каждый канал: **своя копия модели Vosk**, **свой источник звука**,
  **своё `deviceName`**.
- **Три типа источников звука**:
    - `MIC` — микрофон / Stereo Mix / Monitor of … / BlackHole;
    - `LOOPBACK` — весь звук с устройства воспроизведения (WASAPI, Windows);
    - `PROCESS` — звук конкретного процесса (Application Loopback API, Windows 10 2004+).
- **GUI-панель управления** — карточки каналов, выбор модели, выбор источника
  звука (с фильтрацией по вводу), имя устройства, адрес `TranscriptServer`,
  вкл/выкл HTTP-сервера.
- **Сохранение настроек в `config.json`** из GUI (кнопка «Сохранить»).
- **Поддержка WAV и raw PCM**, валидация формата (PCM mono 16-bit).
- **Ограничение длины аудио** — 120 секунд.
- **Ограничение размера запроса** — 256 МБ по умолчанию.
- **Аутентификация** — `Authorization: Bearer` или `x-api-key`.
- **CORS** — открыт.
- **Health-check** — `/health` со статусом, платформенными возможностями и
  статистикой интеграции.
- **Логи с уровнями** — `INFO/WARN/ERROR/DEBUG`.
- **Интеграция с проектом 2** — пересылка результатов в `TranscriptServer`
  (`[PARTIAL]` / `[RECOGNIZED]`).
- **Определение версии Windows** через `ntdll!RtlGetVersion` — платформа,
  build, поддержка `device-loopback` и `process-loopback`.

---

## Требования

- **JDK 21**.
- **Maven 3.9+**.
- **Vosk-модель** — каталог вида `vosk-model-small-ru-0.22`.
- **Локальные библиотеки** в `lib/`:
    - `vosk-0.3.45.jar`
    - `jna-5.13.0.jar`
- **Для GUI-режима** — графическое окружение (X11 / Windows / macOS).
- **Для `process:`-захвата** — Windows 10 версии 2004 (build **19041**) или новее.
- **Для `loopback:`-захвата** — Windows с WASAPI (любая версия).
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
┌─ VoskApiService — панель управления ─────────────────────────────────────┐
│                                                                          │
│  ┌─ Каналы распознавания (источники звука) ─────────────────────────────┐│
│  │ Каждая карточка — отдельный поток: своя модель Vosk, свой источник   ││
│  │ звука и своё имя для TranscriptServer.         [+ Добавить канал]    ││
│  │                                                                      ││
│  │  ┌─ Канал #1 ──────────────────────────────────────────────────────┐ ││
│  │  │ Модель Vosk: [C:/.../vosk-model-ru-0.10      ] [Обзор...]       │ ││
│  │  │ ✓ Модель найдена (будет загружена в отдельном экземпляре)       │ ││
│  │  │ Источник звука: [[LOOPBACK] Динамики ▼] [↻]                     │ ││
│  │  │ Имя устройства: [Динамики        ] [x] Включён [✕]              │ ││
│  │  └─────────────────────────────────────────────────────────────────┘ ││
│  │                                                                      ││
│  │  ┌─ Канал #2 ──────────────────────────────────────────────────────┐ ││
│  │  │ Модель Vosk: [C:/.../vosk-model-small-ru-0.22] [Обзор...]       │ ││
│  │  │ ✓ Модель найдена                                                │ ││
│  │  │ Источник звука: [[MIC] Микрофон (USB Microphone) ▼] [↻]         │ ││
│  │  │ Имя устройства: [MIC             ] [x] Включён [✕]              │ ││
│  │  └─────────────────────────────────────────────────────────────────┘ ││
│  └──────────────────────────────────────────────────────────────────────┘│
│                                                                          │
│  ┌─ Стенограф (Server_message) ─────────────────────────────────────────┐│
│  │ Имя устройства (для HTTP-пересылки): [my-pc            ]             ││
│  │ Адрес сервера:                       [http://localhost:8080]         ││
│  │ [ ] Пересылать результат POST /v1/tools/asr в стенограф              ││
│  └──────────────────────────────────────────────────────────────────────┘│
│                                                                          │
│  ┌─ HTTP-сервер ────────────────────────────────────────────────────────┐│
│  │ [x] Включить HTTP-сервер /v1/tools/asr                               ││
│  │ Порт:       [8087]                                                   ││
│  │ API-ключи:  [                ]                                       ││
│  └──────────────────────────────────────────────────────────────────────┘│
│                                                                          │
│  ┌─ Дополнительно ──────────────────────────────────────────────────────┐│
│  │ [ ] DEBUG-логи                                                       ││
│  └──────────────────────────────────────────────────────────────────────┘│
│                                                                          │
│  ● Сервис работает                                                       │
│  Режимы: HTTP :8087 | Каналы: 2 | FORWARD → http://localhost:8080        │
│                          [💾 Сохранить] [▶ Запустить] [■ Остановить]     │
└──────────────────────────────────────────────────────────────────────────┘
```

**Что делает GUI:**

- **+ Добавить канал** — добавить карточку канала.
- В карточке:
    - **Обзор...** — выбор каталога модели через файловый диалог;
    - индикатор состояния модели обновляется на лету (`✓` / `✗` / `⚠`);
    - **Фильтруемый выпадающий список** источников звука — начните печатать
      для фильтрации, `▼` / `↓` открывают полный список, `↑/↓/Enter/Esc`
      работают с клавиатуры;
    - **↻** — обновить список источников звука (общий список для всех карточек);
    - **Имя устройства** — уходит в `TranscriptServer` в сообщениях этого канала;
    - **Включён** — галочка; снятая карточка не запускается;
    - **✕** — удалить карточку.
- **Имя устройства (для HTTP-пересылки)** — `deviceName` для `forwardToTranscript`
  (`POST /v1/tools/asr`); у каждого канала своё имя в карточке.
- **Пересылать результат POST /v1/tools/asr в стенограф** — глобальная галочка
  `forwardToTranscript`.
- **Включить HTTP-сервер /v1/tools/asr** — глобальная галочка `serverEnabled`.
- **💾 Сохранить** — собрать значения из полей и записать в `config.json`.
- **▶ Запустить** — сохранить настройки, загрузить модели Vosk, поднять
  HTTP-сервер (если включён) и запустить `MultiChannelManager` со всеми
  включёнными карточками.
- **■ Остановить** — остановить HTTP-сервер и `MultiChannelManager`
  (модель Vosk для HTTP остаётся загруженной).
- При закрытии окна настройки автоматически сохраняются в `config.json`.

> В GUI-режиме одиночный захват микрофона (`microphoneEnabled`) заменён на
> карточки каналов. При сохранении из GUI `microphoneEnabled` всегда `false`.

### Серверный режим (с аргументами)

```bash
java -cp "VoskApiService.jar:lib/*" \
     -Djna.encoding=UTF-8 \
     ru.miacomsoft.api.vosk_api.Main \
     server
```

Серверный режим **не открывает окно** — работает в консоли. Параметры берутся
из `config.json` (через `-Dconfig=...` или поиск рядом с jar / в cwd), а
`--key=value` переопределяют их на время запуска.

С оверрайдами:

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

С явным `config.json`:

```bash
java -Dconfig=/etc/vosk-api/config.json \
     -cp "VoskApiService.jar:lib/*" \
     ru.miacomsoft.api.vosk_api.Main \
     --port=9000
```

### CLI-оверрайды

Работают **только в серверном режиме** (при наличии хотя бы одного аргумента).
Переопределяют значения из `config.json` **на время запуска**; файл
`config.json` не изменяется. `channels` через CLI не переопределяются.

| Оверрайд | Пример | Описание |
|---|---|---|
| `--port=NNNN` | `--port=8088` | Порт HTTP-сервера |
| `--modelPath=/path` | `--modelPath=C:/models/vosk-ru` | Каталог модели Vosk |
| `--sampleRate=NNNN` | `--sampleRate=16000` | Частота дискретизации |
| `--apiKeys=k1,k2` | `--apiKeys=secret1,secret2` | Список ключей через запятую (пусто = любой непустой) |
| `--maxBodyBytes=NNNN` | `--maxBodyBytes=100000000` | Лимит тела запроса |
| `--deviceName=name` | `--deviceName=room-1` | Имя устройства в сообщениях для проекта 2 (и fallback для каналов) |
| `--transcriptServerUrl=url` | `--transcriptServerUrl=http://host:8080` | URL `TranscriptServer` |
| `--forwardToTranscript=true\|false` | `--forwardToTranscript=true` | Пересылать ли результаты HTTP-запросов |
| `--microphoneEnabled=true\|false` | `--microphoneEnabled=true` | Одиночный захват микрофона (если каналов нет) |
| `--serverEnabled=true\|false` | `--serverEnabled=false` | Запускать ли HTTP-сервер |
| `--audioDevice=name` | `--audioDevice=USB Microphone` | Имя входного аудиоустройства для одиночного режима |
| `--debug=true\|false` | `--debug=true` | DEBUG-логи |

Булевы значения: `true/1/yes/on` и `false/0/no/off` (case-insensitive).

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

  // ---- Многоканальный захват ----
  // Если массив не пуст и есть хотя бы одна enabled-карточка,
  // запускается многоканальный режим; иначе — одиночный (microphoneEnabled).
  "channels": [
    {
      "modelPath": "C:/models/vosk-model-ru-0.10",
      "audioDevice": "loopback:{0.0.0.00000000}.{75782296-5815-49a4-b35a-3d283b947226}",
      "deviceName": "Динамики",
      "enabled": true
    },
    {
      "modelPath": "C:/models/vosk-model-small-ru-0.22",
      "audioDevice": "mic:Микрофон (USB Microphone)",
      "deviceName": "MIC",
      "enabled": true
    }
  ],

  "debug": false
}
```

| Параметр | По умолчанию | Описание |
|---|---|---|
| `port` | `8087` | Порт HTTP-сервера |
| `modelPath` | `DEFAULT_MODEL_PATH` | Путь к модели Vosk (HTTP-сервер + fallback для каналов) |
| `sampleRate` | `16000` | Частота дискретизации (Гц) |
| `apiKeys` | `[]` | Допустимые ключи. `[]` — любой непустой ключ |
| `maxBodyBytes` | `268435456` | Лимит тела запроса (256 МБ) |
| `deviceName` | имя хоста / `vosk-api-server` | Имя «устройства» для HTTP-пересылки; fallback для `channels[i].deviceName` |
| `transcriptServerUrl` | `http://localhost:8080` | URL `TranscriptServer` |
| `forwardToTranscript` | `false` | Пересылать ли результаты `/v1/tools/asr` в проект 2 |
| `microphoneEnabled` | `false` | Одиночный захват микрофона (используется, только если нет enabled-каналов) |
| `serverEnabled` | `true` | Запускать ли HTTP-сервер |
| `audioDevice` | `""` | Источник звука для одиночного режима |
| `channels` | `[]` | Массив карточек многоканального захвата (см. ниже) |
| `debug` | `false` | DEBUG-логи |

> При запуске из GUI кнопка «Сохранить» записывает `config.json` **без комментариев**
> (чистый JSON). Комментарии из исходного шаблона при этом теряются.

---

## Многоканальный режим (channels)

Сервис поддерживает **параллельный захват звука из нескольких источников**
одновременно. Каждый канал — это:

- **своя копия модели Vosk** (загружается через `VoskEngine.createInstance` —
  даже при одинаковом `modelPath` два канала откроют две независимые модели
  в памяти);
- **свой источник звука** (`mic:...` / `loopback:...` / `process:...`);
- **своё имя устройства** для отправки в `TranscriptServer` —
  `[RECOGNIZED][<deviceName>]text`;
- **свой `VoskEngine.Stream`** — распознавание идёт в отдельных потоках
  без взаимных блокировок.

### Схема `channels` в `config.json`

```jsonc
"channels": [
  {
    "modelPath": "C:/models/vosk-model-ru-0.10",
    "audioDevice": "loopback:{0.0.0.00000000}.{75782296-5815-49a4-b35a-3d283b947226}",
    "deviceName": "Динамики",
    "enabled": true
  },
  {
    "modelPath": "C:/models/vosk-model-small-ru-0.22",
    "audioDevice": "mic:Микрофон (USB Microphone)",
    "deviceName": "MIC",
    "enabled": true
  }
]
```

| Поле | Описание |
|---|---|
| `modelPath` | Каталог модели Vosk. Если пусто — берётся глобальный `modelPath`. |
| `audioDevice` | Источник звука: `""` / `mic:<name>` / `loopback:<endpointId>` / `process:<pid>`. |
| `deviceName` | Имя, под которым текст уходит в `TranscriptServer`. Если пусто — `deviceName + "-ch" + (i+1)`. |
| `enabled` | Галочка «включён». `false` — канал не запускается. |

### Выбор режима

`Main.runServerMode` / `GuiApp.startService`:

1. Если `channels` содержит **хотя бы одну** карточку с `enabled: true` —
   запускается **многоканальный режим** через `MultiChannelManager`.
2. Иначе, если `microphoneEnabled: true` — одиночный захват микрофона
   (`MicrophoneCapture`, статический `VoskEngine`).
   *В GUI-режиме этого пункта нет — только каналы.*
3. Иначе — захват звука не ведётся (остаётся только HTTP-сервер).

### Общий TranscriptClient

Все каналы используют **один** `TranscriptClient` (одна очередь, один
HTTP-воркер). Имя устройства передаётся **на уровне сообщения** —
перегрузка `sendRecognized(text, deviceName)` / `sendPartial(text, deviceName)`.
Поэтому `[RECOGNIZED][Динамики]...` и `[RECOGNIZED][MIC]...` не путаются.

### Память

Каждый канал = своя модель Vosk в памяти.
`vosk-model-small-ru-0.22` (~50 МБ) — 2 канала ≈ 100 МБ.
`vosk-model-ru-0.10` (~1.8 ГБ) — 2 канала ≈ 3.6 ГБ.
Планируйте RAM соответственно.

### GUI

Карточки каналов в GUI (см. скриншот в разделе «GUI-режим»):

- **«+ Добавить канал»** — добавить карточку;
- путь к модели + кнопка **Обзор...** + индикатор (✓/✗/⚠);
- **Источник звука** — `FilterableDeviceComboBox`: ввод текста фильтрует
  список, `▼` открывает полный список, `↑/↓/Enter/Esc` работают с клавиатуры;
- **↻** — обновить список источников (общий для всех карточек);
- **Имя устройства** — в карточке, уходит в `TranscriptServer`;
- **Включён** — галочка;
- **✕** — удалить карточку.

---

## Источники звука

Зависит от ОС. GUI показывает только доступные на текущей платформе.

| Платформа | MIC | LOOPBACK (весь звук с наушников) | PROCESS (звук одной программы) |
|---|---|---|---|
| **Windows 10 2004+** (build ≥ 19041) | ✅ | ✅ | ✅ |
| **Windows 8 / 10 < 2004** | ✅ | ✅ | ❌ |
| **Windows 7** | ✅ | ❌ | ❌ |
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

**MIC (любая ОС)** — `MicrophoneCapture`:

- `javax.sound.sampled.TargetDataLine`.
- Если формат устройства не совпадает с `sampleRate` / mono / 16-bit LE —
  конвертируется (downmix + линейный ресемплинг).
- Пустое имя `audioDevice` — устройство по умолчанию; имя ищется по точному
  и частичному совпадению с `Mixer.Info.getName()`.

### Перечисление процессов (`ProcessEnumerator`)

Для `process:<pid>` в GUI показывается список user-процессов:

- исключён собственный процесс;
- исключены системные каталоги (`System32`, `SysWOW64`, `WinSxS`, `SystemApps`, `Servicing`);
- сортировка по имени (case-insensitive), затем по PID.

Это **не** «только процессы, которые сейчас выводят звук» — для этого нужен
`IAudioSessionManager2`. Пользователь сам выбирает нужный процесс.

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
```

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
  "platform": {
    "os": "Windows 11",
    "osVersion": "10.0",
    "arch": "amd64",
    "windows": true,
    "windowsBuild": 22631,
    "deviceLoopback": true,
    "processLoopback": true
  },
  "transcript": {
    "enabled": true,
    "deviceName": "my-pc",
    "serverUrl": "http://localhost:8080",
    "forwardToTranscript": true,
    "microphoneEnabled": false,
    "audioDevice": "loopback:{0.0.0.00000000}.{...}",
    "sentOk": 12,
    "sentFailed": 0
  }
}
```

### `GET /`

Текстовая справка `text/plain; charset=utf-8` с текущими параметрами интеграции
и платформенными возможностями.

---

## Интеграция с проектом 2 (TranscriptServer)

`TranscriptServer` (Server_message.git) принимает `POST /` с URL-encoded телом:

```
[PARTIAL][clientName]text
[RECOGNIZED][clientName]text
```

`VoskApiService` отправляет такие сообщения в трёх случаях.

### Режим 1: пересылка результатов HTTP-запросов (`forwardToTranscript=true`)

1. Клиент шлёт WAV на `POST /v1/tools/asr`.
2. Сервис распознаёт текст через Vosk.
3. Текст возвращается клиенту **и** отправляется в `TranscriptServer` как
   `[RECOGNIZED][<deviceName>]text`.

### Режим 2: одиночный захват микрофона (`microphoneEnabled=true`)

Используется, **только если в `channels` нет enabled-карточек** (и только в
серверном режиме — в GUI этот режим заменён на карточки каналов).

1. Сервис открывает `TargetDataLine` (микрофон на машине сервиса)
   в формате PCM signed 16-bit LE mono `sampleRate`.
2. Звук режется на чанки по 100 мс → `VoskEngine.Stream`.
3. Partial → `[PARTIAL][<deviceName>]text`, финал → `[RECOGNIZED][<deviceName>]text`.
4. Устройство выбирается по `audioDevice` (точное или частичное совпадение
   имени микшера); пусто — устройство по умолчанию.

### Режим 3: многоканальный захват (`channels`)

Основной режим при работе с карточками.

1. `MultiChannelManager.start(channels)` проходит по `enabled: true` карточкам.
2. Для каждой — `ChannelRuntime`:
    - `VoskEngine.createInstance(modelPath, rate)` — своя копия модели;
    - `AudioSources.create(entry, rate, engine, deviceName)` — свой источник
      (`MicrophoneCapture` / `WasapiLoopback` / `WasapiProcessLoopback`);
    - в потоке распознавания — `VoskEngine.Stream` и отправка под своим
      `deviceName`: `tc.sendRecognized(text, cfg.deviceName)`.
3. Все каналы используют **общий** `TranscriptClient` (одна очередь + один
   HTTP-воркер); имя устройства передаётся на уровне сообщения — см.
   `TranscriptClient.sendRecognized(text, deviceName)`.

### Очередь и ретраи

`TranscriptClient` — ограниченная очередь (**1024** сообщения) + поток-демон.
`PARTIAL` вытесняются при переполнении (освобождая место самому старому
`PARTIAL`); `RECOGNIZED` приоритетнее. При сетевой ошибке — 1 ретрай (500 мс).
Статистика `sentOk`/`sentFailed` доступна в `/health`.

---

## Архитектура

```
Main
 ├─ args.length > 0 ?  runServerMode()  :  runGuiMode()
 │
 ├─ SERVER MODE
 │   • Config.load(args)  (config.json + CLI-оверрайды)
 │   • VoskEngine.init(modelPath)                         [для HTTP /v1/tools/asr]
 │   • TranscriptClient.init(...)                         [если forward / channels / mic]
 │   • MultiChannelManager.start(channels)                [если есть enabled-каналы]
 │     └─ для каждого канала:
 │         ChannelRuntime
 │          ├─ VoskEngine.createInstance(modelPath)       ← своя копия модели
 │          └─ AudioSources.create(entry, rate, engine, deviceName)
 │              └─ MicrophoneCapture / WasapiLoopback / WasapiProcessLoopback
 │                  └─ VoskEngine.Stream → TranscriptClient.sendRecognized(text, deviceName)
 │   • ИЛИ MicrophoneCapture(audioDevice)                 [если каналов нет, но mic=true]
 │   • ServerManager.start(port)                          [если serverEnabled]
 │   • shutdown hook: channels.stop + mic.stop + server.stop + client.close + vosk.close
 │
 └─ GUI MODE
     • GuiApp (Swing)
       ├─ карточки каналов (channels): FilterableDeviceComboBox, modelPath, deviceName, enabled
       ├─ глобальные поля: deviceName (для HTTP), transcriptUrl, forwardToTranscript,
       │                   serverEnabled, port, apiKeys, debug
       ├─ 💾 Сохранить → Config.save()
       ├─ ▶ Запустить → VoskEngine.init (+ reload при смене пути)
       │                MultiChannelManager.start(channels)
       │                ServerManager.start(port)
       └─ ■ Остановить → MultiChannelManager.stop / ServerManager.stop
                         (модель Vosk остаётся загруженной)
```

---

## Устранение неполадок

| Симптом | Причина / решение |
|---|---|
| `Vosk model directory does not exist` | Неверный `modelPath`. Проверьте путь в GUI или `--modelPath=...` |
| `Failed to bind port 8087` | Порт занят. Смените в GUI или `--port=...` |
| GUI не открывается (серверный режим) | Переданы аргументы → запущен headless. Уберите аргументы |
| `Nothing to do: serverEnabled=false, microphoneEnabled=false, channels empty` | В серверном режиме нет ни HTTP-сервера, ни каналов, ни одиночного микрофона — включите хотя бы один |
| `microphoneEnabled=true, но TranscriptClient не инициализирован` | Внутренняя ошибка — проверьте `Main` |
| `MicrophoneCapture: device not found ... falling back to default` | Указанного `audioDevice` нет. GUI покажет реальный список по кнопке ↻ |
| `MicrophoneCapture: line not supported for format` | Нет микрофона / ОС не поддерживает `TargetDataLine` |
| `TranscriptClient: queue full, dropping ...` | `TranscriptServer` недоступен, очередь переполнена |
| Русский текст «кракозябрами» | Запускайте с `-Djna.encoding=UTF-8` (Main уже ставит это свойство) |
| `{"text":""}` при непустом аудио | Тишина/шум, неверная модель или частота. Смотрите `DEBUG: Audio RMS` |
| Сообщения в проекте 2 под одним именем | Несколько экземпляров/каналов используют одинаковый `deviceName`. Задайте уникальные |
| GUI: `⚠ Каталог существует, но не похож на модель Vosk` | В каталоге нет `am.conf` / `conf/` / `graph/` — это не модель Vosk |
| GUI: после смены модели и «Запустить» — старая модель | Модель перезагружается автоматически при смене пути (см. лог `model path changed → reloading`) |
| `ChannelRuntime[...]: cannot load Vosk model` | Модель канала не найдена/битая. Проверьте `channels[i].modelPath` |
| `No channels started — see log above` | Все карточки `enabled: false` или ни одна не запустилась. Смотрите лог |
| `process:... requires Application Loopback API` | Нужна Windows 10 2004+ (build 19041+). Проверьте `/health` → `platform.processLoopback` |
| `loopback:... requires WASAPI loopback (Windows)` | `loopback:` доступен только в Windows |
| `WasapiProcessLoopback: activation failed: 0x...` | Процесс недоступен (защищённый/системный) или API не поддерживается |
| `WasapiLoopback: device not found` | Endpoint ID устарел (устройство переназначено). Перечислите источники в GUI (↻) и выберите заново |
| Несколько каналов = высокая память | Каждый канал держит свою копию модели Vosk. Для `vosk-model-ru-0.10` (~1.8 ГБ) две карточки = ~3.6 ГБ |
| Сообщения канала идут под `vosk-api-server-ch1` | В карточке не задано `deviceName`. Пустое значение → `deviceName + "-ch" + (i+1)` |
