package ru.miacomsoft.api.vosk_api.gui;

import ru.miacomsoft.api.vosk_api.*;
import ru.miacomsoft.api.vosk_api.client.TranscriptClient;
import ru.miacomsoft.api.vosk_api.device.AudioDeviceEntry;
import ru.miacomsoft.api.vosk_api.device.AudioSource;
import ru.miacomsoft.api.vosk_api.device.AudioSources;
import ru.miacomsoft.api.vosk_api.device.WindowsVersion;
import ru.miacomsoft.api.vosk_api.server.ServerManager;
import ru.miacomsoft.api.vosk_api.vosk.VoskEngine;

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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * GUI-режим приложения (запускается, когда нет аргументов командной строки).
 *
 * Модель Vosk загружается в фоне сразу при старте GUI и перезагружается
 * при изменении пути. Если пользователь нажал «Запустить» во время
 * загрузки — сервис стартует автоматически после её окончания.
 */
public final class GuiApp extends JFrame {

    // ---- Поля формы ----
    private JTextField modelPathField;
    private JComboBox<AudioDeviceEntry> audioDeviceCombo;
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
    private JLabel platformInfoLabel;

    // ---- Runtime ----
    private ServerManager serverManager;
    private AudioSource audioSource;
    private boolean running = false;

    // ---- Модель ----
    private volatile String loadedModelPath = null;      // путь реально загруженной модели
    private volatile boolean modelLoading = false;       // идёт фоновая загрузка
    private volatile String pendingModelRequest = null;  // последний запрошенный путь
    private volatile String lastModelLoadError = null;   // последняя ошибка загрузки
    private volatile boolean startRequestedWhileLoading = false;

