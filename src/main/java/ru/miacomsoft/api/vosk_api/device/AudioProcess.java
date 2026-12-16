package ru.miacomsoft.api.vosk_api.device;

/**
 * Описание процесса для выбора в GUI и сериализации в config.json.
 *
 * Используется в режиме Application Loopback:
 *   "audioDevice": "process:<pid>"
 * где <pid> — ID процесса, звук которого нужно захватывать.
 *
 * Сериализация: toConfigString() → "process:<pid>"
 */
public final class AudioProcess {

    public final long   pid;
    public final String name;
    public final String fullPath; // может быть пустым, если нет прав

    public AudioProcess(long pid, String name, String fullPath) {
        this.pid = pid;
        this.name = name == null ? "" : name;
        this.fullPath = fullPath == null ? "" : fullPath;
    }

    public String toConfigString() {
        return "process:" + pid;
    }

    public String displayLabel() {
        return name + " (PID " + pid + ")";
    }

    @Override
    public String toString() {
        return displayLabel();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof AudioProcess)) return false;
        return pid == ((AudioProcess) o).pid;
    }

    @Override
    public int hashCode() {
        return Long.hashCode(pid);
    }
}