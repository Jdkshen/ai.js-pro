package com.stardust.autojs.engine;

import android.os.Looper;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.Editable;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.SeekBar;

import org.json.JSONArray;

import java.util.HashMap;
import java.util.Map;

/** Per-engine subscriptions. All View access is confined to the main Looper. */
final class QuickJsStudioEvents {
    private final QuickJsHostBridge host;
    private final Map<Integer, Binding> bindings = new HashMap<>();
    private int sequence;

    QuickJsStudioEvents(QuickJsHostBridge host) { this.host = host; }

    private static void requireUi() {
        if (Looper.myLooper() != Looper.getMainLooper())
            throw new IllegalStateException("请在 ui.run 中绑定或释放组件事件");
    }

    int bind(View root, View view, String type, long callback) {
        requireUi();
        if (view == null || root == null || callback <= 0)
            throw new IllegalArgumentException("缺少组件控件、UI 根或事件回调");
        View ancestor = view;
        while (ancestor != root && ancestor.getParent() instanceof View) {
            ancestor = (View) ancestor.getParent();
        }
        if (ancestor != root) throw new IllegalArgumentException("控件不属于当前 QuickJS 界面");
        if (!("slider".equals(type) && view instanceof SeekBar)
                && !("input".equals(type) && view instanceof EditText))
            throw new IllegalArgumentException("组件事件控件类型不匹配：" + type);
        for (Binding current : bindings.values()) {
            if (current.view == view) throw new IllegalStateException("组件控件已注册值事件");
        }
        Binding b = new Binding(++sequence, view, callback);
        try {
            b.attach();
            bindings.put(b.token, b);
            return b.token;
        } catch (RuntimeException failure) {
            b.detach();
            throw failure;
        }
    }

    int mute(int token, boolean muted) {
        requireUi();
        Binding b = bindings.get(token);
        if (b == null) throw new IllegalStateException("组件值监听已释放");
        if (muted) ++b.version;
        b.muted = muted;
        return b.version;
    }

    void unbind(int token) {
        requireUi();
        Binding b = bindings.remove(token);
        if (b != null) b.detach();
    }

    void clear() {
        requireUi();
        for (Binding b : bindings.values()) {
            b.send("close", null);
            b.detach();
        }
        bindings.clear();
    }

    private final class Binding implements SeekBar.OnSeekBarChangeListener, TextWatcher {
        final int token;
        final View view;
        final long callback;
        int version;
        boolean muted;
        boolean tracking;

        Binding(int token, View view, long callback) {
            this.token = token;
            this.view = view;
            this.callback = callback;
        }

        void attach() {
            if (view instanceof SeekBar) {
                ((SeekBar) view).setOnSeekBarChangeListener(this);
                return;
            }
            EditText input = (EditText) view;
            input.addTextChangedListener(this);
            input.setOnEditorActionListener((v, action, event) -> {
                if ((action >= EditorInfo.IME_ACTION_GO && action <= EditorInfo.IME_ACTION_DONE)
                        || (action == EditorInfo.IME_NULL && event != null
                            && event.getAction() == KeyEvent.ACTION_DOWN
                            && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                            && (v.getInputType() & InputType.TYPE_TEXT_FLAG_MULTI_LINE) == 0)) {
                    send("ime", null);
                }
                return false; // keep normal IME navigation, newline and composition handling
            });
            input.setOnFocusChangeListener((v, focused) -> {
                if (!focused) send("blur", null);
            });
        }

        void detach() {
            muted = true;
            if (view instanceof SeekBar) {
                ((SeekBar) view).setOnSeekBarChangeListener(null);
                return;
            }
            EditText input = (EditText) view;
            input.removeTextChangedListener(this);
            input.setOnEditorActionListener(null);
            input.setOnFocusChangeListener(null);
        }

        void send(String kind, Object value) {
            if (muted && !"close".equals(kind)) return;
            // Capture primitives here, never pass a mutable Editable to the JS worker.
            host.postJsCallback(callback, new JSONArray().put(token).put(version)
                    .put(kind).put(value).put(tracking).toString());
        }

        @Override public void onStartTrackingTouch(SeekBar bar) {
            tracking = true;
            send("start", null);
        }
        @Override public void onProgressChanged(SeekBar bar, int value, boolean user) {
            if (user) send("progress", value);
        }
        @Override public void onStopTrackingTouch(SeekBar bar) {
            tracking = false;
            send("stop", null);
        }
        @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
        @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}
        @Override public void afterTextChanged(Editable value) {
            if (!muted) send("text", value.toString());
        }
    }
}
