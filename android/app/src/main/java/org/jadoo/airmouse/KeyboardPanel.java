package org.jadoo.airmouse;

import android.app.AlertDialog;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.BooleanSupplier;

final class KeyboardPanel {
    private final Mono mono;
    private final Transport transport;
    private final TextView feedback;
    private final LiveEditor editor;
    private final Button[] modifiers = new Button[4];
    private int sticky;

    KeyboardPanel(Mono mono, Transport transport, BooleanSupplier ready) {
        this.mono = mono;
        this.transport = transport;
        feedback = mono.label("", 14, false);
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        feedback.setVisibility(View.GONE);
        editor = new LiveEditor(mono.context, transport, ready,
                () -> message("Windows is busy. Try typing that edit again."));
    }

    void addTo(LinearLayout content) {
        addEditor(content);
        mono.space(content, 12);
        content.addView(mono.label("Text goes to the active Windows app.", 13, false));
        mono.space(content, 8);
        content.addView(feedback);
        quickKeys(content);
        LinearLayout extra = mono.column();
        extra.setVisibility(View.GONE);
        mono.space(content, 8);
        Button more = mono.button("More controls", false,
                () -> extra.setVisibility(extra.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        content.addView(more);
        content.addView(extra);
        extraKeys(extra);
        section(extra, "Shortcuts");
        shortcuts(extra);
        section(extra, "Media");
        row(extra, shortcut("Mute", 0, 0xad), shortcut("Vol −", 0, 0xae), shortcut("Vol +", 0, 0xaf));
        row(extra, shortcut("Previous", 0, 0xb1), shortcut("Play / pause", 0, 0xb3), shortcut("Next", 0, 0xb0));
        section(extra, "Presentation");
        row(extra, shortcut("Start", 0, 0x74), shortcut("Back", 0, 0x21),
                shortcut("Forward", 0, 0x22), shortcut("End", 0, 0x1b));
    }

    private void addEditor(LinearLayout content) {
        editor.setHint("Type here…");
        editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_AUTO_CORRECT);
        editor.setFilters(new InputFilter[]{new InputFilter.LengthFilter(512)});
        editor.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        editor.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        editor.setMinLines(2);
        editor.setMaxLines(4);
        editor.setTextSize(24);
        editor.setGravity(Gravity.TOP | Gravity.START);
        editor.setTextColor(mono.text);
        editor.setHintTextColor(mono.muted);
        editor.setPadding(0, mono.dp(12), 0, mono.dp(8));
        editor.setBackground(null);
        content.addView(editor, new LinearLayout.LayoutParams(-1, -2));
        mono.divider(content);
    }

    void focus() {
        editor.requestFocus();
        editor.post(() -> {
            if (!editor.isAttachedToWindow() || !editor.hasFocus()) return;
            InputMethodManager ime = mono.context.getSystemService(InputMethodManager.class);
            ime.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT);
        });
    }

    void close() {
        editor.close(true);
        InputMethodManager ime = mono.context.getSystemService(InputMethodManager.class);
        ime.hideSoftInputFromWindow(editor.getWindowToken(), 0);
    }

    void detach() { editor.close(false); }

    void commandRejected() {
        editor.clearHistory();
        message("Windows did not apply an input command. Check the active Windows app.");
    }

    private void quickKeys(LinearLayout content) {
        String[] names = {"Ctrl", "Alt", "Shift", "Win"};
        for (int index = 0; index < names.length; index++) {
            int mask = 1 << index;
            modifiers[index] = mono.button(names[index], false, () -> {
                sticky ^= mask;
                refreshModifiers();
            });
        }
        row(content, modifiers[0], modifiers[1], modifiers[2], modifiers[3], key("Esc", 0x1b));
    }

    private void extraKeys(LinearLayout content) {
        row(content, key("Tab", 0x09), key("Enter", 0x0d), key("Delete", 0x2e));
        row(content, key("←", 0x25), key("↑", 0x26), key("↓", 0x28), key("→", 0x27));
        for (int first = 1; first <= 12; first += 4) {
            Button[] keys = new Button[4];
            for (int index = 0; index < keys.length; index++) {
                int ordinal = first + index;
                keys[index] = key("F" + ordinal, 0x6f + ordinal);
            }
            row(content, keys);
        }
    }

    private void shortcuts(LinearLayout content) {
        row(content, shortcut("Copy", 1, 'C'), shortcut("Paste", 1, 'V'), shortcut("Undo", 1, 'Z'));
        row(content, shortcut("Switch apps", 2, 0x09), shortcut("Desktop", 8, 'D'),
                mono.button("Lock", false, () -> new AlertDialog.Builder(mono.context)
                        .setMessage("Lock the connected Windows computer?")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Lock", (dialog, action) -> queue(KeyCommands.LOCK))
                        .show()));
    }

    private Button shortcut(String label, int mask, int code) {
        return mono.button(label, false, () -> queue(KeyCommands.CHORD, (byte) mask, (byte) code, (byte) (code >> 8)));
    }

    private Button key(String label, int code) {
        Button view = mono.button(label, false, () -> sendChord(code));
        switch (code) {
            case 0x25 -> view.setContentDescription("Left arrow");
            case 0x26 -> view.setContentDescription("Up arrow");
            case 0x27 -> view.setContentDescription("Right arrow");
            case 0x28 -> view.setContentDescription("Down arrow");
            default -> { }
        }
        view.setOnTouchListener(new View.OnTouchListener() {
            private boolean held;

            @Override public boolean onTouch(View button, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN -> {
                        button.setPressed(true);
                        if (sticky == 0) held = queue(KeyCommands.DOWN, (byte) code, (byte) (code >> 8));
                        else sendChord(code);
                    }
                    case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        button.setPressed(false);
                        if (held && !queue(KeyCommands.UP, (byte) code, (byte) (code >> 8))) transport.releaseKeys();
                        held = false;
                    }
                    default -> { }
                }
                return true;
            }
        });
        return view;
    }

    private void sendChord(int code) {
        if (queue(KeyCommands.CHORD, (byte) sticky, (byte) code, (byte) (code >> 8))) {
            sticky = 0;
            refreshModifiers();
        }
    }

    private void refreshModifiers() {
        for (int index = 0; index < modifiers.length; index++) {
            Button button = modifiers[index];
            if (button == null) continue;
            boolean selected = (sticky & (1 << index)) != 0;
            button.setSelected(selected);
            button.setTextColor(selected ? mono.background : mono.text);
            button.setBackground(mono.actionBackground(selected));
        }
    }

    private boolean queue(int operation, byte... bytes) {
        if (operation != KeyCommands.UP) editor.forgetHistory();
        boolean queued = transport.keyCommand(operation, bytes);
        if (!queued) message("Windows could not accept another command. Check the connection.");
        return queued;
    }

    void message(String text) {
        feedback.setText(text);
        feedback.setVisibility(View.VISIBLE);
    }

    private void section(LinearLayout content, String label) {
        mono.space(content, 16);
        content.addView(mono.label(label, 18, true));
    }

    private void row(LinearLayout content, Button... buttons) {
        mono.space(content, 8);
        LinearLayout row = mono.row();
        for (Button button : buttons) {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
            if (row.getChildCount() > 0) params.leftMargin = mono.dp(8);
            button.setPadding(mono.dp(4), mono.dp(8), mono.dp(4), mono.dp(8));
            row.addView(button, params);
        }
        content.addView(row);
    }
}
