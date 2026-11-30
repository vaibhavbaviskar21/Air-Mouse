package org.jadoo.airmouse;

import android.content.Context;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputConnectionWrapper;
import android.view.inputmethod.TextAttribute;
import android.widget.EditText;

import java.util.function.BooleanSupplier;

final class LiveEditor extends EditText {
    private final Transport transport;
    private final BooleanSupplier ready;
    private final Runnable failed;
    private final Runnable pending = this::flush;
    private String committed = "";
    private boolean applyingLocally;
    private boolean closed;
    private int backspaces;
    private LiveConnection liveConnection;

    LiveEditor(Context context, Transport transport, BooleanSupplier ready, Runnable failed) {
        super(context);
        this.transport = transport;
        this.ready = ready;
        this.failed = failed;
        addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable text) { schedule(); }
        });
    }

    @Override public InputConnection onCreateInputConnection(EditorInfo attributes) {
        InputConnection connection = super.onCreateInputConnection(attributes);
        if (connection == null) return null;
        liveConnection = new LiveConnection(connection);
        return liveConnection;
    }

    @Override public boolean onKeyDown(int key, KeyEvent event) {
        if (key == KeyEvent.KEYCODE_DEL && emptyBackspaces(1, 0)) return true;
        return super.onKeyDown(key, event);
    }

    private boolean emptyBackspaces(int before, int after) {
        if (closed || before <= 0 || after != 0 || length() != 0) return false;
        // A deletion that just emptied the local editor must precede additional Backspace keys.
        flush();
        backspaces += Math.min(32, before);
        schedule();
        return true;
    }

    private void schedule() {
        if (closed || applyingLocally) return;
        removeCallbacks(pending);
        post(pending);
    }

    private void flush() {
        if (liveConnection != null && liveConnection.batchDepth > 0) return;
        flushCommitted();
    }

    private void flushCommitted() {
        if (closed || !ready.getAsBoolean()) return;
        Editable editor = getText();
        int composing = BaseInputConnection.getComposingSpanStart(editor);
        // Keep a word in the IME until it is committed, including when it is being corrected.
        if (composing >= 0 && composing < committed.length()) return;
        String next = editor.subSequence(0, composing < 0 ? editor.length() : composing).toString();
        if (backspaces == 0 && next.equals(committed)) return;
        if (transport.reviseText(committed, next, backspaces)) {
            committed = next;
            // Preserve nearby text for suggestions without filling the editor over time.
            if (composing < 0 && committed.length() >= 384 && getSelectionStart() == editor.length()
                    && getSelectionEnd() == editor.length()) {
                int drop = committed.offsetByCodePoints(0, Math.max(0, committed.codePointCount(0, committed.length()) - 128));
                committed = committed.substring(drop);
                applyingLocally = true;
                editor.delete(0, drop);
                applyingLocally = false;
            }
        } else {
            resetTo(committed);
            failed.run();
        }
        backspaces = 0;
    }

    void forgetHistory() {
        flush();
        clearHistory();
    }

    void clearHistory() {
        committed = "";
        backspaces = 0;
        resetTo("");
    }

    private void resetTo(String text) {
        applyingLocally = true;
        BaseInputConnection.removeComposingSpans(getText());
        setText(text);
        setSelection(length());
        applyingLocally = false;
    }

    void close(boolean finish) {
        if (finish) flushCommitted();
        closed = true;
        removeCallbacks(pending);
    }

    private final class LiveConnection extends InputConnectionWrapper {
        private int batchDepth;

        LiveConnection(InputConnection connection) { super(connection, false); }

        @Override public boolean beginBatchEdit() {
            boolean started = super.beginBatchEdit();
            if (started) batchDepth++;
            return started;
        }

        @Override public boolean endBatchEdit() {
            boolean ended = super.endBatchEdit();
            if (batchDepth > 0) batchDepth--;
            if (batchDepth == 0) schedule();
            return ended;
        }

        @Override public void closeConnection() {
            super.closeConnection();
            if (liveConnection == this) {
                liveConnection = null;
                schedule();
            }
        }

        @Override public boolean commitText(CharSequence text, int newCursorPosition) {
            boolean accepted = super.commitText(text, newCursorPosition);
            schedule();
            return accepted;
        }

        @Override public boolean commitText(CharSequence text, int newCursorPosition, TextAttribute attribute) {
            boolean accepted = super.commitText(text, newCursorPosition, attribute);
            schedule();
            return accepted;
        }

        @Override public boolean finishComposingText() {
            boolean finished = super.finishComposingText();
            schedule();
            return finished;
        }

        @Override public boolean deleteSurroundingText(int before, int after) {
            return emptyBackspaces(before, after) || super.deleteSurroundingText(before, after);
        }

        @Override public boolean deleteSurroundingTextInCodePoints(int before, int after) {
            return emptyBackspaces(before, after) || super.deleteSurroundingTextInCodePoints(before, after);
        }
    }
}
