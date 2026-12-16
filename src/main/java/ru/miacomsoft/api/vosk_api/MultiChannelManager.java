package ru.miacomsoft.api.vosk_api;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Менеджер многоканального захвата звука.
 *
 * Держит список ChannelRuntime (по одному на каждую включённую карточку GUI).
 * При start():
 *   • проходит по всем каналам, у которых enabled == true;
 *   • для каждого создаёт ChannelRuntime и вызывает start() —
 *     каждый канал грузит СВОЮ копию модели Vosk и поднимает свой AudioSource;
 *   • все каналы шлют сообщения через ОБЩИЙ TranscriptClient, но под
 *     СВОИМИ deviceName (передаётся на уровне сообщения).
 *
 * При stop():
 *   • останавливает все каналы и освобождает их нативные модели.
 */
public final class MultiChannelManager {

    private final List<ChannelRuntime> runtimes = new ArrayList<>();
    private final int sampleRate;
    private volatile boolean running = false;

    public MultiChannelManager(int sampleRate) {
        this.sampleRate = sampleRate;
    }

    /**
     * Запустить все включённые каналы.
     * Возвращает количество успешно запущенных каналов.
     */
    public synchronized int start(List<ChannelConfig> channels) {
        stopAllInternal();

        if (channels == null || channels.isEmpty()) {
            Log.warn("MultiChannelManager: no channels configured");
            running = false;
            return 0;
        }

        int started = 0;
        int index = 0;
        for (ChannelConfig cfg : channels) {
            index++;
            if (cfg == null || !cfg.enabled) {
                Log.info("MultiChannelManager: channel #" + index + " disabled — skip");
                continue;
            }

            ChannelRuntime rt = new ChannelRuntime(cfg, sampleRate);
            try {
                rt.start();
                if (rt.isRunning()) {
                    runtimes.add(rt);
                    started++;
                    Log.info("MultiChannelManager: channel #" + index
                            + " [" + cfg.deviceName + "] started");
                } else {
                    Log.warn("MultiChannelManager: channel #" + index
                            + " [" + cfg.deviceName + "] failed to start: "
                            + rt.getLastError());
                }
            } catch (Throwable t) {
                Log.error("MultiChannelManager: channel #" + index
                        + " [" + cfg.deviceName + "] crash: " + t.getMessage(), t);
                try { rt.stop(); } catch (Exception ignored) {}
            }
        }

        running = started > 0;
        Log.info("MultiChannelManager: started " + started + " channel(s)");
        return started;
    }

    /** Остановить все каналы. */
    public synchronized void stop() {
        stopAllInternal();
        running = false;
    }

    private void stopAllInternal() {
        if (runtimes.isEmpty()) return;
        Log.info("MultiChannelManager: stopping " + runtimes.size() + " channel(s)...");
        for (ChannelRuntime rt : runtimes) {
            try {
                rt.stop();
            } catch (Throwable t) {
                Log.warn("MultiChannelManager: stop error: " + t.getMessage());
            }
        }
        runtimes.clear();
    }

    public synchronized boolean isRunning() {
        return running && !runtimes.isEmpty();
    }

    public synchronized int getRunningCount() {
        return runtimes.size();
    }

    public synchronized List<ChannelRuntime> getRuntimes() {
        return Collections.unmodifiableList(new ArrayList<>(runtimes));
    }
}