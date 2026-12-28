package com.stardust.autojs.core.ui;

import android.util.Log;
import android.view.View;
import android.widget.CheckBox;

import org.mozilla.javascript.Callable;
import org.mozilla.javascript.NativeObject;
import org.mozilla.javascript.ScriptableObject;

import com.stardust.autojs.R;
import com.stardust.autojs.core.ui.attribute.ViewAttributes;
import com.stardust.autojs.core.ui.attribute.ViewAttributesFactory;
import com.stardust.autojs.core.ui.inflater.ResourceParser;
import com.stardust.autojs.core.ui.nativeview.NativeView;
import com.stardust.autojs.runtime.ScriptRuntime;

import org.mozilla.javascript.Scriptable;

public class ViewExtras {

    private static final String LOG_TAG = "ViewExtras";
    private NativeView mNativeView;

    private ViewAttributes mViewAttributes;

    // Legacy chooser rows use checkable + checked and keep a separate selection
    // index. A recycled CheckBox must not fire that listener for a different row.
    public interface ChoiceListener {
        void onChange(CheckBox box, NativeObject item, boolean checked);
    }
    private ChoiceListener mChoiceListener;
    private NativeObject mChoiceItem;
    private boolean mBindingChoice;

    private static boolean writableChoice(NativeObject item) {
        return item != null && !item.isSealed() && item.has("checked", item)
                && (item.getAttributes("checked") & ScriptableObject.READONLY) == 0
                && !(item.getGetterOrSetter("checked", 0, false) instanceof Callable)
                && !(item.getGetterOrSetter("checked", 0, true) instanceof Callable)
                && item.get("checked", item) instanceof Boolean;
    }

    public void beginListChoice(NativeObject item, ChoiceListener listener) {
        mChoiceItem = null;
        mChoiceListener = null;
        if (!writableChoice(item) || !item.has("fileName", item) || !item.has("isDir", item)
                || !item.has("checkable", item)
                || item.getGetterOrSetter("checkable", 0, false) instanceof Callable) return;
        Object checkable = item.get("checkable", item);
        if (!(checkable instanceof Boolean)) return;
        mBindingChoice = true;
        if (Boolean.TRUE.equals(checkable)) {
            mChoiceItem = item;
            mChoiceListener = listener;
        }
    }

    public void endListChoice() {
        mBindingChoice = false;
    }

    public boolean acceptListCheck(android.widget.CompoundButton view, boolean checked) {
        if (mBindingChoice) return false;
        if (view instanceof CheckBox && mChoiceListener != null && writableChoice(mChoiceItem)) {
            mChoiceItem.put("checked", mChoiceItem, checked);
            mChoiceListener.onChange((CheckBox) view, mChoiceItem, checked);
        }
        return true;
    }

    public static ViewExtras get(View view) {
        ViewExtras extras;
        Object tag = view.getTag(R.id.view_tag_view_extras);
        // 热路径（每次取 extras/绘制回调都会走到）：不能打日志，logcat 洪泛会把整机拖卡。
        if (tag instanceof ViewExtras) {
            extras = (ViewExtras) tag;
        } else {
            extras = new ViewExtras();
            view.setTag(R.id.view_tag_view_extras, extras);
        }
        return extras;
    }


    public static ViewAttributes getViewAttributes(View view, ResourceParser parser) {
        ViewExtras extras = get(view);
        ViewAttributes attributes = extras.getViewAttributes();
        if (attributes == null) {
            attributes = ViewAttributesFactory.create(parser, view);
            extras.setViewAttributes(attributes);
        }
        return attributes;
    }


    public static NativeView getNativeView(Scriptable scope, View view, Class<?> staticType, ScriptRuntime runtime) {
        ViewExtras extras = get(view);
        NativeView nativeView = extras.getNativeView();
        if (nativeView == null) {
            nativeView = new NativeView(scope, view, staticType, runtime);
            extras.setNativeView(nativeView);
        }
        return nativeView;
    }

    public static NativeView getNativeView(View view) {
        ViewExtras extras = get(view);
        return extras.getNativeView();
    }

    public final NativeView getNativeView() {
        return mNativeView;
    }

    public final ViewAttributes getViewAttributes() {
        return mViewAttributes;
    }

    public final void setNativeView(NativeView nativeView) {
        mNativeView = nativeView;
    }

    public final void setViewAttributes(ViewAttributes viewAttributes) {
        mViewAttributes = viewAttributes;
    }
}
