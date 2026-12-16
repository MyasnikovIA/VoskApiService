package ru.miacomsoft.api.vosk_api;

import javax.swing.*;
import javax.swing.border.TitledBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * GUI-режим приложения (запускается, когда нет аргументов командной строки).
 *
 * Позволяет:
 *   1) выбрать путь к модели Vosk;
 *   2) выбрать входное аудиоустройство (микрофон);
 *   3) указать имя устройства (deviceName — имя «автора» сообщений);
 *   4) указать адрес TranscriptServer (куда слать сообщения);
 *   5) включить/выключить HTTP-сервер /v1/tools/asr;
 *   6) сохранить всё в config.json;
 *   7) запустить/остановить сервис.
 */
public final class GuiApp extends JFrame {

    // ---- Поля формы ----
    private JTextField modelPathField;
    private JComboBox<String> audioDeviceCombo;
    private JTextField deviceNameField;
    private JTextField transcriptUrlField;
    private JCheckBox serverEnabledCheck;
    private JCheckBox microphoneEnabledCheck;
    private JCheckBox forwardToTranscriptCheck;
    private JSpinner portSpinner;
    private JTextField apiKeysField;
    private JCheckBox debugCheck;

    // ---- Кнопки ----
    private JButton browseModelButton;
    private JButton refreshDevicesButton;
    private JButton saveButton;
    private JButton startButton;
    private JButton stopButton;

    // ---- Статус ----
    private JLabel statusLabel;
    private JLabel modelInfoLabel;
    private JLabel serverInfoLabel;

    // ---- Runtime ----
    private ServerManager serverManager;
    private MicrophoneCapture micCapture;
    private boolean running = false;
    /** Путь модели, реально загруженной в VoskEngine (null = не загружена). */
    private String loadedModelPath = null;

