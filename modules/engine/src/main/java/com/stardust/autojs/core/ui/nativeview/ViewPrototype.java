package com.stardust.autojs.core.ui.nativeview;

import android.annotation.SuppressLint;
import android.os.Build;
import android.os.Looper;
import androidx.core.view.ViewCompat;
import android.view.MotionEvent;
import android.view.View;
import android.widget.CompoundButton;

import com.stardust.autojs.core.eventloop.EventEmitter;
import com.stardust.autojs.core.looper.MainThreadCallback;
import com.stardust.autojs.core.ui.BaseEvent;
import com.stardust.autojs.core.ui.ViewExtras;
import com.stardust.autojs.core.ui.attribute.ViewAttributes;
import com.stardust.autojs.core.ui.inflater.util.Ids;
import com.stardust.autojs.core.ui.widget.JsLinearLayout;
import com.stardust.autojs.core.ui.widget.JsListView;
import com.stardust.autojs.rhino.debug.RhinoUiDebugPause;
import com.stardust.autojs.runtime.ScriptRuntime;

import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.Undefined;

import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public class ViewPrototype {

    private final EventEmitter mEventEmitter;
    private final View mView;
    private final Set<String> mRegisteredEvents = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final Scriptable mScope;
    private final ViewAttributes mViewAttributes;
    private final ScriptRuntime mRuntime;
    private Object mWidget;
    private java.lang.ref.WeakReference<CompoundButton> mObservedToggle;
    private boolean mLastChecked;

    public ViewPrototype(View view, ViewAttributes viewAttributes, Scriptable scope, ScriptRuntime runtime) {
        mView = view;
        mRuntime = runtime;
        mViewAttributes = viewAttributes;
        mEventEmitter = runtime.events.emitter();
        mScope = scope;
    }

    public ViewAttributes getViewAttributes() {
        return mViewAttributes;
    }

    public Object attr(String name) {
        if ("checked".equals(name)) {
            CompoundButton toggle = rowToggle();
            if (toggle != null) return Boolean.toString(toggle.isChecked());
        }
        ViewAttributes.Attribute attribute = mViewAttributes.get(name);
        if (attribute != null) {
            return attribute.get();
        }
        return Undefined.SCRIPTABLE_UNDEFINED;
    }

    public void attr(String name, Object value) {
        if ("checked".equals(name)) {
            CompoundButton toggle = rowToggle();
            if (toggle != null) {
                toggle.setChecked(Boolean.parseBoolean(org.mozilla.javascript.ScriptRuntime.toString(value)));
                return;
            }
        }
        ViewAttributes.Attribute attribute = mViewAttributes.get(name);
        if (attribute != null) {
            attribute.set(org.mozilla.javascript.ScriptRuntime.toString(value));
        }
    }

    public void setWidget(Object widget) {
        mWidget = widget;
    }

    public Object getWidget() {
        return mWidget;
    }

    public void click() {
        mView.performClick();
    }

    public void longClick() {
        mView.performLongClick();
    }

    public void click(Object listener) {
        on("click", listener);
    }

    public void longClick(Object listener) {
        on("long_click", listener);
    }

    public EventEmitter once(String eventName, Object listener) {
        registerEventIfNeeded(eventName);
        return mEventEmitter.once(eventName, listener);
    }

    public EventEmitter on(String eventName, Object listener) {
        registerEventIfNeeded(eventName);
        return mEventEmitter.on(eventName, listener);
    }

    public EventEmitter addListener(String eventName, Object listener) {
        registerEventIfNeeded(eventName);
        return mEventEmitter.addListener(eventName, listener);
    }

    private void registerEventIfNeeded(String eventName) {
        if (mRegisteredEvents.contains(eventName)) {
            return;
        }
        if (Looper.getMainLooper() == Looper.myLooper()) {
            if (registerEvent(eventName)) {
                mRegisteredEvents.add(eventName);
            }
        } else {
            mView.post(() -> {
                if (mRegisteredEvents.contains(eventName)) {
                    return;
                }
                if (registerEvent(eventName)) {
                    mRegisteredEvents.add(eventName);
                }
            });
        }

    }

    // Only an explicitly named script row containing one unlabelled direct
    // toggle can stand in for that control. Never search unrelated subtrees.
    CompoundButton rowToggle() {
        if (!(mView instanceof JsLinearLayout) || Ids.scriptIdName(mView.getId()) == null) return null;
        JsLinearLayout row = (JsLinearLayout) mView;
        CompoundButton candidate = null;
        for (int i = 0; i < row.getChildCount(); i++) {
            View child = row.getChildAt(i);
            if (!(child instanceof CompoundButton)) continue;
            if (candidate != null || child.getId() != View.NO_ID || child instanceof android.widget.RadioButton) {
                return null;
            }
            candidate = (CompoundButton) child;
        }
        return candidate;
    }

    void childCheckedStateChanged(CompoundButton child) {
        if (mObservedToggle == null || mObservedToggle.get() != child) return;
        boolean checked = child.isChecked();
        if (checked == mLastChecked) return;
        mLastChecked = checked;
        if (child == rowToggle() && listenerCount("check") > 0) {
            dispatch(() -> emit("check", checked, child));
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private boolean registerEvent(String eventName) {
        switch (eventName) {
            case "touch_down":
            case "touch_up":
            case "touch": {
                mView.setOnTouchListener((v, event) -> {
                    if (RhinoUiDebugPause.isPaused(mRuntime)) return true;
                    BaseEvent e = new BaseEvent(mScope, event, event.getClass());
                    dispatch(() -> {
                    //Log.d(LOG_TAG, "this = " + NativeView.this + ", emitter = " + mEventEmitter + ", view = " + mView);
                    if (event.getAction() == MotionEvent.ACTION_DOWN) {
                        emit("touch_down", e, v);
                    } else if (event.getAction() == MotionEvent.ACTION_UP) {
                        emit("touch_up", e, v);
                    } else if (event.getAction() == MotionEvent.ACTION_MOVE) {
                        emit("touch_move", e, v);
                    }
                    emit("touch", e, v);
                    });
                    return e.isConsumed();
                });
            }
            return true;
            case "click": {
                mView.setOnClickListener(v -> dispatch(() -> emit("click", v)));
            }
            return true;
            case "long_click": {
                mView.setOnLongClickListener(v -> {
                    if (RhinoUiDebugPause.isPaused(mRuntime)) return true;
                    BaseEvent e = new BaseEvent(mScope, new NativeView.LongClickEvent(v));
                    dispatch(() -> emit("long_click", e, v));
                    return e.isConsumed();
                });
            }
            return true;
            case "key": {
                mView.setOnKeyListener((v, keyCode, event) -> {
                    if (RhinoUiDebugPause.isPaused(mRuntime)) return true;
                    BaseEvent e = new BaseEvent(mScope, event, event.getClass());
                    dispatch(() -> {
                    if (event.getAction() == MotionEvent.ACTION_DOWN) {
                        emit("key_down", keyCode, e, v);
                    } else if (event.getAction() == MotionEvent.ACTION_UP) {
                        emit("key_up", keyCode, e, v);
                    }
                    emit("key", keyCode, e, v);
                    });
                    return e.isConsumed();
                });
            }
            return true;
            case "scroll_change": {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    mView.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) -> dispatch(() -> {
                        BaseEvent e = new BaseEvent(mScope, new NativeView.ScrollEvent(scrollX, scrollY, oldScrollX, oldScrollY));
                        emit("scroll_change", e, v);
                    }));
                    return true;
                }
            }
            break;
            case "check": {
                if (mView instanceof CompoundButton) {
                    ((CompoundButton) mView).setOnCheckedChangeListener((buttonView, isChecked) -> {
                        dispatch(() -> {
                            if (ViewExtras.get(buttonView).acceptListCheck(buttonView, isChecked)) {
                                emit("check", isChecked, buttonView);
                            }
                        });
                    });
                    return true;
                }
                CompoundButton child = rowToggle();
                if (child != null) {
                    mObservedToggle = new java.lang.ref.WeakReference<>(child);
                    mLastChecked = child.isChecked();
                }
                // Re-evaluate on subsequent registrations in case the row was rebuilt.
                return false;
            }
            case "item_click":
            case "item_long_click": {
                if (mView instanceof JsListView) {
                    ((JsListView) mView).setOnItemTouchListener(new JsListView.OnItemTouchListener() {
                        @Override
                        public void onItemClick(JsListView listView, View itemView, Object item, int pos) {
                            dispatch(() -> emit("item_click", item, pos, itemView, listView));
                        }

                        @Override
                        public boolean onItemLongClick(JsListView listView, View itemView, Object item, int pos) {
                            if (RhinoUiDebugPause.isPaused(mRuntime)) return true;
                            BaseEvent e = new BaseEvent(mScope, new NativeView.LongClickEvent(itemView));
                            dispatch(() -> emit("item_long_click", e, item, pos, itemView, listView));
                            return e.isConsumed();
                        }
                    });
                    return true;
                }
            }
            break;
        }
        return false;
    }

    public boolean emit(String eventName, Object... args) {
        return mEventEmitter.emit(eventName, args);
    }

    private void dispatch(Runnable callback) {
        if (RhinoUiDebugPause.isPaused(mRuntime)) return;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            MainThreadCallback.run(callback, mRuntime::exit);
        } else {
            callback.run();
        }
    }

    public String[] eventNames() {
        return mEventEmitter.eventNames();
    }

    public int listenerCount(String eventName) {
        return mEventEmitter.listenerCount(eventName);
    }

    public Object[] listeners(String eventName) {
        return mEventEmitter.listeners(eventName);
    }

    public EventEmitter prependListener(String eventName, Object listener) {
        registerEventIfNeeded(eventName);
        return mEventEmitter.prependListener(eventName, listener);
    }

    public EventEmitter prependOnceListener(String eventName, Object listener) {
        registerEventIfNeeded(eventName);
        return mEventEmitter.prependOnceListener(eventName, listener);
    }

    public EventEmitter removeAllListeners() {
        return mEventEmitter.removeAllListeners();
    }

    public EventEmitter removeAllListeners(String eventName) {
        return mEventEmitter.removeAllListeners(eventName);
    }

    public EventEmitter removeListener(String eventName, Object listener) {
        return mEventEmitter.removeListener(eventName, listener);
    }

    public EventEmitter setMaxListeners(int n) {
        return mEventEmitter.setMaxListeners(n);
    }

    public int getMaxListeners() {
        return mEventEmitter.getMaxListeners();
    }

    public static int defaultMaxListeners() {
        return EventEmitter.defaultMaxListeners();
    }

}
