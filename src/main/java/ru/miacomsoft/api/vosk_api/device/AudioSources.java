package ru.miacomsoft.api.vosk_api.device;

import ru.miacomsoft.api.vosk_api.Log;

import java.util.ArrayList;
import java.util.List;

/**
 * Фабрика источников звука: объединяет микрофоны (javax.sound.sampled)
 * и WASAPI loopback-устройства (Windows) в один список.
 *
 * Используется GuiApp (выбор в JComboBox) и Main (создание источника
 * по строке из config.json).
 */
public final class AudioSources {

    private AudioSources() {}

    /**
     * Список всех источников:
     *   • первый элемент — «по умолчанию — микрофон» (пустое имя);
     *   • далее MIC-устройства из AudioSystem.getMixerInfo();
     *   • затем LOOPBACK-устройства из WASAPI (только Windows).
     */
    public static List<AudioDeviceEntry> listAll() {
        List<AudioDeviceEntry> out = new ArrayList<>();

        // 0. «по умолчанию — микрофон»
        out.add(new AudioDeviceEntry("", "", AudioDeviceEntry.Type.MIC));

        // 1. MIC из javax.sound.sampled
        for (String name : MicrophoneCapture.listInputDevices()) {
            if (name == null || name.isEmpty()) continue; // skip default marker
            out.add(new AudioDeviceEntry(name, "", AudioDeviceEntry.Type.MIC));
        }

        // 2. LOOPBACK из WASAPI (только Windows)
        if (WasapiLoopback.isSupported()) {
            try {
                List<AudioDeviceEntry> loops = WasapiLoopback.listOutputDevices();
                out.addAll(loops);
            } catch (Throwable t) {
                Log.warn("AudioSources: WasapiLoopback.listOutputDevices failed: "
                        + t.getMessage());
            }
        }

        return out;
    }

    /**
     * Создать источник звука по AudioDeviceEntry.
     *   • MIC (в т.ч. default) → MicrophoneCapture
     *   • LOOPBACK             → WasapiLoopback
     */
    public static AudioSource create(AudioDeviceEntry entry, int sampleRate) {
        if (entry == null || entry.type == AudioDeviceEntry.Type.MIC) {
            String name = entry == null ? "" : entry.name;
            return new MicrophoneCapture(sampleRate, name);
        }
        return new WasapiLoopback(entry, sampleRate);
    }

    /**
     * Создать источник по строке из config.json ("audioDevice").
     * Пустая строка → default MIC.
     */
    public static AudioSource createFromConfigString(String configValue, int sampleRate) {
        AudioDeviceEntry entry = AudioDeviceEntry.fromConfigString(
                configValue, configValue);
        return create(entry, sampleRate);
    }

    /**
     * Найти entry в списке по строке из config.json.
     * Нужен GUI, чтобы выбрать правильный элемент в JComboBox.
     * Если не найден — возвращает default MIC (первый элемент).
     */
    public static AudioDeviceEntry resolve(List<AudioDeviceEntry> all, String configValue) {
        if (all == null || all.isEmpty()) return null;
        String v = configValue == null ? "" : configValue.trim();
        if (v.isEmpty()) return all.get(0);

        for (AudioDeviceEntry e : all) {
            if (e.toConfigString().equals(v)) return e;
        }
        // если не нашли точно — пробуем по имени
        for (AudioDeviceEntry e : all) {
            if (e.name.equals(v)) return e;
        }
        return all.get(0);
    }
}