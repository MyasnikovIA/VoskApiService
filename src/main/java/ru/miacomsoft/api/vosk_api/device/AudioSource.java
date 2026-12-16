package ru.miacomsoft.api.vosk_api.device;

/**
 * Общий интерфейс источника звука: микрофон или WASAPI loopback.
 * Используется в Main / GuiApp, чтобы не различать конкретный тип.
 */
public interface AudioSource {
    void start();
    void stop();
    boolean isRunning();
}