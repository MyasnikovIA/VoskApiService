package ru.miacomsoft.api.vosk_api;

/**
 * Конфигурация одного «канала» многоканального захвата звука.
 *
 * Канал = карточка в GUI:
 *   • modelPath    — путь к модели Vosk (может совпадать с другим каналом;
 *                    модель всё равно грузится отдельно для каждого канала)
 *   • audioDevice  — строка источника звука в формате config.json:
 *                    "" | "mic:<name>" | "loopback:<id>" | "process:<pid>"
 *   • deviceName   — имя, под которым распознанный текст уходит на
 *                    TranscriptServer: [RECOGNIZED][<deviceName>]text
 *   • enabled      — включён ли канал (галочка в GUI / server-режиме)
 *
 * Мутабельный POJO — редактируется из GUI, сериализуется в config.json.
 */
public final class ChannelConfig {

    public String  modelPath;
    public String  audioDevice;
    public String  deviceName;
    public boolean enabled;

    public ChannelConfig() {
        this.modelPath   = "";
        this.audioDevice = "";
        this.deviceName  = "";
        this.enabled     = true;
    }

    public ChannelConfig(String modelPath, String audioDevice,
                         String deviceName, boolean enabled) {
        this.modelPath   = modelPath   == null ? "" : modelPath;
        this.audioDevice = audioDevice == null ? "" : audioDevice;
        this.deviceName  = deviceName  == null ? "" : deviceName;
        this.enabled     = enabled;
    }

    /** Глубокая копия (для GUI — редактировать без изменения «старого»). */
    public ChannelConfig copy() {
        return new ChannelConfig(modelPath, audioDevice, deviceName, enabled);
    }

    @Override
    public String toString() {
        return "ChannelConfig{" +
                "modelPath='" + modelPath + '\'' +
                ", audioDevice='" + audioDevice + '\'' +
                ", deviceName='" + deviceName + '\'' +
                ", enabled=" + enabled +
                '}';
    }
}