    /** Один поток для всех операций с VoskEngine — исключает гонки. */
    private final ExecutorService modelExecutor =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "model-loader");
                t.setDaemon(true);
                return t;
            });
    private final Object modelLock = new Object();
    private javax.swing.Timer modelDebounceTimer;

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
                try { modelExecutor.shutdownNow(); } catch (Exception ignored) {}
                TranscriptClient.close();
                VoskEngine.close();
                dispose();
                System.exit(0);
            }
        });

        // ---- Автозагрузка модели при старте GUI ----
        String initialPath = modelPathField.getText().trim();
        if (isValidModelPath(initialPath)) {
            requestModelLoad(initialPath, false);
        }
    }

    // ============================================================
    //  UI
    // ============================================================

    private void initUI() {
        setTitle("VoskApiService — панель управления");
        setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        setSize(820, 720);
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
            @Override public void insertUpdate(DocumentEvent e)  { onModelPathChanged(); }
            @Override public void removeUpdate(DocumentEvent e)  { onModelPathChanged(); }
            @Override public void changedUpdate(DocumentEvent e) { onModelPathChanged(); }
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

    private void onModelPathChanged() {
        updateModelInfo();
        scheduleModelReloadDebounced();
    }

    private JPanel buildAudioPanel() {
        JPanel p = new JPanel(new GridBagLayout());
        p.setBorder(new TitledBorder("Источник звука"));
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(3, 3, 3, 3);
        c.anchor = GridBagConstraints.WEST;

        c.gridx = 0; c.gridy = 0; c.weightx = 0;
        p.add(new JLabel("Устройство:"), c);

        c.gridx = 1; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        audioDeviceCombo = new JComboBox<>();
        audioDeviceCombo.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(
                    JList<?> list, Object value, int index,
                    boolean isSelected, boolean cellHasFocus) {
                super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                if (value instanceof AudioDeviceEntry) {
                    AudioDeviceEntry e = (AudioDeviceEntry) value;
                    setText(e.displayLabel());
                }
                return this;
            }
        });
        refreshAudioDevices();
        p.add(audioDeviceCombo, c);

        c.gridx = 2; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        refreshDevicesButton = new JButton("↻");
        refreshDevicesButton.setToolTipText(
                "Обновить список источников (микрофоны, loopback, процессы)");
        refreshDevicesButton.addActionListener(e -> refreshAudioDevices());
        p.add(refreshDevicesButton, c);

        c.gridx = 0; c.gridy = 1; c.gridwidth = 3; c.fill = GridBagConstraints.HORIZONTAL;
        platformInfoLabel = new JLabel(buildPlatformInfoText());
        platformInfoLabel.setFont(platformInfoLabel.getFont().deriveFont(Font.PLAIN, 11f));
        platformInfoLabel.setForeground(new Color(60, 60, 60));
        p.add(platformInfoLabel, c);

        c.gridx = 0; c.gridy = 2; c.gridwidth = 3; c.fill = GridBagConstraints.HORIZONTAL;
        JLabel hint = new JLabel(
                "[MIC] — микрофон / Stereo Mix / Monitor; "
                        + "[LOOPBACK] — весь звук с наушников/динамиков; "
                        + "[PROCESS] — звук конкретной программы (Windows 10 2004+).");
        hint.setFont(hint.getFont().deriveFont(Font.PLAIN, 11f));
        hint.setForeground(Color.GRAY);
        p.add(hint, c);

        c.gridx = 0; c.gridy = 3; c.gridwidth = 3; c.fill = GridBagConstraints.HORIZONTAL;
        microphoneEnabledCheck = new JCheckBox(
                "Захватывать звук с выбранного источника (потоковое распознавание)");
        p.add(microphoneEnabledCheck, c);

        return p;
    }

    private String buildPlatformInfoText() {
        if (!WindowsVersion.isWindows()) {
            String osName = System.getProperty("os.name", "?");
            return "⚠ ОС: " + osName
                    + " — доступны только [MIC] (включая Monitor of … / BlackHole); "
                    + "WASAPI loopback и process-loopback недоступны.";
        }
        int build = WindowsVersion.getBuildNumber();
        if (WindowsVersion.supportsProcessLoopback()) {
            return "✓ Windows (build " + build + ") — доступны MIC, LOOPBACK и PROCESS.";
        }
        return "⚠ Windows (build " + build + ") — доступны MIC и LOOPBACK; "
                + "PROCESS требует Windows 10 2004+ (build "
                + WindowsVersion.MIN_BUILD_PROCESS_LOOPBACK + "+).";
    }

    private JPanel buildTranscriptPanel() {
        JPanel p = new JPanel(new GridBagLayout());
        p.setBorder(new TitledBorder("Стенограф (Server_message)"));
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

        String audioCfg = cfg.getAudioDevice();
        List<AudioDeviceEntry> all = collectComboEntries();
        AudioDeviceEntry resolved = AudioSources.resolve(all, audioCfg);
        if (resolved != null) {
            String resolvedCfg = resolved.toConfigString();
            if (audioCfg != null && !audioCfg.isBlank()
                    && !audioCfg.equals(resolvedCfg)) {
                if (audioCfg.startsWith("loopback:")) {
                    AudioDeviceEntry missing = AudioDeviceEntry.fromConfigString(
                            audioCfg, audioCfg.substring("loopback:".length())
                                    + " (не найдено)");
                    audioDeviceCombo.addItem(missing);
                    resolved = missing;
                } else if (audioCfg.startsWith("process:")) {
                    String pid = audioCfg.substring("process:".length());
                    String suffix = WindowsVersion.supportsProcessLoopback()
                            ? " (процесс не найден)"
                            : " (не поддерживается ОС)";
                    AudioDeviceEntry missing = AudioDeviceEntry.fromConfigString(
                            audioCfg, "PID " + pid + suffix);
                    audioDeviceCombo.addItem(missing);
                    resolved = missing;
                }
            }
            audioDeviceCombo.setSelectedItem(resolved);
        }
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
        }
    }

    private void refreshAudioDevices() {
        String prevCfg = "";
        Object sel = audioDeviceCombo.getSelectedItem();
        if (sel instanceof AudioDeviceEntry) {
            prevCfg = ((AudioDeviceEntry) sel).toConfigString();
        }

        audioDeviceCombo.removeAllItems();
        List<AudioDeviceEntry> all = collectComboEntries();
        for (AudioDeviceEntry e : all) {
            audioDeviceCombo.addItem(e);
        }

        AudioDeviceEntry resolved = AudioSources.resolve(all, prevCfg);
        if (resolved != null) {
            audioDeviceCombo.setSelectedItem(resolved);
        } else if (audioDeviceCombo.getItemCount() > 0) {
            audioDeviceCombo.setSelectedIndex(0);
        }
    }

    private List<AudioDeviceEntry> collectComboEntries() {
        try {
            return AudioSources.listAll();
        } catch (Throwable t) {
            Log.warn("GuiApp: AudioSources.listAll failed: " + t.getMessage());
            List<AudioDeviceEntry> fallback = new ArrayList<>();
            fallback.add(new AudioDeviceEntry("", "", AudioDeviceEntry.Type.MIC));
            return fallback;
        }
    }

    // ============================================================
    //  Модель: проверка, фоновая загрузка, debounce
    // ============================================================

    private boolean isValidModelPath(String path) {
        if (path == null || path.isBlank()) return false;
        try {
            Path p = Paths.get(path);
            if (!Files.exists(p) || !Files.isDirectory(p)) return false;
            return Files.exists(p.resolve("am.conf"))
                    || Files.exists(p.resolve("conf"))
                    || Files.exists(p.resolve("graph"));
        } catch (Exception e) {
            return false;
        }
    }

    private int getEffectiveSampleRate() {
        try { return Config.get().getSampleRate(); }
        catch (Exception e) { return Config.DEFAULT_SAMPLE_RATE; }
    }

    private void scheduleModelReloadDebounced() {
        if (modelDebounceTimer == null) {
            modelDebounceTimer = new javax.swing.Timer(800, e -> {
                String path = modelPathField.getText().trim();
                if (isValidModelPath(path)) {
                    requestModelLoad(path, false);
                }
            });
            modelDebounceTimer.setRepeats(false);
        }
        modelDebounceTimer.restart();
    }

    /**
     * Запросить фоновую загрузку модели (дедуплицирует запросы).
     * Если тот же путь уже грузится — повторная задача не ставится.
     */
    private void requestModelLoad(String rawPath, boolean force) {
        final String newPathStr = Main.resolveModelPath(rawPath).toString();

        synchronized (modelLock) {
            if (!force && VoskEngine.isReady() && newPathStr.equals(loadedModelPath)) {
                SwingUtilities.invokeLater(this::updateModelInfo);
                return;
            }
            if (modelLoading && newPathStr.equals(pendingModelRequest)) {
                return; // уже грузится этот же путь
            }

            pendingModelRequest = newPathStr;
            modelLoading = true;
            lastModelLoadError = null;
            final int rate = getEffectiveSampleRate();

            SwingUtilities.invokeLater(() -> {
                modelInfoLabel.setText("⏳ Загрузка модели…");
                modelInfoLabel.setForeground(new Color(200, 120, 0));
            });

            modelExecutor.submit(() -> {
                try {
                    synchronized (modelLock) {
                        if (!newPathStr.equals(pendingModelRequest)) {
                            Log.debug("GuiApp: skip stale model load: " + newPathStr);
                            return;
                        }
                    }

                    Log.info("GuiApp: loading model → " + newPathStr);
                    boolean sameAsLoaded = VoskEngine.isReady()
                            && newPathStr.equals(loadedModelPath);
                    if (!sameAsLoaded) {
                        if (VoskEngine.isReady()) {
                            VoskEngine.close();
                            loadedModelPath = null;
                        }
                        VoskEngine.init(newPathStr, rate);
                        loadedModelPath = newPathStr;
                    }
                } catch (Throwable t) {
                    String err = errorMessage(t);
                    lastModelLoadError = err;
                    Log.error("GuiApp: model load failed: " + err, t);
                    SwingUtilities.invokeLater(() -> {
                        modelInfoLabel.setText("✗ Ошибка загрузки модели: " + err);
                        modelInfoLabel.setForeground(new Color(180, 0, 0));
                        startRequestedWhileLoading = false;
                        JOptionPane.showMessageDialog(this,
                                "Не удалось загрузить модель Vosk:\n" + err,
                                "Ошибка",
                                JOptionPane.ERROR_MESSAGE);
                    });
                } finally {
                    boolean becameIdle = false;
                    synchronized (modelLock) {
                        if (newPathStr.equals(pendingModelRequest)) {
                            modelLoading = false;
                            becameIdle = true;
                        }
                    }
                    final boolean idleNow = becameIdle;
                    SwingUtilities.invokeLater(() -> {
                        updateModelInfo();
                        if (idleNow && startRequestedWhileLoading
                                && VoskEngine.isReady()
                                && newPathStr.equals(loadedModelPath)) {
                            startRequestedWhileLoading = false;
                            statusLabel.setText("● Модель загружена — запуск…");
                            statusLabel.setForeground(new Color(46, 125, 50));
                            startService();
                        } else if (idleNow && startRequestedWhileLoading) {
                            // загрузка не удалась — сбросить флаг
                            startRequestedWhileLoading = false;
                        }
                    });
                }
            });
        }
    }

    private static String errorMessage(Throwable t) {
        if (t == null) return "неизвестная ошибка";
        Throwable c = t;
        while (c.getCause() != null && c.getCause() != c
                && c instanceof RuntimeException) {
            c = c.getCause();
        }
        String m = c.getMessage();
        if (m == null || m.isBlank()) {
            m = c.getClass().getSimpleName();
        }
        return m;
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
        if (!looksLikeModel) {
            modelInfoLabel.setText("⚠ Каталог существует, но не похож на модель Vosk");
            modelInfoLabel.setForeground(new Color(200, 120, 0));
            return;
        }

        if (modelLoading) {
            modelInfoLabel.setText("⏳ Загрузка модели…");
            modelInfoLabel.setForeground(new Color(200, 120, 0));
            return;
        }

        String resolved = Main.resolveModelPath(path).toString();
        if (VoskEngine.isReady() && resolved.equals(loadedModelPath)) {
            modelInfoLabel.setText("✓ Модель загружена");
            modelInfoLabel.setForeground(new Color(46, 125, 50));
        } else if (lastModelLoadError != null) {
            modelInfoLabel.setText("✗ Ошибка загрузки модели: " + lastModelLoadError);
            modelInfoLabel.setForeground(new Color(180, 0, 0));
        } else {
            modelInfoLabel.setText("✓ Модель найдена (будет загружена)");
            modelInfoLabel.setForeground(new Color(46, 125, 50));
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

        String audioConfigValue = "";
        Object sel = audioDeviceCombo.getSelectedItem();
        if (sel instanceof AudioDeviceEntry) {
            audioConfigValue = ((AudioDeviceEntry) sel).toConfigString();
        }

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
                audioConfigValue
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
                            "  • захват звука с выбранного источника.",
                    "Нечего запускать",
                    JOptionPane.WARNING_MESSAGE);
            return;
        }

        if (cfg.isMicrophoneEnabled()) {
            String audioCfg = cfg.getAudioDevice();
            if (audioCfg != null && audioCfg.startsWith("process:")
                    && !WindowsVersion.supportsProcessLoopback()) {
                JOptionPane.showMessageDialog(this,
                        "Захват звука конкретного процесса недоступен на этой ОС.\n\n"
                                + "Application Loopback API поддерживается только в Windows 10 "
                                + "версии 2004 (build " + WindowsVersion.MIN_BUILD_PROCESS_LOOPBACK
                                + ") и новее.\n\n"
                                + "Выберите другой источник ([MIC] или [LOOPBACK]).",
                        "Недоступно",
                        JOptionPane.WARNING_MESSAGE);
                return;
            }
        }

        Path modelPath = Main.resolveModelPath(cfg.getModelPath());
        if (!Files.exists(modelPath) || !Files.isDirectory(modelPath)) {
            JOptionPane.showMessageDialog(this,
                    "Каталог модели не найден:\n" + modelPath,
                    "Ошибка",
                    JOptionPane.ERROR_MESSAGE);
            return;
        }

        // ---- Модель Vosk: если ещё не готова — запустить загрузку и вернуться ----
        String resolvedModelPath = modelPath.toString();
        boolean modelReady = VoskEngine.isReady()
                && resolvedModelPath.equals(loadedModelPath);
        if (!modelReady) {
            startRequestedWhileLoading = true;
            requestModelLoad(cfg.getModelPath(), false);
            statusLabel.setText("⏳ Загрузка модели, запуск после завершения…");
            statusLabel.setForeground(new Color(200, 120, 0));
            return;
        }

        // ---- TranscriptClient ----
        if (cfg.isForwardToTranscript() || cfg.isMicrophoneEnabled()) {
            TranscriptClient.init(cfg.getTranscriptServerUrl(), cfg.getDeviceName());
        }

        // ---- Источник звука ----
        audioSource = null;
        if (cfg.isMicrophoneEnabled()) {
            try {
                audioSource = AudioSources.createFromConfigString(
                        cfg.getAudioDevice(), cfg.getSampleRate());
                audioSource.start();
                Log.info("GuiApp: audio source started: " + cfg.getAudioDevice());
            } catch (Throwable t) {
                Log.error("GuiApp: cannot start audio source: " + t.getMessage(), t);
                JOptionPane.showMessageDialog(this,
                        "Не удалось запустить источник звука:\n" + t.getMessage(),
                        "Ошибка",
                        JOptionPane.ERROR_MESSAGE);
                audioSource = null;
            }
        }

        // ---- HTTP-сервер ----
        serverManager = new ServerManager();
        if (cfg.isServerEnabled()) {
            try {
                serverManager.start(cfg.getPort());
            } catch (IOException e) {
                Log.error("GuiApp: HTTP server start failed: " + e.getMessage(), e);
                if (audioSource != null) {
                    try { audioSource.stop(); } catch (Exception ignored) {}
                    audioSource = null;
                }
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

    private void stopServiceQuietly() {
        if (audioSource != null) {
            try { audioSource.stop(); } catch (Exception ignored) {}
            audioSource = null;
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
            String src = describeSource(cfg.getAudioDevice());
            modes.add("SRC " + src + " → " + cfg.getTranscriptServerUrl());
        }
        if (cfg.isForwardToTranscript()) {
            modes.add("FORWARD → " + cfg.getTranscriptServerUrl());
        }
        sb.append(String.join(" | ", modes));
        serverInfoLabel.setText(sb.toString());
    }

    private String describeSource(String audioCfg) {
        if (audioCfg == null || audioCfg.isBlank()) return "MIC(default)";
        if (audioCfg.startsWith("process:"))  return "PROCESS(" + audioCfg.substring(8) + ")";
        if (audioCfg.startsWith("loopback:")) return "LOOPBACK";
        if (audioCfg.startsWith("mic:"))      return "MIC";
        return "MIC";
    }
}