package com.stardust.autojs.core.ui.nativeview;

import android.graphics.PorterDuff;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.CompoundButton;

import com.stardust.autojs.core.ui.JsViewHelper;
import com.stardust.autojs.core.ui.ViewExtras;
import com.stardust.autojs.core.ui.attribute.ViewAttributes;
import com.stardust.autojs.core.web.InjectableWebClient;
import com.stardust.autojs.rhino.ArrowFunctionSupport;
import com.stardust.autojs.rhino.NativeJavaObjectWithPrototype;

import org.mozilla.javascript.BaseFunction;

import com.stardust.autojs.rhino.ScriptFunctions;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.Function;
import org.mozilla.javascript.NativeJavaObject;
import org.mozilla.javascript.NativeObject;
import org.mozilla.javascript.ScriptRuntime;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.Undefined;
import org.mozilla.javascript.Wrapper;

public class NativeView extends NativeJavaObjectWithPrototype {

    private static final String LOG_TAG = "NativeView";

    private static final String SET_WEB_VIEW_CLIENT = "setWebViewClient";

    public static class ScrollEvent {
        public int scrollX;
        public int scrollY;
        public int oldScrollX;
        public int oldScrollY;

        public ScrollEvent(int scrollX, int scrollY, int oldScrollX, int oldScrollY) {
            this.scrollX = scrollX;
            this.scrollY = scrollY;
            this.oldScrollX = oldScrollX;
            this.oldScrollY = oldScrollY;
        }
    }

    public static class LongClickEvent {
        public final View view;

        public LongClickEvent(View view) {
            this.view = view;
        }
    }


    private final ViewAttributes mViewAttributes;
    private final View mView;
    private final ViewPrototype mViewPrototype;
    private final com.stardust.autojs.runtime.api.Floaty mFloaty;
    /** 已做过"箭头参数适配"的方法对象缓存（按成员名）。 */
    private final java.util.HashMap<String, Object> mAdaptedMembers = new java.util.HashMap<>();

    public NativeView(Scriptable scope, View view, Class<?> staticType, com.stardust.autojs.runtime.ScriptRuntime runtime) {
        super(scope, view, staticType);
        mViewAttributes = ViewExtras.getViewAttributes(view, runtime.ui.getResourceParser());
        mView = view;
        mFloaty = runtime.floaty;
        mViewPrototype = new ViewPrototype(mView, mViewAttributes, scope, runtime);
        prototype = new NativeJavaObjectWithPrototype(scope, mViewPrototype, mViewPrototype.getClass());
        prototype.setPrototype(new NativeObject());
    }

    @Override
    public boolean has(String name, Scriptable start) {
        if (mViewAttributes.contains(name)) {
            return true;
        }
        return super.has(name, start) || (isCheckMember(name) && mViewPrototype.rowToggle() != null);
    }

    private static boolean isCheckMember(String name) {
        return "checked".equals(name) || "isChecked".equals(name) || "setChecked".equals(name);
    }

    /** Compatibility for older layouts that put the switch id on its row. */
    private Object rowCheckMember(String name, CompoundButton toggle) {
        if ("checked".equals(name)) return toggle.isChecked();
        return mAdaptedMembers.computeIfAbsent(name, key ->
                new BaseFunction(getParentScope(), ScriptFunctions.functionPrototype(getParentScope())) {
                    @Override
                    public Object call(Context cx, Scriptable scope, Scriptable self, Object[] args) {
                        CompoundButton current = mViewPrototype.rowToggle();
                        if (current == null) throw ScriptRuntime.typeError("没有唯一的匿名开关");
                        if ("isChecked".equals(key)) return current.isChecked();
                        if (args.length != 1) throw ScriptRuntime.typeError("setChecked 需要一个布尔值");
                        current.setChecked((Boolean) Context.jsToJava(args[0], Boolean.TYPE));
                        return Undefined.instance;
                    }
                });
    }

    @Override
    public void put(String name, Scriptable start, Object value) {
        if ("checked".equals(name) && !super.has(name, start)) {
            CompoundButton toggle = mViewPrototype.rowToggle();
            if (toggle != null && JsViewHelper.findViewByStringId(mView, name) == null) {
                toggle.setChecked((Boolean) Context.jsToJava(value, Boolean.TYPE));
                return;
            }
        }
        super.put(name, start, value);
    }

    public void childCheckedStateChanged(CompoundButton child) {
        mViewPrototype.childCheckedStateChanged(child);
    }

