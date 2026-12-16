package ru.miacomsoft.api.vosk_api;

import ru.miacomsoft.api.vosk_api.device.AudioDeviceEntry;
import ru.miacomsoft.api.vosk_api.device.AudioSource;
import ru.miacomsoft.api.vosk_api.device.AudioSources;
import ru.miacomsoft.api.vosk_api.vosk.VoskEngine;

/**
 * Рантайм одного канала многоканального захвата.
 *
 * Канал = карточка в GUI. Держит:
 *   • ChannelConfig   — исходные настройки (modelPath, audioDevice, deviceName, enabled);
 *   • VoskEngine      — СВОЙ экземпляр (своя копия модели Vosk!), загружается
 *                       при старте канала. Если два канала указывают один и тот
 *                       же modelPath — модель всё равно грузится ДВАЖДЫ
 *                       (требование многоканальности);
 *   • AudioSource     — захват звука с выбранного источника (MIC / LOOPBACK / PROCESS);
 *
 * Каждый AudioSource, созданный с этим engine и этим deviceName, шлёт
 * сообщения через ОБЩИЙ TranscriptClient под СВОИМ именем:
 *     [RECOGNIZED][<channel.deviceName>]text
 *     [PARTIAL][<channel.deviceName>]text
 *
 * Жизненный цикл:
 *     ChannelRuntime rt = new ChannelRuntime(cfg, sampleRate);
 *     rt.start();     // грузит модель + поднимает источник звука
 *     ...
 *     rt.stop();      // останавливает источник + освобождает модель
 */
public final class ChannelRuntime {

    private final ChannelConfig config;
    private final int sampleRate;

    private VoskEngine engine;
    private AudioSource source;

    private volatile boolean running = false;
    private volatile String lastError = null;

    public ChannelRuntime(ChannelConfig config, int sampleRate) {
        if (config == null) throw new IllegalArgumentException("config is null");
        this.config = config.copy();
        this.sampleRate = sampleRate;
    }

    public ChannelConfig getConfig()  { return config; }
    public String  getModelPath()     { return config.modelPath; }
    public String  getAudioDevice()   { return config.audioDevice; }
    public String  getDeviceName()    { return config.deviceName; }
    public boolean isRunning()        { return running; }
    public String  getLastError()     { return lastError; }

    // ============================================================
    //  start
    // ============================================================

    public synchronized void start() {
        if (running) return;
        lastError = null;

        if (!config.enabled) {
            Log.info("ChannelRuntime[" + label() + "]: disabled — skip");
            return;
        }

        // ---- 1. Модель: СВОЙ экземпляр VoskEngine (своя копия модели) ----
        String modelPath = config.modelPath;
        if (modelPath == null || modelPath.isBlank()) {
            fail("modelPath is empty");
            return;
        }
        try {
            Log.info("ChannelRuntime[" + label() + "]: loading model → " + modelPath);
            engine = VoskEngine.createInstance(modelPath, sampleRate);
            Log.info("ChannelRuntime[" + label() + "]: model loaded (instance)");
        } catch (Throwable t) {
            engine = null;
            fail("cannot load Vosk model: " + t.getMessage());
            Log.error("ChannelRuntime[" + label() + "]: model load failed", t);
            return;
        }

        // ---- 2. Источник звука: с этим engine и этим deviceName ----
        try {
            AudioDeviceEntry entry = AudioDeviceEntry.fromConfigString(
                    config.audioDevice, config.audioDevice);

            source = AudioSources.create(entry, sampleRate, engine, config.deviceName);
            source.start();

            running = true;
            Log.info("ChannelRuntime[" + label() + "]: started"
                    + " (audioDevice='" + describeDevice(config.audioDevice) + "'"
                    + ", deviceName='" + config.deviceName + "'"
                    + ", engine=instance)");
        } catch (Throwable t) {
            fail("cannot start audio source: " + t.getMessage());
            Log.error("ChannelRuntime[" + label() + "]: source start failed", t);
            // Освободить уже загруженную модель
            try { source.stop(); } catch (Exception ignored) {}
            source = null;
            try { engine.closeInstance(); } catch (Exception ignored) {}
            engine = null;
        }
    }

    // ============================================================
    //  stop
    // ============================================================

    public synchronized void stop() {
        if (!running && source == null && engine == null) return;

        if (source != null) {
            try { source.stop(); } catch (Exception e) {
                Log.warn("ChannelRuntime[" + label() + "]: source.stop: " + e.getMessage());
            }
            source = null;
        }
        if (engine != null) {
            try { engine.closeInstance(); } catch (Exception e) {
                Log.warn("ChannelRuntime[" + label() + "]: engine.close: " + e.getMessage());
            }
            engine = null;
        }
        running = false;
        Log.info("ChannelRuntime[" + label() + "]: stopped");
    }

    // ============================================================
    //  helpers
    // ============================================================

    private void fail(String message) {
        lastError = message;
        running = false;
    }

    private String label() {
        String name = config.deviceName;
        if (name == null || name.isBlank()) {
            name = config.audioDevice == null || config.audioDevice.isBlank()
                    ? "<default>"
                    : config.audioDevice;
        }
        return name;
    }

    private static String describeDevice(String audioDevice) {
        if (audioDevice == null || audioDevice.isBlank()) return "<default MIC>";
        if (audioDevice.startsWith("process:"))  return "PROCESS(" + audioDevice.substring(8) + ")";
        if (audioDevice.startsWith("loopback:")) return "LOOPBACK";
        if (audioDevice.startsWith("mic:"))      return "MIC";
        return audioDevice;
    }

    @Override
    public String toString() {
        return "ChannelRuntime{" +
                "label='" + label() + '\'' +
                ", modelPath='" + config.modelPath + '\'' +
                ", audioDevice='" + config.audioDevice + '\'' +
                ", running=" + running +
                (lastError != null ? ", lastError='" + lastError + '\'' : "") +
                '}';
    }
}