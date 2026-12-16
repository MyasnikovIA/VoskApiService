package ru.miacomsoft.api.vosk_api.gui;

import ru.miacomsoft.api.vosk_api.*;
import ru.miacomsoft.api.vosk_api.client.TranscriptClient;
import ru.miacomsoft.api.vosk_api.device.AudioDeviceEntry;
import ru.miacomsoft.api.vosk_api.device.AudioSources;
import ru.miacomsoft.api.vosk_api.device.WasapiLoopback;
import ru.miacomsoft.api.vosk_api.device.WindowsVersion;
import ru.miacomsoft.api.vosk_api.server.ServerManager;
import ru.miacomsoft.api.vosk_api.vosk.VoskEngine;

import javax.swing.*;
import javax.swing.border.TitledBorder;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * GUI-режим (запускается без аргументов).
 *
 * В окне — секция «Каналы распознавания (источники звука)» с карточками.
 * Каждая карточка = свой VoskEngine-инстанс (своя копия модели),
 * свой источник звука (MIC / LOOPBACK / PROCESS) и своё deviceName.
 */
public final class GuiApp extends JFrame {

    // ---- Каналы ----
    private JPanel cardsContainer;
    private JLabel emptyChannelsLabel;
    private final List<ChannelCardPanel> cards = new ArrayList<>();
    private List<AudioDeviceEntry> allDevices = new ArrayList<>();
    private JButton addChannelButton;

    // ---- Глобальные поля ----
    private JTextField deviceNameField;
    private JTextField transcriptUrlField;
    private JCheckBox forwardToTranscriptCheck;
    private JCheckBox serverEnabledCheck;
    private JSpinner portSpinner;
    private JTextField apiKeysField;
    private JCheckBox debugCheck;

    // ---- Кнопки ----
    private JButton saveButton;
    private JButton startButton;
    private JButton stopButton;

    // ---- Статус ----
    private JLabel statusLabel;
    private JLabel serverInfoLabel;

    // ---- Runtime ----
    private MultiChannelManager multiManager;
    private ServerManager serverManager;
    private volatile boolean running = false;
    private volatile boolean starting = false;