    @Override
    public Object get(String name, Scriptable start) {
        if (mView instanceof WebView && SET_WEB_VIEW_CLIENT.equals(name)) {
            Object member = super.has(name, start) ? super.get(name, start) : Scriptable.NOT_FOUND;
            if (member instanceof Function) {
                return new SetWebViewClientFunction((Function) member, (WebView) mView);
            }
            return member;
        }
        if (super.has(name, start)) {
            Object member = super.get(name, start);
            if ("setBackground".equals(name) && member instanceof Function) {
                return mAdaptedMembers.computeIfAbsent(name, key -> new BackgroundSetter((Function) member));
            }
            if (member instanceof Function && (name.contains("Listener")
                    || name.equals("post") || name.equals("postDelayed")
                    || name.equals("postOnAnimation") || name.equals("postOnAnimationDelayed")
                    || name.equals("removeCallbacks"))) {
                // 箭头函数无法被 Rhino fork 转成 Java interface（见 ArrowFunctionSupport）：
                // 包一层把箭头参数适配成 NativeFunction，缓存到本 view。
                Object cached = mAdaptedMembers.get(name);
                if (cached == null) {
                    cached = new AdaptedFunction((Function) member);
                    mAdaptedMembers.put(name, cached);
                }
                return cached;
            }
            return member;
        } else {
            View view = JsViewHelper.findViewByStringId(mView, name);
            if (view != null) {
                return view;
            }
            if (isCheckMember(name)) {
                CompoundButton toggle = mViewPrototype.rowToggle();
                if (toggle != null) return rowCheckMember(name, toggle);
            }
        }
        return Scriptable.NOT_FOUND;
    }

    /**
     * `webView.setWebViewClient(client)` 的包装：如果 client 是本引擎的 {@link InjectableWebClient}，
     * 则趁 loadUrl / loadData 之前把页面桥（页面里的 `rhino`）与 WebView 设置提前应用。
     * <p>
     * 现代 Chromium WebView 只在「文档开始」时注入 addJavascriptInterface 注册的对象，
     * 而历史上这个桥是在 onPageFinished 才注册的，于是页面里 `window.rhino` 一直是 undefined、
     * 页面回调脚本的能力失效（AI.js Pro 经典写法就是「先 setWebViewClient 再 loadUrl」）。
     */
    public static class SetWebViewClientFunction extends BaseFunction {

        private static final long serialVersionUID = 1L;

        private final Function mOriginal;
        private final WebView mWebView;

        SetWebViewClientFunction(Function original, WebView webView) {
            // task-52：包装器必须带 scope 与 Function.prototype（否则 webView.setWebViewClient.apply(...) 找不到 apply）。
            super(original.getParentScope(), ScriptFunctions.functionPrototype(original.getParentScope()));
            mOriginal = original;
            mWebView = webView;
        }

        @Override
        public Object call(Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
            Object client = args.length > 0 ? args[0] : null;
            // 脚本传进来的是 NativeJavaObject 包装，得先解包才能 instanceof 判断
            if (client instanceof NativeJavaObject) {
                client = ((NativeJavaObject) client).unwrap();
            }
            if (client instanceof InjectableWebClient) {
                ((InjectableWebClient) client).attach(mWebView);
            }
            return mOriginal.call(cx, scope, thisObj, args);
        }

        @Override
        public String getFunctionName() {
            return SET_WEB_VIEW_CLIENT;
        }
    }

    /**
     * 方法对象的转发包装：调用时把箭头函数参数适配成 NativeFunction，
     * 使其能被 Rhino fork 的 interface 转换接受（见 {@link ArrowFunctionSupport}）。
     */
    private static class AdaptedFunction extends BaseFunction {

        private static final long serialVersionUID = 1L;

        private final Function mOriginal;

        AdaptedFunction(Function original) {
            mOriginal = original;
            setParentScope(original.getParentScope());
            setPrototype(original.getPrototype());
        }

        @Override
        public Object call(Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
            return mOriginal.call(cx, scope, thisObj,
                    ArrowFunctionSupport.adaptArguments(cx, thisObj != null ? thisObj : scope, args));
        }

        @Override
        public Scriptable construct(Context cx, Scriptable scope, Object[] args) {
            return mOriginal.construct(cx, scope,
                    ArrowFunctionSupport.adaptArguments(cx, scope, args));
        }
    }

    /** Never pass a Rhino function or wrapper across the Android UI queue. */
    private static final class BackgroundSetter extends BaseFunction {
        private final Function original;

        BackgroundSetter(Function original) {
            super(original.getParentScope(), ScriptFunctions.functionPrototype(original.getParentScope()));
            this.original = original;
        }

        @Override
        public Object call(Context cx, Scriptable scope, Scriptable thisObj, Object[] args) {
            if (thisObj instanceof NativeView && args.length == 1) {
                NativeView target = (NativeView) thisObj;
                Object value = args[0] instanceof Wrapper ? ((Wrapper) args[0]).unwrap() : args[0];
                if ((value == null || value instanceof Drawable) &&
                        target.mFloaty.postWindowBackground(target.mView, (Drawable) value)) {
                    return Undefined.instance;
                }
            }
            return original.call(cx, scope, thisObj, args);
        }
    }

    public ViewPrototype getViewPrototype() {
        return mViewPrototype;
    }

    @Override
    public View unwrap() {
        return mView;
    }

}
