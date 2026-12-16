package ru.miacomsoft.api.vosk_api.device;

/**
 * Описание аудиоустройства для GUI и для сериализации в config.json.
 *
 *   • type=MIC      — обычное устройство записи (микрофон, Stereo Mix, Monitor).
 *                     name = имя микшера; id пустое.
 *   • type=LOOPBACK — устройство воспроизведения, захватываемое через WASAPI
 *                     loopback (наушники, динамики). name = friendly name;
 *                     id = WASAPI endpoint id.
 *
 * Сериализация в config.json (поле "audioDevice"):
 *   ""                     → default (первое MIC-устройство / микрофон по умолчанию)
 *   "mic:<name>"           → конкретный MIC по имени микшера
 *   "loopback:<endpointId>" → конкретный LOOPBACK по endpoint id
 *
 * Обратная совместимость: строка без префикса трактуется как "mic:<name>"
 * (как было раньше, когда в config.json писалось просто имя микрофона).
 */
public final class AudioDeviceEntry {

    public enum Type { MIC, LOOPBACK }

    public final String name;
    public final String id;
    public final Type type;

    public AudioDeviceEntry(String name, String id, Type type) {
        this.name = name == null ? "" : name;
        this.id = id == null ? "" : id;
        this.type = type == null ? Type.MIC : type;
    }

    public boolean isLoopback() {
        return type == Type.LOOPBACK;
    }

    /** Сериализация в config.json. */
    public String toConfigString() {
        if (type == Type.LOOPBACK) {
            return "loopback:" + id;
        }
        if (name.isEmpty()) return "";
        return "mic:" + name;
    }

    /**
     * Разбор строки из config.json.
     * displayNameForLoopback — что показать в GUI, если id есть, а name
     * неизвестен (например, устройство отключили). Обычно — сам id.
     */
    public static AudioDeviceEntry fromConfigString(String s,
                                                    String displayNameForLoopback) {
        if (s == null || s.isBlank()) {
            // «по умолчанию»: пустое имя, тип MIC
            return new AudioDeviceEntry("", "", Type.MIC);
        }
        String v = s.trim();
        if (v.startsWith("loopback:")) {
            String id = v.substring("loopback:".length()).trim();
            String display = (displayNameForLoopback == null || displayNameForLoopback.isBlank())
                    ? id
                    : displayNameForLoopback;
            return new AudioDeviceEntry(display, id, Type.LOOPBACK);
        }
        if (v.startsWith("mic:")) {
            String n = v.substring("mic:".length());
            return new AudioDeviceEntry(n, "", Type.MIC);
        }
        // backward compat: старое имя микрофона без префикса
        return new AudioDeviceEntry(v, "", Type.MIC);
    }

    /** Человекочитаемая метка для JComboBox. */
    public String displayLabel() {
        if (type == Type.LOOPBACK) {
            return "[LOOPBACK] " + name;
        }
        if (name.isEmpty()) {
            return "(по умолчанию — микрофон)";
        }
        return "[MIC] " + name;
    }

    @Override
    public String toString() {
        return displayLabel();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof AudioDeviceEntry)) return false;
        AudioDeviceEntry that = (AudioDeviceEntry) o;
        return type == that.type
                && name.equals(that.name)
                && id.equals(that.id);
    }

    @Override
    public int hashCode() {
        return (name.hashCode() * 31 + id.hashCode()) * 31 + type.hashCode();
    }
}