    public GuiApp() {
        initUI();
        loadConfigToForm();

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                stopServiceQuietly();
                Config cfg = null;
                try { cfg = Config.get(); } catch (Exception ignored) {}
                if (cfg != null) {
                    try { cfg.save(); } catch (IOException ignored) {}
                }
                TranscriptClient.close();
                VoskEngine.close();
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
        setSize(780, 660);
        setLocationRelativeTo(null);
        setLayout(new BorderLayout(10, 10));

        JPanel form = new JPanel();
        form.setLayout(new BoxLayout(form, BoxLayout.Y_AXIS));
        form.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        form.add(buildModelPanel());
        form.add(Box.createVerticalStrut(8));
        form.add(buildAudioPanel());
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

    private JPanel buildModelPanel() {
        JPanel p = new JPanel(new BorderLayout(5, 5));
        p.setBorder(new TitledBorder("Модель Vosk"));

        modelPathField = new JTextField();
        modelPathField.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e)  { updateModelInfo(); }
            @Override public void removeUpdate(DocumentEvent e)  { updateModelInfo(); }
            @Override public void changedUpdate(DocumentEvent e) { updateModelInfo(); }
        });

        browseModelButton = new JButton("Обзор...");
        browseModelButton.addActionListener(e -> browseModel());

        JPanel row = new JPanel(new BorderLayout(5, 0));
        row.add(modelPathField, BorderLayout.CENTER);
        row.add(browseModelButton, BorderLayout.EAST);

        modelInfoLabel = new JLabel(" ");
        modelInfoLabel.setFont(modelInfoLabel.getFont().deriveFont(Font.PLAIN, 11f));
        modelInfoLabel.setForeground(Color.GRAY);

        p.add(row, BorderLayout.CENTER);
        p.add(modelInfoLabel, BorderLayout.SOUTH);
        return p;
    }

    private JPanel buildAudioPanel() {
        JPanel p = new JPanel(new GridBagLayout());
        p.setBorder(new TitledBorder("Источник звука (микрофон)"));
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(3, 3, 3, 3);
        c.anchor = GridBagConstraints.WEST;

        // Устройство
        c.gridx = 0; c.gridy = 0; c.weightx = 0;
        p.add(new JLabel("Устройство:"), c);

        c.gridx = 1; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        audioDeviceCombo = new JComboBox<>();
        // Кастомный рендерер: пустая строка → "(по умолчанию)"
        audioDeviceCombo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(
                    JList<?> list, Object value, int index,
                    boolean isSelected, boolean cellHasFocus) {
                super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                if (value == null || value.toString().isEmpty()) {
                    setText("(по умолчанию)");
                }
                return this;
            }
        });
        refreshAudioDevices();
        p.add(audioDeviceCombo, c);

        c.gridx = 2; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        refreshDevicesButton = new JButton("↻");
        refreshDevicesButton.setToolTipText("Обновить список устройств");
        refreshDevicesButton.addActionListener(e -> refreshAudioDevices());
        p.add(refreshDevicesButton, c);

        // Микрофон вкл/выкл
        c.gridx = 0; c.gridy = 1; c.gridwidth = 3; c.fill = GridBagConstraints.HORIZONTAL;
        microphoneEnabledCheck = new JCheckBox(
                "Захватывать микрофон (потоковое распознавание)");
        p.add(microphoneEnabledCheck, c);

        return p;
    }

    private JPanel buildTranscriptPanel() {
        JPanel p = new JPanel(new GridBagLayout());
        p.setBorder(new TitledBorder("Стенограф (проект 2)"));
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(3, 3, 3, 3);
        c.anchor = GridBagConstraints.WEST;

        c.gridx = 0; c.gridy = 0;
        p.add(new JLabel("Имя устройства:"), c);

        c.gridx = 1; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        deviceNameField = new JTextField(20);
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

        modelPathField.setText(cfg.getModelPath());
        updateModelInfo();

        deviceNameField.setText(cfg.getDeviceName());
        transcriptUrlField.setText(cfg.getTranscriptServerUrl());
        forwardToTranscriptCheck.setSelected(cfg.isForwardToTranscript());
        microphoneEnabledCheck.setSelected(cfg.isMicrophoneEnabled());
        serverEnabledCheck.setSelected(cfg.isServerEnabled());
        portSpinner.setValue(cfg.getPort());
        apiKeysField.setText(String.join(",", cfg.getApiKeys()));
        debugCheck.setSelected(cfg.isDebug());

        String device = cfg.getAudioDevice();
        if (device != null && !device.isEmpty()) {
            ensureDeviceInCombo(device);
            audioDeviceCombo.setSelectedItem(device);
        } else {
            audioDeviceCombo.setSelectedIndex(0);
        }
    }

    private void ensureDeviceInCombo(String device) {
        for (int i = 0; i < audioDeviceCombo.getItemCount(); i++) {
            if (device.equals(audioDeviceCombo.getItemAt(i))) {
                return;
            }
        }
        audioDeviceCombo.addItem(device);
    }

    // ============================================================
    //  Действия
    // ============================================================

    private void browseModel() {
        JFileChooser fc = new JFileChooser();
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        fc.setDialogTitle("Выберите каталог модели Vosk");
        String current = modelPathField.getText().trim();
        if (!current.isEmpty()) {
            try {
                Path p = Paths.get(current);
                if (Files.exists(p)) {
                    fc.setCurrentDirectory(p.toFile());
                }
            } catch (Exception ignored) {}
        }
        int result = fc.showOpenDialog(this);
        if (result == JFileChooser.APPROVE_OPTION) {
            modelPathField.setText(fc.getSelectedFile().getAbsolutePath());
            // DocumentListener сам вызовет updateModelInfo()
        }
    }

    private void refreshAudioDevices() {
        String prev = (String) audioDeviceCombo.getSelectedItem();
        audioDeviceCombo.removeAllItems();
        List<String> devices = MicrophoneCapture.listInputDevices();
        for (String d : devices) {
            audioDeviceCombo.addItem(d);
        }
        if (prev != null) {
            ensureDeviceInCombo(prev);
            audioDeviceCombo.setSelectedItem(prev);
        }
    }

    private void updateModelInfo() {
        String path = modelPathField.getText().trim();
        if (path.isEmpty()) {
            modelInfoLabel.setText("Путь не задан");
            modelInfoLabel.setForeground(new Color(180, 0, 0));
            return;
        }
        Path p;
        try {
            p = Paths.get(path);
        } catch (Exception e) {
            modelInfoLabel.setText("✗ Некорректный путь");
            modelInfoLabel.setForeground(new Color(180, 0, 0));
            return;
        }
        if (!Files.exists(p)) {
            modelInfoLabel.setText("✗ Каталог не существует");
            modelInfoLabel.setForeground(new Color(180, 0, 0));
            return;
        }
        if (!Files.isDirectory(p)) {
            modelInfoLabel.setText("✗ Это не каталог");
            modelInfoLabel.setForeground(new Color(180, 0, 0));
            return;
        }
        boolean looksLikeModel = Files.exists(p.resolve("am.conf"))
                || Files.exists(p.resolve("conf"))
                || Files.exists(p.resolve("graph"));
        if (looksLikeModel) {
            modelInfoLabel.setText("✓ Модель найдена");
            modelInfoLabel.setForeground(new Color(46, 125, 50));
        } else {
            modelInfoLabel.setText("⚠ Каталог существует, но не похож на модель Vosk");
            modelInfoLabel.setForeground(new Color(200, 120, 0));
        }
    }

    // ============================================================
    //  Сохранение формы в config
    // ============================================================

    private Config saveFormToConfig() {
        Config old = null;
        try { old = Config.get(); } catch (Exception ignored) {}

        String modelPath = modelPathField.getText().trim();
        if (modelPath.isEmpty()) {
            modelPath = Config.DEFAULT_MODEL_PATH;
        }

        String deviceName = deviceNameField.getText().trim();
        if (deviceName.isEmpty()) {
            deviceName = Config.DEFAULT_DEVICE_NAME;
        }

        String transcriptUrl = transcriptUrlField.getText().trim();
        if (transcriptUrl.isEmpty()) {
            transcriptUrl = Config.DEFAULT_TRANSCRIPT_SERVER_URL;
        }
        while (transcriptUrl.endsWith("/")) {
            transcriptUrl = transcriptUrl.substring(0, transcriptUrl.length() - 1);
        }

        String audioDevice = (String) audioDeviceCombo.getSelectedItem();
        if (audioDevice == null) audioDevice = "";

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
                modelPath,
                sampleRate,
                apiKeys,
                maxBodyBytes,
                old != null ? old.getSourcePath() : null,
                debug,
                deviceName,
                transcriptUrl,
                forwardToTranscriptCheck.isSelected(),
                microphoneEnabledCheck.isSelected(),
                serverEnabledCheck.isSelected(),
                audioDevice
        );

        Config.set(newCfg);

        try {
            newCfg.save();
            if (!running) {
                statusLabel.setText("● Настройки сохранены в config.json");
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
        if (running) {
            JOptionPane.showMessageDialog(this,
                    "Сервис уже запущен.", "Информация",
                    JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        Config cfg = saveFormToConfig();

        if (!cfg.isServerEnabled() && !cfg.isMicrophoneEnabled()) {
            JOptionPane.showMessageDialog(this,
                    "Включите хотя бы один режим:\n" +
                            "  • HTTP-сервер, или\n" +
                            "  • захват микрофона.",
                    "Нечего запускать",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }

        // ---- Проверка модели ----
        Path modelPath = Main.resolveModelPath(cfg.getModelPath());
        if (!Files.exists(modelPath) || !Files.isDirectory(modelPath)) {
            JOptionPane.showMessageDialog(this,
                    "Каталог модели не найден:\n" + modelPath,
                    "Ошибка",
                    JOptionPane.ERROR_MESSAGE);
            return;
        }

        // ---- Перезагрузка модели, если путь изменился ----
        String newModelPathStr = modelPath.toString();
        if (VoskEngine.isReady() && loadedModelPath != null
                && !loadedModelPath.equals(newModelPathStr)) {
            Log.info("GuiApp: model path changed → reloading");
            Log.info("  was: " + loadedModelPath);
            Log.info("  now: " + newModelPathStr);
            VoskEngine.close();
            loadedModelPath = null;
        }

        try {
            VoskEngine.init(newModelPathStr, cfg.getSampleRate());
            loadedModelPath = newModelPathStr;
        } catch (IOException e) {
            Log.error("GuiApp: Vosk init failed: " + e.getMessage(), e);
            JOptionPane.showMessageDialog(this,
                    "Не удалось загрузить модель Vosk:\n" + e.getMessage(),
                    "Ошибка",
                    JOptionPane.ERROR_MESSAGE);
            return;
        }

        // ---- TranscriptClient ----
        if (cfg.isForwardToTranscript() || cfg.isMicrophoneEnabled()) {
            TranscriptClient.init(cfg.getTranscriptServerUrl(), cfg.getDeviceName());
        }

        // ---- Microphone ----
        micCapture = null;
        if (cfg.isMicrophoneEnabled()) {
            micCapture = new MicrophoneCapture(cfg.getSampleRate(), cfg.getAudioDevice());
            micCapture.start();
        }

        // ---- HTTP-сервер ----
        serverManager = new ServerManager();
        if (cfg.isServerEnabled()) {
            try {
                serverManager.start(cfg.getPort());
            } catch (IOException e) {
                Log.error("GuiApp: HTTP server start failed: " + e.getMessage(), e);
                if (micCapture != null) try { micCapture.stop(); } catch (Exception ignored) {}
                micCapture = null;
                TranscriptClient.close();
                JOptionPane.showMessageDialog(this,
                        "Не удалось запустить HTTP-сервер на порту " + cfg.getPort()
                                + ":\n" + e.getMessage(),
                        "Ошибка",
                        JOptionPane.ERROR_MESSAGE);
                return;
            }
        }

        running = true;
        updateRunningUi(true);
        statusLabel.setText("● Сервис работает");
        statusLabel.setForeground(new Color(46, 125, 50));
        updateServerInfo(cfg);
        Log.info("GuiApp: service started");
    }

    private void stopService() {
        if (!running) return;
        stopServiceQuietly();
        running = false;
        updateRunningUi(false);
        statusLabel.setText("■ Остановлено (модель остаётся загруженной)");
        statusLabel.setForeground(new Color(60, 60, 60));
        serverInfoLabel.setText(" ");
        Log.info("GuiApp: service stopped");
    }

    /**
     * Останавливает HTTP-сервер и микрофон, закрывает TranscriptClient.
     * Модель Vosk НЕ выгружается — чтобы повторный запуск с той же моделью
     * был мгновенным. Если путь изменится — startService() перезагрузит.
     */
    private void stopServiceQuietly() {
        if (micCapture != null) {
            try { micCapture.stop(); } catch (Exception ignored) {}
            micCapture = null;
        }
        if (serverManager != null) {
            try { serverManager.stop(); } catch (Exception ignored) {}
            serverManager = null;
        }
        TranscriptClient.close();
    }

    private void updateRunningUi(boolean run) {
        startButton.setEnabled(!run);
        stopButton.setEnabled(run);
        modelPathField.setEnabled(!run);
        browseModelButton.setEnabled(!run);
        audioDeviceCombo.setEnabled(!run);
        refreshDevicesButton.setEnabled(!run);
        deviceNameField.setEnabled(!run);
        transcriptUrlField.setEnabled(!run);
        forwardToTranscriptCheck.setEnabled(!run);
        microphoneEnabledCheck.setEnabled(!run);
        serverEnabledCheck.setEnabled(!run);
        portSpinner.setEnabled(!run);
        apiKeysField.setEnabled(!run);
        debugCheck.setEnabled(!run);
        saveButton.setEnabled(!run);
    }

    private void updateServerInfo(Config cfg) {
        StringBuilder sb = new StringBuilder();
        sb.append("Режимы: ");
        List<String> modes = new ArrayList<>();
        if (cfg.isServerEnabled()) {
            modes.add("HTTP :" + cfg.getPort());
        }
        if (cfg.isMicrophoneEnabled()) {
            modes.add("MIC → " + cfg.getTranscriptServerUrl());
        }
        if (cfg.isForwardToTranscript()) {
            modes.add("FORWARD → " + cfg.getTranscriptServerUrl());
        }
        sb.append(String.join(" | ", modes));
        serverInfoLabel.setText(sb.toString());
    }
}