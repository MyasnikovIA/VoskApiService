package ru.miacomsoft.api.vosk_api.device;

import ru.miacomsoft.api.vosk_api.Log;

import java.util.ArrayList;
import java.util.List;

/**
 * Фабрика источников звука.
 *
 * listAll() собирает:
 *   • default MIC;
 *   • MIC-устройства из javax.sound.sampled;
 *   • LOOPBACK-устройства из WASAPI (только Windows);
 *   • PROCESS-процессы (только Windows 10 2004+ / build 19041+).
 *
 * На Linux / macOS / Windows < 2004 PROCESS-записи не добавляются —
 * пользователь в GUI увидит только MIC и (на Windows) LOOPBACK.
 */
public final class AudioSources {

    private AudioSources() {}

    /** Все доступные источники (зависит от ОС). */
    public static List<AudioDeviceEntry> listAll() {
        List<AudioDeviceEntry> out = new ArrayList<>();

        // 0. «по умолчанию — микрофон»
        out.add(new AudioDeviceEntry("", "", AudioDeviceEntry.Type.MIC));

        // 1. MIC из javax.sound.sampled
        for (String name : MicrophoneCapture.listInputDevices()) {
            if (name == null || name.isEmpty()) continue;
            out.add(new AudioDeviceEntry(name, "", AudioDeviceEntry.Type.MIC));
        }

        // 2. LOOPBACK (Windows — любая версия, где есть WASAPI)
        if (WasapiLoopback.isSupported()) {
            try {
                List<AudioDeviceEntry> loops = WasapiLoopback.listOutputDevices();
                out.addAll(loops);
            } catch (Throwable t) {
                Log.warn("AudioSources: WasapiLoopback.listOutputDevices failed: "
                        + t.getMessage());
            }
        }

        // 3. PROCESS loopback (Windows 10 2004+)
        if (WindowsVersion.supportsProcessLoopback()) {
            try {
                List<AudioProcess> processes = ProcessEnumerator.listProcesses();
                for (AudioProcess p : processes) {
                    out.add(new AudioDeviceEntry(
                            p.name + " (PID " + p.pid + ")",
                            String.valueOf(p.pid),
                            AudioDeviceEntry.Type.PROCESS));
                }
            } catch (Throwable t) {
                Log.warn("AudioSources: ProcessEnumerator.listProcesses failed: "
                        + t.getMessage());
            }
        }

        return out;
    }

    /** Создать источник по AudioDeviceEntry. */
    public static AudioSource create(AudioDeviceEntry entry, int sampleRate) {
        if (entry == null || entry.type == AudioDeviceEntry.Type.MIC) {
            String name = entry == null ? "" : entry.name;
            return new MicrophoneCapture(sampleRate, name);
        }

        if (entry.type == AudioDeviceEntry.Type.PROCESS) {
            if (!WindowsVersion.supportsProcessLoopback()) {
                Log.warn("AudioSources: process loopback not supported on this OS "
                        + "— falling back to default MIC");
                return new MicrophoneCapture(sampleRate, "");
            }
            return new WasapiProcessLoopback(entry, sampleRate);
        }

        // LOOPBACK (device)
        if (!WasapiLoopback.isSupported()) {
            Log.warn("AudioSources: device loopback not supported on this OS "
                    + "— falling back to default MIC");
            return new MicrophoneCapture(sampleRate, "");
        }
        return new WasapiLoopback(entry, sampleRate);
    }

    /** Создать источник по строке из config.json ("audioDevice"). */
    public static AudioSource createFromConfigString(String configValue, int sampleRate) {
        AudioDeviceEntry entry = AudioDeviceEntry.fromConfigString(
                configValue, configValue);
        return create(entry, sampleRate);
    }

    /**
     * Найти entry в списке по строке из config.json.
     * Используется GUI, чтобы выбрать правильный элемент в JComboBox.
     * Если не найден — возвращает default MIC (первый элемент).
     */
    public static AudioDeviceEntry resolve(List<AudioDeviceEntry> all, String configValue) {
        if (all == null || all.isEmpty()) return null;
        String v = configValue == null ? "" : configValue.trim();
        if (v.isEmpty()) return all.get(0);

        for (AudioDeviceEntry e : all) {
            if (e.toConfigString().equals(v)) return e;
        }
        // fallback: совпадение по имени
        for (AudioDeviceEntry e : all) {
            if (e.name.equals(v)) return e;
        }
        return all.get(0);
    }
}