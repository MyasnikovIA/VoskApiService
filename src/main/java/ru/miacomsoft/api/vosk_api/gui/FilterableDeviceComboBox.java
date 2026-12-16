package ru.miacomsoft.api.vosk_api.gui;

import ru.miacomsoft.api.vosk_api.device.AudioDeviceEntry;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;

/**
 * Поле со списком аудиоустройств, поддерживающее фильтрацию по вводу.
 *
 * Реализовано как композит: JTextField + кнопка "▼" + JPopupMenu с JList.
 * (Не JComboBox — чтобы избежать IllegalStateException
 *  "Attempt to mutate in notification" при изменении модели из DocumentListener.)
 *
 * Поведение:
 *   • клик по ▼ / стрелка вниз при закрытом popup — показывается ВЕСЬ список
 *     (если в поле — displayLabel выбранного элемента);
 *   • если пользователь начал печатать — список фильтруется по введённому тексту;
 *   • пустое поле — показывается весь список;
 *   • можно выбрать элемент мышью, либо стрелками ↑/↓ + Enter;
 *   • Esc — закрыть popup;
 *   • если пользователь оставил произвольный текст — getConfigString()
 *     вернёт "mic:<текст>";
 *   • готовые config-строки ("mic:...", "loopback:...", "process:...")
 *     возвращаются как есть.
 */
public final class FilterableDeviceComboBox extends JPanel {

    private final JTextField textField = new JTextField();
    private final JButton dropButton = new JButton("▼");
    private final JPopupMenu popup = new JPopupMenu();
    private final DefaultListModel<AudioDeviceEntry> listModel = new DefaultListModel<>();
    private final JList<AudioDeviceEntry> list = new JList<>(listModel);

    private final List<AudioDeviceEntry> allItems = new ArrayList<>();

    /** Текущий выбранный элемент (null = пользователь ввёл что-то своё). */
    private AudioDeviceEntry selected;

    /** Флаг: сейчас мы сами меняем текст поля — не реагировать на document-события. */
    private boolean updating = false;

