package ru.miacomsoft.api.vosk_api.device;

/**
 * Описание аудиоустройства / источника звука для GUI и config.json.
 *
 *   • type=MIC      — устройство записи (микрофон, Stereo Mix, Monitor).
 *                     name = имя микшера; id пустое.
 *   • type=LOOPBACK — устройство воспроизведения, захват всего звука
 *                     с него (наушники/динамики). name = friendly name;
 *                     id = WASAPI endpoint id.
 *   • type=PROCESS  — конкретный процесс (Application Loopback API,
 *                     Windows 10 2004+). name = отображаемое имя
 *                     (например "chrome.exe (PID 12345)"); id = PID.
 *
 * Сериализация в config.json (поле "audioDevice"):
 *   ""                      → default MIC
 *   "mic:<name>"            → MIC по имени микшера
 *   "loopback:<endpointId>" → LOOPBACK по endpoint id
 *   "process:<pid>"         → PROCESS по PID
 */
public final class AudioDeviceEntry {

    public enum Type { MIC, LOOPBACK, PROCESS }

    public final String name;
    public final String id;
    public final Type type;

    public AudioDeviceEntry(String name, String id, Type type) {
        this.name = name == null ? "" : name;
        this.id = id == null ? "" : id;
        this.type = type == null ? Type.MIC : type;
    }

    public boolean isLoopback() { return type == Type.LOOPBACK; }
    public boolean isProcess()  { return type == Type.PROCESS; }

    /** Сериализация в config.json. */
    public String toConfigString() {
        if (type == Type.LOOPBACK) return "loopback:" + id;
        if (type == Type.PROCESS)  return "process:" + id;
        if (name.isEmpty()) return "";
        return "mic:" + name;
    }

    /**
     * Разбор строки из config.json.
     * displayNameHint — что показать в GUI, если name неизвестен
     * (например, устройство/процесс отключили). Обычно — сам id.
     */
    public static AudioDeviceEntry fromConfigString(String s, String displayNameHint) {
        if (s == null || s.isBlank()) {
            return new AudioDeviceEntry("", "", Type.MIC);
        }
        String v = s.trim();

        if (v.startsWith("loopback:")) {
            String id = v.substring("loopback:".length()).trim();
            String display = (displayNameHint == null || displayNameHint.isBlank())
                    ? id : displayNameHint;
            return new AudioDeviceEntry(display, id, Type.LOOPBACK);
        }

        if (v.startsWith("process:")) {
            String id = v.substring("process:".length()).trim();
            String display = (displayNameHint == null || displayNameHint.isBlank())
                    ? ("PID " + id) : displayNameHint;
            return new AudioDeviceEntry(display, id, Type.PROCESS);
        }

        if (v.startsWith("mic:")) {
            String n = v.substring("mic:".length());
            return new AudioDeviceEntry(n, "", Type.MIC);
        }

        // backward compat: голое имя микрофона
        return new AudioDeviceEntry(v, "", Type.MIC);
    }

    /** Человекочитаемая метка для JComboBox. */
    public String displayLabel() {
        if (type == Type.LOOPBACK) return "[LOOPBACK] " + name;
        if (type == Type.PROCESS)  return "[PROCESS] " + name;
        if (name.isEmpty()) return "(по умолчанию — микрофон)";
        return "[MIC] " + name;
    }

    @Override
    public String toString() { return displayLabel(); }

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