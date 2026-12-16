package com.stardust.autojs.core.ui.dialog;

import android.content.Context;
import android.os.Looper;


import android.widget.EditText;

import com.afollestad.materialdialogs.DialogAction;
import com.afollestad.materialdialogs.GravityEnum;
import com.afollestad.materialdialogs.MaterialDialog;
import com.afollestad.materialdialogs.StackingBehavior;
import com.afollestad.materialdialogs.Theme;
import com.stardust.autojs.core.eventloop.EventEmitter;
import com.stardust.autojs.core.looper.Loopers;
import com.stardust.autojs.core.looper.MainThreadCallback;
import com.stardust.autojs.core.looper.Timer;
import com.stardust.autojs.runtime.ScriptRuntime;
import com.stardust.util.UiHandler;

/**
 * Created by Stardust on 2018/4/17.
 */

public class JsDialogBuilder extends MaterialDialog.Builder {

    private final EventEmitter mEmitter;
    private final UiHandler mUiHandler;
    private final Timer mTimer;
    private final Loopers mLoopers;
    private final ScriptRuntime mRuntime;
    private JsDialog mDialog;
    private volatile int mWaitId = -1;


    public JsDialogBuilder(Context context, ScriptRuntime runtime) {
        super(context);
        mRuntime = runtime;
        mTimer = runtime.timers.getTimerForCurrentThread();
        mLoopers = runtime.loopers;
        mEmitter = new EventEmitter(runtime.bridges);
        mUiHandler = runtime.uiHandler;
        setUpEvents();
    }

    private void setUpEvents() {
        showListener(dialog -> dispatch(() -> emit("show", dialog)));
        onAny((dialog, which) -> dispatch(() -> {
            switch (which) {
                case NEUTRAL:
                    emitAction("neutral", dialog);
                    break;
                case NEGATIVE:
                    emitAction("negative", dialog);
                    break;
                case POSITIVE:
                    EditText editText = dialog.getInputEditText();
                    if (editText != null) {
                        emit("input", editText.getText().toString());
                    }
                    emitAction("positive", dialog);
                    break;
            }
        }));
        dismissListener(dialog -> dispatch(() -> {
            mTimer.postDelayed(() -> mLoopers.doNotWaitWhenIdle(mWaitId), 0);
            emit("dismiss", dialog);
        }));
        cancelListener(dialog -> dispatch(() -> emit("cancel", dialog)));
    }

    private void emitAction(String action, MaterialDialog dialog) {
        emit(action, dialog);
        emit("any", action, dialog);
        emit("action", action, dialog);
    }

    private void dispatch(Runnable callback) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            MainThreadCallback.run(callback, mRuntime::exit);
        } else {
            callback.run();
        }
    }

    public void onShowCalled() {
        mTimer.postDelayed(() -> mWaitId = mLoopers.waitWhenIdle(), 0);
    }

    public JsDialog getDialog() {
        return mDialog;
    }

    public JsDialog buildDialog() {
        mDialog = new JsDialog(this, mEmitter, mUiHandler);
        return mDialog;
    }

    public JsDialogBuilder once(String eventName, Object listener) {
        mEmitter.once(eventName, listener);
        return this;
    }

    public JsDialogBuilder on(String eventName, Object listener) {
        mEmitter.on(eventName, listener);
        return this;
    }

    public JsDialogBuilder addListener(String eventName, Object listener) {
        mEmitter.addListener(eventName, listener);
        return this;
    }

    public boolean emit(String eventName, Object... args) {
        return mEmitter.emit(eventName, args);
    }

    public String[] eventNames() {
        return mEmitter.eventNames();
    }

    public int listenerCount(String eventName) {
        return mEmitter.listenerCount(eventName);
    }

    public Object[] listeners(String eventName) {
        return mEmitter.listeners(eventName);
    }

    public JsDialogBuilder prependListener(String eventName, Object listener) {
        mEmitter.prependListener(eventName, listener);
        return this;
    }

    public JsDialogBuilder prependOnceListener(String eventName, Object listener) {
        mEmitter.prependOnceListener(eventName, listener);
        return this;
    }

    public JsDialogBuilder removeAllListeners() {
        mEmitter.removeAllListeners();
        return this;
    }

    public JsDialogBuilder removeAllListeners(String eventName) {
        mEmitter.removeAllListeners(eventName);
        return this;
    }

    public JsDialogBuilder removeListener(String eventName, Object listener) {
        mEmitter.removeListener(eventName, listener);
        return this;
    }

    public JsDialogBuilder setMaxListeners(int n) {
        mEmitter.setMaxListeners(n);
        return this;
    }

    public int getMaxListeners() {
        return mEmitter.getMaxListeners();
    }

    public static int defaultMaxListeners() {
        return EventEmitter.defaultMaxListeners();
    }

}
