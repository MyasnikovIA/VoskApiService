package ru.miacomsoft.api.vosk_api.gui;

import ru.miacomsoft.api.vosk_api.ChannelConfig;
import ru.miacomsoft.api.vosk_api.device.AudioDeviceEntry;

import javax.swing.*;
import javax.swing.border.TitledBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

/**
 * Карточка одного канала распознавания:
 *   • модель Vosk;
 *   • источник звука (фильтруемый комбобокс с вводом текста);
 *   • имя устройства для отправки на TranscriptServer;
 *   • галочка «Включён»;
 *   • кнопка удаления «✕».
 */
public final class ChannelCardPanel extends JPanel {

    private final JTextField modelPathField = new JTextField();
    private final JButton browseButton = new JButton("Обзор...");
    private final JLabel modelStatusLabel = new JLabel(" ");

    private final FilterableDeviceComboBox deviceCombo = new FilterableDeviceComboBox();
    private final JButton refreshButton = new JButton("↻");

    private final JTextField deviceNameField = new JTextField();
    private final JCheckBox enabledCheck = new JCheckBox("Включён");
    private final JButton removeButton = new JButton("✕");

    private final TitledBorder border;

    private Runnable onRemove;
    private Runnable refreshAction;

    public ChannelCardPanel(int index, ChannelConfig cfg, List<AudioDeviceEntry> allDevices) {
        this.border = new TitledBorder("Канал #" + index);
        setBorder(border);
        setLayout(new GridBagLayout());

        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(3, 4, 3, 4);
        c.anchor = GridBagConstraints.WEST;

        // ---- Строка 1: модель ----
        c.gridx = 0; c.gridy = 0; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        add(new JLabel("Модель Vosk:"), c);

        c.gridx = 1; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        add(modelPathField, c);

        c.gridx = 2; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        add(browseButton, c);

        // ---- Строка 2: статус модели ----
        c.gridx = 1; c.gridy = 1; c.gridwidth = 2; c.fill = GridBagConstraints.HORIZONTAL;
        modelStatusLabel.setFont(modelStatusLabel.getFont().deriveFont(Font.PLAIN, 11f));
        modelStatusLabel.setForeground(Color.GRAY);
        add(modelStatusLabel, c);

        // ---- Строка 3: источник звука ----
        c.gridx = 0; c.gridy = 2; c.gridwidth = 1; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        add(new JLabel("Источник звука:"), c);

        c.gridx = 1; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        add(deviceCombo, c);

        c.gridx = 2; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        refreshButton.setToolTipText("Обновить список источников");
        add(refreshButton, c);

        // ---- Строка 4: имя устройства + вкл + удалить ----
        c.gridx = 0; c.gridy = 3; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        add(new JLabel("Имя устройства:"), c);

        c.gridx = 1; c.weightx = 1; c.fill = GridBagConstraints.HORIZONTAL;
        deviceNameField.setToolTipText(
                "Под этим именем распознанный текст уходит на TranscriptServer");
        add(deviceNameField, c);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        right.add(enabledCheck);
        right.add(removeButton);

        c.gridx = 2; c.weightx = 0; c.fill = GridBagConstraints.NONE;
        add(right, c);

        // ---- Значения ----
        deviceCombo.setItems(allDevices, cfg.audioDevice);
        modelPathField.setText(cfg.modelPath);
        deviceNameField.setText(cfg.deviceName);
        enabledCheck.setSelected(cfg.enabled);

        updateModelInfo();

        // ---- Слушатели ----
        browseButton.addActionListener(e -> browseModel());
        modelPathField.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e)  { updateModelInfo(); }
            @Override public void removeUpdate(DocumentEvent e)  { updateModelInfo(); }
            @Override public void changedUpdate(DocumentEvent e) { updateModelInfo(); }
        });
        removeButton.addActionListener(e -> {
            if (onRemove != null) onRemove.run();
        });
        refreshButton.addActionListener(e -> {
            if (refreshAction != null) refreshAction.run();
        });
    }

    public void setOnRemove(Runnable action) {
        this.onRemove = action;
    }

    public void setOnRefresh(Runnable action) {
        this.refreshAction = action;
    }

    public JButton getRemoveButton() {
        return removeButton;
    }

    public void setIndex(int index) {
        border.setTitle("Канал #" + index);
        repaint();
    }

    public ChannelConfig toConfig() {
        return new ChannelConfig(
                modelPathField.getText().trim(),
                deviceCombo.getConfigString(),
                deviceNameField.getText().trim(),
                enabledCheck.isSelected());
    }

    public void refreshDevices(List<AudioDeviceEntry> allDevices) {
        String keep = deviceCombo.getConfigString();
        deviceCombo.setItems(allDevices, keep);
    }

    public void setFieldsEnabled(boolean enabled) {
        modelPathField.setEnabled(enabled);
        browseButton.setEnabled(enabled);
        deviceCombo.setEnabled(enabled);
        refreshButton.setEnabled(enabled);
        deviceNameField.setEnabled(enabled);
        enabledCheck.setEnabled(enabled);
        removeButton.setEnabled(enabled);
    }

    private void browseModel() {
        JFileChooser fc = new JFileChooser();
        fc.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
        fc.setDialogTitle("Выберите каталог модели Vosk");
        String current = modelPathField.getText().trim();
        if (!current.isEmpty()) {
            try {
                Path p = Paths.get(current);
                if (Files.exists(p)) fc.setCurrentDirectory(p.toFile());
            } catch (Exception ignored) {}
        }
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            modelPathField.setText(fc.getSelectedFile().getAbsolutePath());
        }
    }

    private void updateModelInfo() {
        String path = modelPathField.getText().trim();
        if (path.isEmpty()) {
            modelStatusLabel.setText("Путь не задан");
            modelStatusLabel.setForeground(new Color(180, 0, 0));
            return;
        }
        Path p;
        try {
            p = Paths.get(path);
        } catch (Exception e) {
            modelStatusLabel.setText("✗ Некорректный путь");
            modelStatusLabel.setForeground(new Color(180, 0, 0));
            return;
        }
        if (!Files.exists(p)) {
            modelStatusLabel.setText("✗ Каталог не существует");
            modelStatusLabel.setForeground(new Color(180, 0, 0));
            return;
        }
        if (!Files.isDirectory(p)) {
            modelStatusLabel.setText("✗ Это не каталог");
            modelStatusLabel.setForeground(new Color(180, 0, 0));
            return;
        }
        boolean looksLikeModel = Files.exists(p.resolve("am.conf"))
                || Files.exists(p.resolve("conf"))
                || Files.exists(p.resolve("graph"));
        if (!looksLikeModel) {
            modelStatusLabel.setText("⚠ Каталог существует, но не похож на модель Vosk");
            modelStatusLabel.setForeground(new Color(200, 120, 0));
            return;
        }
        modelStatusLabel.setText("✓ Модель найдена (будет загружена в отдельном экземпляре)");
        modelStatusLabel.setForeground(new Color(46, 125, 50));
    }
}