    public GuiApp() {
        initUI();
        refreshAllDevices();
        loadConfigToForm();

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                stopServiceQuietly();
                try {
                    Config cfg = saveFormToConfig();
                    cfg.save();
                } catch (Exception ignored) {}
                try { VoskEngine.close(); } catch (Exception ignored) {}
                TranscriptClient.close();
                dispose();
                System.exit(0);
            }
        });
    }

    // ============================================================
    //  UI
    // ============================================================

    private void initUI() {
        setTitle("VoskApiService — панель управления");
        setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        setSize(960, 780);
        setLocationRelativeTo(null);
        setLayout(new BorderLayout(10, 10));

        JPanel form = new JPanel();
        form.setLayout(new BoxLayout(form, BoxLayout.Y_AXIS));
        form.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        form.add(buildChannelsPanel());
        form.add(Box.createVerticalStrut(8));
        form.add(buildTranscriptPanel());
        form.add(Box.createVerticalStrut(8));
        form.add(buildServerPanel());
        form.add(Box.createVerticalStrut(8));
        form.add(buildAdvancedPanel());

        JScrollPane scroll = new JScrollPane(form);
        scroll.setBorder(null);
        add(scroll, BorderLayout.CENTER);

        add(buildButtonsPanel(), BorderLayout.SOUTH);
    }

    private JPanel buildChannelsPanel() {
        JPanel p = new JPanel(new BorderLayout(5, 5));
        p.setBorder(new TitledBorder("Каналы распознавания (источники звука)"));

        JPanel header = new JPanel(new BorderLayout(5, 5));
        JLabel hint = new JLabel(
                "<html>Каждая карточка — отдельный поток: <b>своя модель Vosk</b> "
                        + "(грузится отдельно, даже если путь совпадает), "
                        + "свой источник звука и своё имя для TranscriptServer.</html>");
        hint.setFont(hint.getFont().deriveFont(Font.PLAIN, 11f));
        hint.setForeground(Color.GRAY);

        addChannelButton = new JButton("+ Добавить канал");
        addChannelButton.addActionListener(e -> {
            String model = cards.isEmpty()
                    ? Config.DEFAULT_MODEL_PATH
                    : cards.get(cards.size() - 1).toConfig().modelPath;
            ChannelConfig def = new ChannelConfig(
                    model,
                    "",
                    "channel-" + (cards.size() + 1),
                    true);
            addChannelCard(def);
        });

        header.add(hint, BorderLayout.CENTER);
        header.add(addChannelButton, BorderLayout.EAST);

        cardsContainer = new JPanel();
        cardsContainer.setLayout(new BoxLayout(cardsContainer, BoxLayout.Y_AXIS));

        emptyChannelsLabel = new JLabel(
                "  Каналов нет. Нажмите «+ Добавить канал», чтобы добавить источник звука.");
        emptyChannelsLabel.setForeground(Color.GRAY);
        emptyChannelsLabel.setBorder(BorderFactory.createEmptyBorder(8, 4, 8, 4));

        JPanel holder = new JPanel();
        holder.setLayout(new BoxLayout(holder, BoxLayout.Y_AXIS));
        holder.add(cardsContainer);
        holder.add(emptyChannelsLabel);

        p.add(header, BorderLayout.NORTH);
        p.add(holder, BorderLayout.CENTER);
        return p;
    }

    private JPanel buildTranscriptPanel() {
        JPanel p = new JPanel(new GridBagLayout());
        p.setBorder(new TitledBorder("Стенограф (Server_message)"));
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(3, 3, 3, 3);
        c.anchor = GridBagConstraints.WEST;

        c.gridx = 0; c.gridy = 0;
        p.add(new JLabel("Имя устройства (для HTTP-пересылки):"), c);

        c.gridx = 1; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        deviceNameField = new JTextField(20);
        deviceNameField.setToolTipText(
                "Используется для forwardToTranscript (POST /v1/tools/asr). "
                        + "У каждого канала своё имя в карточке.");
        p.add(deviceNameField, c);

        c.gridx = 0; c.gridy = 1;
        p.add(new JLabel("Адрес сервера:"), c);

        c.gridx = 1; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        transcriptUrlField = new JTextField("http://localhost:8080");
        p.add(transcriptUrlField, c);

        c.gridx = 0; c.gridy = 2; c.gridwidth = 2; c.fill = GridBagConstraints.HORIZONTAL;
        forwardToTranscriptCheck = new JCheckBox(
                "Пересылать результат POST /v1/tools/asr в стенограф");
        p.add(forwardToTranscriptCheck, c);

        return p;
    }

    private JPanel buildServerPanel() {
        JPanel p = new JPanel(new GridBagLayout());
        p.setBorder(new TitledBorder("HTTP-сервер"));
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(3, 3, 3, 3);
        c.anchor = GridBagConstraints.WEST;

        c.gridx = 0; c.gridy = 0; c.gridwidth = 2; c.fill = GridBagConstraints.HORIZONTAL;
        serverEnabledCheck = new JCheckBox("Включить HTTP-сервер /v1/tools/asr");
        p.add(serverEnabledCheck, c);

        c.gridx = 0; c.gridy = 1; c.gridwidth = 1; c.fill = GridBagConstraints.NONE;
        p.add(new JLabel("Порт:"), c);

        c.gridx = 1; c.weightx = 0;
        portSpinner = new JSpinner(new SpinnerNumberModel(8087, 1, 65535, 1));
        p.add(portSpinner, c);

        c.gridx = 0; c.gridy = 2; c.weightx = 0;
        p.add(new JLabel("API-ключи:"), c);

        c.gridx = 1; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        apiKeysField = new JTextField();
        apiKeysField.setToolTipText("Через запятую. Пусто — любой непустой ключ.");
        p.add(apiKeysField, c);

        return p;
    }

    private JPanel buildAdvancedPanel() {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 3));
        p.setBorder(new TitledBorder("Дополнительно"));
        debugCheck = new JCheckBox("DEBUG-логи");
        p.add(debugCheck);
        return p;
    }

    private JPanel buildButtonsPanel() {
        JPanel p = new JPanel(new BorderLayout(5, 5));
        p.setBorder(BorderFactory.createEmptyBorder(5, 10, 10, 10));

        statusLabel = new JLabel("● Готово к запуску");
        statusLabel.setFont(statusLabel.getFont().deriveFont(Font.BOLD));
        statusLabel.setForeground(new Color(60, 60, 60));

        serverInfoLabel = new JLabel(" ");
        serverInfoLabel.setFont(serverInfoLabel.getFont().deriveFont(Font.PLAIN, 11f));
        serverInfoLabel.setForeground(Color.GRAY);

        JPanel left = new JPanel();
        left.setLayout(new BoxLayout(left, BoxLayout.Y_AXIS));
        left.add(statusLabel);
        left.add(serverInfoLabel);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 5, 0));

        saveButton = new JButton("💾 Сохранить");
        saveButton.addActionListener(e -> saveFormToConfig());
        right.add(saveButton);

        startButton = new JButton("▶ Запустить");
        startButton.setBackground(new Color(46, 125, 50));
        startButton.setForeground(Color.WHITE);
        startButton.addActionListener(e -> startService());
        right.add(startButton);

        stopButton = new JButton("■ Остановить");
        stopButton.setBackground(new Color(197, 32, 32));
        stopButton.setForeground(Color.WHITE);
        stopButton.setEnabled(false);
        stopButton.addActionListener(e -> stopService());
        right.add(stopButton);

        p.add(left, BorderLayout.WEST);
        p.add(right, BorderLayout.EAST);
        return p;
    }

    // ============================================================
    //  Карточки каналов
    // ============================================================

    private void addChannelCard(ChannelConfig cfg) {
        final ChannelCardPanel card = new ChannelCardPanel(cards.size() + 1, cfg, allDevices);
        card.setOnRefresh(this::refreshAllDevices);
        card.setOnRemove(() -> removeChannelCard(card));

        cards.add(card);
        cardsContainer.add(card);
        cardsContainer.add(Box.createVerticalStrut(6));

        updateCardsVisibility();
        revalidate();
        repaint();
    }

    private void removeChannelCard(ChannelCardPanel card) {
        int idx = cards.indexOf(card);
        if (idx < 0) return;

        cards.remove(idx);
        cardsContainer.removeAll();
        for (ChannelCardPanel c : cards) {
            cardsContainer.add(c);
            cardsContainer.add(Box.createVerticalStrut(6));
        }
        reindexCards();
        updateCardsVisibility();
        revalidate();
        repaint();
    }

    private void reindexCards() {
        for (int i = 0; i < cards.size(); i++) {
            cards.get(i).setIndex(i + 1);
        }
    }

    private void updateCardsVisibility() {
        emptyChannelsLabel.setVisible(cards.isEmpty());
    }

    // ============================================================
    //  Устройства
    // ============================================================

    private void refreshAllDevices() {
        try {
            allDevices = AudioSources.listAll();
        } catch (Throwable t) {
            Log.warn("GuiApp: AudioSources.listAll failed: " + t.getMessage());
            allDevices = new ArrayList<>();
            allDevices.add(new AudioDeviceEntry("", "", AudioDeviceEntry.Type.MIC));
        }
        for (ChannelCardPanel card : cards) {
            card.refreshDevices(allDevices);
        }
    }

    // ============================================================
    //  Загрузка конфига в форму
    // ============================================================

    private void loadConfigToForm() {
        Config cfg;
        try {
            cfg = Config.get();
        } catch (Exception e) {
            Log.warn("GuiApp: Config not loaded — using defaults");
            return;
        }

        deviceNameField.setText(cfg.getDeviceName());
        transcriptUrlField.setText(cfg.getTranscriptServerUrl());
        forwardToTranscriptCheck.setSelected(cfg.isForwardToTranscript());
        serverEnabledCheck.setSelected(cfg.isServerEnabled());
        portSpinner.setValue(cfg.getPort());
        apiKeysField.setText(String.join(",", cfg.getApiKeys()));
        debugCheck.setSelected(cfg.isDebug());

        if (cfg.getChannels() != null && !cfg.getChannels().isEmpty()) {
            for (ChannelConfig ch : cfg.getChannels()) {
                addChannelCard(ch);
            }
        } else if (cfg.isMicrophoneEnabled()) {
            // Миграция старого одиночного конфига в одну карточку
            addChannelCard(new ChannelConfig(
                    cfg.getModelPath(),
                    cfg.getAudioDevice(),
                    cfg.getDeviceName(),
                    true));
        } else {
            updateCardsVisibility();
        }
        reindexCards();
    }

    // ============================================================
    //  Сохранение формы в config
    // ============================================================

    private Config saveFormToConfig() {
        Config old = null;
        try { old = Config.get(); } catch (Exception ignored) {}

        String deviceName = deviceNameField.getText().trim();
        if (deviceName.isEmpty()) deviceName = Config.DEFAULT_DEVICE_NAME;

        String transcriptUrl = transcriptUrlField.getText().trim();
        if (transcriptUrl.isEmpty()) transcriptUrl = Config.DEFAULT_TRANSCRIPT_SERVER_URL;
        while (transcriptUrl.endsWith("/")) {
            transcriptUrl = transcriptUrl.substring(0, transcriptUrl.length() - 1);
        }

        List<ChannelConfig> channels = new ArrayList<>();
        for (ChannelCardPanel c : cards) {
            channels.add(c.toConfig());
        }

        String fallbackModel = channels.isEmpty()
                ? (old != null ? old.getModelPath() : Config.DEFAULT_MODEL_PATH)
                : channels.get(0).modelPath;
        String fallbackAudio = channels.isEmpty()
                ? (old != null ? old.getAudioDevice() : "")
                : channels.get(0).audioDevice;

        List<String> apiKeys = new ArrayList<>();
        String keysRaw = apiKeysField.getText().trim();
        if (!keysRaw.isEmpty()) {
            for (String k : keysRaw.split(",")) {
                k = k.trim();
                if (!k.isEmpty()) apiKeys.add(k);
            }
        }

        int port = (Integer) portSpinner.getValue();
        int sampleRate = old != null ? old.getSampleRate() : Config.DEFAULT_SAMPLE_RATE;
        long maxBodyBytes = old != null ? old.getMaxBodyBytes() : Config.DEFAULT_MAX_BODY;
        boolean debug = debugCheck.isSelected();

        Config newCfg = Config.create(
                port,
                fallbackModel,
                sampleRate,
                apiKeys,
                maxBodyBytes,
                old != null ? old.getSourcePath() : null,
                debug,
                deviceName,
                transcriptUrl,
                forwardToTranscriptCheck.isSelected(),
                false,
                serverEnabledCheck.isSelected(),
                fallbackAudio,
                channels
        );

        Config.set(newCfg);

        try {
            newCfg.save();
            if (!running && !starting) {
                statusLabel.setText("● Настройки сохранены в config.json ("
                        + channels.size() + " канал(ов))");
                statusLabel.setForeground(new Color(46, 125, 50));
            }
        } catch (IOException e) {
            Log.error("GuiApp: save failed: " + e.getMessage(), e);
            statusLabel.setText("⚠ Настройки в памяти, но не сохранены: " + e.getMessage());
            statusLabel.setForeground(new Color(200, 120, 0));
        }
        return newCfg;
    }

    // ============================================================
    //  Запуск / остановка
    // ============================================================

    private void startService() {
        if (running || starting) {
            JOptionPane.showMessageDialog(this,
                    "Сервис уже запущен или запускается.", "Информация",
                    JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        Config cfg = saveFormToConfig();
        boolean hasChannels = cfg.hasEnabledChannels();

        if (!cfg.isServerEnabled() && !hasChannels) {
            JOptionPane.showMessageDialog(this,
                    "Включите хотя бы один режим:\n" +
                            "  • HTTP-сервер, или\n" +
                            "  • хотя бы одну карточку канала (галочка «Включён»).",
                    "Нечего запускать",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }

        for (ChannelConfig ch : cfg.getChannels()) {
            if (!ch.enabled) continue;

            if (ch.audioDevice != null && ch.audioDevice.startsWith("process:")
                    && !WindowsVersion.supportsProcessLoopback()) {
                JOptionPane.showMessageDialog(this,
                        "Канал '" + ch.deviceName + "': захват звука конкретного процесса\n"
                                + "недоступен на этой ОС (нужна Windows 10 2004+ / build "
                                + WindowsVersion.MIN_BUILD_PROCESS_LOOPBACK + "+).",
                        "Недоступно", JOptionPane.WARNING_MESSAGE);
                return;
            }
            if (ch.audioDevice != null && ch.audioDevice.startsWith("loopback:")
                    && !WasapiLoopback.isSupported()) {
                JOptionPane.showMessageDialog(this,
                        "Канал '" + ch.deviceName + "': loopback поддерживается только в Windows.",
                        "Недоступно", JOptionPane.WARNING_MESSAGE);
                return;
            }

            Path mp = Main.resolveModelPath(ch.modelPath);
            if (!Files.exists(mp) || !Files.isDirectory(mp)) {
                JOptionPane.showMessageDialog(this,
                        "Канал '" + ch.deviceName + "': каталог модели не найден:\n" + mp,
                        "Ошибка", JOptionPane.ERROR_MESSAGE);
                return;
            }
        }

        if (cfg.isServerEnabled()) {
            Path mp = Main.resolveModelPath(cfg.getModelPath());
            if (!Files.exists(mp) || !Files.isDirectory(mp)) {
                JOptionPane.showMessageDialog(this,
                        "HTTP-сервер: каталог модели не найден:\n" + mp,
                        "Ошибка", JOptionPane.ERROR_MESSAGE);
                return;
            }
        }

        starting = true;
        setControlsEnabled(false);
        startButton.setEnabled(false);
        stopButton.setEnabled(true);
        statusLabel.setText("⏳ Запуск (загрузка моделей и источников)...");
        statusLabel.setForeground(new Color(200, 120, 0));

        final Config fcfg = cfg;
        final boolean fHasChannels = hasChannels;

        new Thread(() -> {
            String err = null;
            MultiChannelManager mm = null;
            ServerManager sm = null;

            try {
                if (fcfg.isForwardToTranscript() || fHasChannels) {
                    TranscriptClient.init(fcfg.getTranscriptServerUrl(), fcfg.getDeviceName());
                }

                if (fcfg.isServerEnabled()) {
                    Path mp = Main.resolveModelPath(fcfg.getModelPath());
                    Log.info("GuiApp: loading HTTP Vosk model → " + mp);
                    VoskEngine.init(mp.toString(), fcfg.getSampleRate());
                }

                if (fHasChannels) {
                    mm = new MultiChannelManager(fcfg.getSampleRate());
                    int started = mm.start(fcfg.getChannels());
                    if (started == 0) {
                        err = "Не удалось запустить ни один канал (см. лог)";
                    }
                }

                if (err == null && fcfg.isServerEnabled()) {
                    sm = new ServerManager();
                    try {
                        sm.start(fcfg.getPort());
                    } catch (IOException e) {
                        err = "Не удалось запустить HTTP-сервер на порту "
                                + fcfg.getPort() + ": " + e.getMessage();
                    }
                }
            } catch (Throwable t) {
                err = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                Log.error("GuiApp: start failed: " + err, t);
            }

            final String ferr = err;
            final MultiChannelManager fmm = mm;
            final ServerManager fsm = sm;

            SwingUtilities.invokeLater(() -> {
                starting = false;
                if (ferr != null) {
                    if (fmm != null) try { fmm.stop(); } catch (Exception ignored) {}
                    if (fsm != null) try { fsm.stop(); } catch (Exception ignored) {}
                    TranscriptClient.close();
                    running = false;
                    setControlsEnabled(true);
                    startButton.setEnabled(true);
                    stopButton.setEnabled(false);
                    statusLabel.setText("✗ Ошибка запуска: " + ferr);
                    statusLabel.setForeground(new Color(180, 0, 0));
                    JOptionPane.showMessageDialog(this,
                            "Не удалось запустить сервис:\n" + ferr,
                            "Ошибка", JOptionPane.ERROR_MESSAGE);
                    return;
                }

                multiManager = fmm;
                serverManager = fsm;
                running = true;
                setControlsEnabled(false);
                startButton.setEnabled(false);
                stopButton.setEnabled(true);
                statusLabel.setText("● Сервис работает");
                statusLabel.setForeground(new Color(46, 125, 50));
                updateServerInfo(fcfg);
                Log.info("GuiApp: service started");
            });
        }, "gui-start-worker").start();
    }

    private void stopService() {
        if (!running && !starting) return;
        starting = false;
        stopServiceQuietly();
        running = false;
        setControlsEnabled(true);
        startButton.setEnabled(true);
        stopButton.setEnabled(false);
        statusLabel.setText("■ Остановлено");
        statusLabel.setForeground(new Color(60, 60, 60));
        serverInfoLabel.setText(" ");
        Log.info("GuiApp: service stopped");
    }

    private void stopServiceQuietly() {
        if (multiManager != null) {
            try { multiManager.stop(); } catch (Exception ignored) {}
            multiManager = null;
        }
        if (serverManager != null) {
            try { serverManager.stop(); } catch (Exception ignored) {}
            serverManager = null;
        }
        TranscriptClient.close();
    }

    private void setControlsEnabled(boolean enabled) {
        for (ChannelCardPanel c : cards) {
            c.setFieldsEnabled(enabled);
        }
        addChannelButton.setEnabled(enabled);
        deviceNameField.setEnabled(enabled);
        transcriptUrlField.setEnabled(enabled);
        forwardToTranscriptCheck.setEnabled(enabled);
        serverEnabledCheck.setEnabled(enabled);
        portSpinner.setEnabled(enabled);
        apiKeysField.setEnabled(enabled);
        debugCheck.setEnabled(enabled);
        saveButton.setEnabled(enabled);
    }

    private void updateServerInfo(Config cfg) {
        StringBuilder sb = new StringBuilder();
        sb.append("Режимы: ");
        List<String> modes = new ArrayList<>();

        if (cfg.isServerEnabled()) {
            modes.add("HTTP :" + cfg.getPort());
        }

        int channelsEnabled = 0;
        for (ChannelConfig c : cfg.getChannels()) {
            if (c.enabled) channelsEnabled++;
        }
        if (channelsEnabled > 0) {
            modes.add("Каналы: " + channelsEnabled);
        }

        if (cfg.isForwardToTranscript()) {
            modes.add("FORWARD → " + cfg.getTranscriptServerUrl());
        }

        sb.append(String.join(" | ", modes));
        serverInfoLabel.setText(sb.toString());
    }
}