    public FilterableDeviceComboBox() {
        setLayout(new BorderLayout());
        setOpaque(false);

        textField.setToolTipText("Введите текст для фильтрации списка источников звука");
        add(textField, BorderLayout.CENTER);

        dropButton.setFocusable(false);
        dropButton.setMargin(new Insets(2, 6, 2, 6));
        add(dropButton, BorderLayout.EAST);

        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setCellRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(
                    JList<?> l, Object value, int index,
                    boolean isSelected, boolean cellHasFocus) {
                super.getListCellRendererComponent(l, value, index, isSelected, cellHasFocus);
                if (value instanceof AudioDeviceEntry) {
                    setText(((AudioDeviceEntry) value).displayLabel());
                }
                return this;
            }
        });

        JScrollPane sp = new JScrollPane(list);
        sp.setBorder(BorderFactory.createLineBorder(Color.GRAY));
        popup.setLayout(new BorderLayout());
        popup.add(sp, BorderLayout.CENTER);

        textField.getDocument().addDocumentListener(new DocumentListener() {
            @Override public void insertUpdate(DocumentEvent e)  { onTextChanged(); }
            @Override public void removeUpdate(DocumentEvent e)  { onTextChanged(); }
            @Override public void changedUpdate(DocumentEvent e) { onTextChanged(); }
        });

        dropButton.addActionListener(e -> {
            textField.requestFocusInWindow();
            showPopup();
        });

        textField.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                int code = e.getKeyCode();
                if (code == KeyEvent.VK_DOWN) {
                    if (!popup.isVisible()) {
                        showPopup();
                    }
                    if (!listModel.isEmpty()) {
                        int idx = Math.min(list.getSelectedIndex() + 1, listModel.size() - 1);
                        list.setSelectedIndex(idx);
                        list.ensureIndexIsVisible(idx);
                    }
                    e.consume();
                } else if (code == KeyEvent.VK_UP) {
                    if (!listModel.isEmpty()) {
                        int idx = Math.max(list.getSelectedIndex() - 1, 0);
                        list.setSelectedIndex(idx);
                        list.ensureIndexIsVisible(idx);
                    }
                    e.consume();
                } else if (code == KeyEvent.VK_ENTER) {
                    if (popup.isVisible()) {
                        AudioDeviceEntry sel = list.getSelectedValue();
                        if (sel != null) {
                            choose(sel);
                        }
                        popup.setVisible(false);
                        e.consume();
                    }
                } else if (code == KeyEvent.VK_ESCAPE) {
                    if (popup.isVisible()) {
                        popup.setVisible(false);
                        e.consume();
                    }
                }
            }
        });

        list.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                AudioDeviceEntry sel = list.getSelectedValue();
                if (sel != null) {
                    choose(sel);
                    popup.setVisible(false);
                    textField.requestFocusInWindow();
                }
            }
        });
    }

    // ------------------------------------------------------------
    //  Публичный API
    // ------------------------------------------------------------

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        textField.setEnabled(enabled);
        dropButton.setEnabled(enabled);
    }

    /** Заменить полный список элементов, сохранив текущее значение. */
    public void setItems(List<AudioDeviceEntry> items, String preserveConfig) {
        String keep = preserveConfig != null ? preserveConfig : getConfigString();
        allItems.clear();
        if (items != null) {
            allItems.addAll(items);
        }
        // Сбрасываем отфильтрованную модель — при следующем открытии она
        // будет построена заново.
        listModel.clear();
        setConfigString(keep);
    }

    /** Установить значение из config.json (программно). */
    public void setConfigString(String cfg) {
        String v = cfg == null ? "" : cfg.trim();

        AudioDeviceEntry match = null;
        for (AudioDeviceEntry e : allItems) {
            if (e.toConfigString().equals(v)) {
                match = e;
                break;
            }
        }
        if (match == null && v.isEmpty()) {
            for (AudioDeviceEntry e : allItems) {
                if (e.toConfigString().isEmpty()) {
                    match = e;
                    break;
                }
            }
        }
        if (match == null && !v.isEmpty()) {
            AudioDeviceEntry dummy = AudioDeviceEntry.fromConfigString(
                    v, v + " (не найдено)");
            allItems.add(dummy);
            match = dummy;
        }

        selected = match;
        updating = true;
        try {
            if (match != null) {
                textField.setText(match.displayLabel());
            } else {
                textField.setText(v);
            }
        } finally {
            updating = false;
        }
        listModel.clear();
    }

    /** Получить строку для config.json с учётом введённого текста. */
    public String getConfigString() {
        String raw = textField.getText() == null ? "" : textField.getText().trim();
        if (raw.isEmpty()) return "";

        if (selected != null && selected.displayLabel().equals(raw)) {
            return selected.toConfigString();
        }

        for (AudioDeviceEntry e : allItems) {
            if (e.displayLabel().equals(raw)
                    || e.name.equals(raw)
                    || e.toConfigString().equals(raw)) {
                return e.toConfigString();
            }
        }

        if (raw.startsWith("mic:")
                || raw.startsWith("loopback:")
                || raw.startsWith("process:")) {
            return raw;
        }

        return "mic:" + raw;
    }

    // ------------------------------------------------------------
    //  Внутреннее
    // ------------------------------------------------------------

    private void choose(AudioDeviceEntry e) {
        selected = e;
        updating = true;
        try {
            textField.setText(e.displayLabel());
        } finally {
            updating = false;
        }
        list.setSelectedValue(e, true);
    }

    private void onTextChanged() {
        if (updating) return;
        selected = null;
        final String text = textField.getText();

        SwingUtilities.invokeLater(() -> {
            rebuildFilteredModel(text);
            if (textField.hasFocus() && !listModel.isEmpty()) {
                if (!popup.isVisible()) {
                    updatePopupSize();
                    popup.show(textField, 0, textField.getHeight());
                } else {
                    updatePopupSize();
                }
            } else if (listModel.isEmpty()) {
                popup.setVisible(false);
            }
        });
    }

    private void rebuildFilteredModel(String text) {
        String query = text == null ? "" : text.trim().toLowerCase();
        listModel.clear();
        for (AudioDeviceEntry e : allItems) {
            if (query.isEmpty()
                    || e.displayLabel().toLowerCase().contains(query)
                    || e.name.toLowerCase().contains(query)
                    || e.toConfigString().toLowerCase().contains(query)) {
                listModel.addElement(e);
            }
        }
        if (!listModel.isEmpty()) {
            list.setSelectedIndex(0);
        }
    }

    /**
     * Показать popup.
     *
     * Если в поле — displayLabel выбранного элемента (пользователь не печатал),
     * показываем ВЕСЬ список и выделяем текущий selected.
     * Если пользователь печатал — фильтруем по введённому тексту.
     */
    private void showPopup() {
        String raw = textField.getText() == null ? "" : textField.getText().trim();

        boolean isSelectedLabel = selected != null
                && selected.displayLabel().equals(raw);

        String query = isSelectedLabel ? "" : raw;

        rebuildFilteredModel(query);

        if (listModel.isEmpty()) {
            return;
        }

        if (selected != null) {
            list.setSelectedValue(selected, true);
            int idx = list.getSelectedIndex();
            if (idx >= 0) list.ensureIndexIsVisible(idx);
        }

        updatePopupSize();
        popup.show(textField, 0, textField.getHeight());
    }

    private void updatePopupSize() {
        int w = Math.max(textField.getWidth() + dropButton.getWidth(), 320);
        int h = Math.min(Math.max(listModel.size(), 1) * 22 + 16, 340);
        popup.setPopupSize(w, h);
    }
}