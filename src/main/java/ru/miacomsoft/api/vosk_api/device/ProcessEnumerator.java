package ru.miacomsoft.api.vosk_api.device;

import ru.miacomsoft.api.vosk_api.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * Перечисление процессов-кандидатов для Application Loopback.
 *
 * Показывает user-приложения Windows (не системные). Фильтр:
 *   • исключаем собственный процесс;
 *   • исключаем процессы из C:\Windows\System32, SysWOW64, WinSxS, SystemApps;
 *   • оставляем только процессы с доступным command path (обычно .exe).
 *
 * Список сортируется по имени (case-insensitive), потом по PID.
 *
 * Внимание: это не «только процессы, которые сейчас выводят звук» —
 * для этого нужен IAudioSessionManager2. Здесь перечисляются все
 * user-процессы, чтобы не требовать лишнего COM-кода. Пользователь
 * выбирает тот, что играет.
 */
public final class ProcessEnumerator {

    private ProcessEnumerator() {}

    /**
     * Вернуть список процессов, доступных для process-loopback.
     * Пустой список на не-Windows или на Windows < 2004.
     */
    public static List<AudioProcess> listProcesses() {
        if (!WindowsVersion.supportsProcessLoopback()) {
            return Collections.emptyList();
        }

        List<AudioProcess> result = new ArrayList<>();
        long ownPid = ProcessHandle.current().pid();

        ProcessHandle.allProcesses().forEach(ph -> {
            try {
                long pid = ph.pid();
                if (pid == ownPid) return;

                Optional<String> cmd = ph.info().command();
                if (cmd.isEmpty()) return;

                String path = cmd.get();
                if (path.isBlank()) return;

                String lower = path.toLowerCase();

                // Отфильтровать системные процессы
                if (lower.contains("\\windows\\system32\\")
                        || lower.contains("\\windows\\syswow64\\")
                        || lower.contains("\\windows\\winsxs\\")
                        || lower.contains("\\windows\\systemapps\\")
                        || lower.contains("\\windows\\servicing\\")) {
                    return;
                }

                // Имя файла из полного пути
                String name = path;
                int sep = Math.max(path.lastIndexOf('\\'), path.lastIndexOf('/'));
                if (sep >= 0 && sep + 1 < path.length()) {
                    name = path.substring(sep + 1);
                }

                if (name.isBlank()) return;

                result.add(new AudioProcess(pid, name, path));
            } catch (Throwable ignored) {
                // нет прав на процесс — пропускаем
            }
        });

        result.sort((a, b) -> {
            int c = a.name.compareToIgnoreCase(b.name);
            if (c != 0) return c;
            return Long.compare(a.pid, b.pid);
        });

        Log.debug("ProcessEnumerator: found " + result.size() + " candidate process(es)");
        return result;
    }
}