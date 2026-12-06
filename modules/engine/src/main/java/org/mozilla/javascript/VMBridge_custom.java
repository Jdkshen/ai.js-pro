package org.mozilla.javascript;

import android.os.Build;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.RequiresApi;

import com.stardust.autojs.core.looper.MainThreadCallback;
import com.stardust.autojs.engine.RhinoJavaScriptEngine;
import com.stardust.autojs.rhino.RhinoJavaCallbacks;

// SPIKE(2026-10-05): 官方 Rhino 1.7.14.1 中 jdk15.VMBridge_jdk15 已更名为 jdk18.VMBridge_jdk18（钩子名 VMBridge_custom 不变）
import org.mozilla.javascript.jdk18.VMBridge_jdk18;

import java.lang.invoke.MethodHandles;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

public class VMBridge_custom extends VMBridge_jdk18 {

    private static final String LOG_TAG = "VMBridge_custom";

    public VMBridge_custom() throws SecurityException {
    }

    @Override
    protected Object newInterfaceProxy(Object proxyHelper, ContextFactory cf, InterfaceAdapter adapter, Object target, Scriptable topScope) {
        Context context = Context.getCurrentContext();
        InterfaceAdapterWrapper adapterWrapper = new InterfaceAdapterWrapper(adapter, context);
        RhinoJavaScriptEngine debugEngine = RhinoJavaCallbacks.getUiDebugEngine(topScope);
        RhinoJavaScriptEngine engine = debugEngine != null || context == null ? debugEngine
                : RhinoJavaScriptEngine.Companion.getEngineOfContext(context);
        // --- The following code is copied from super class --
        Constructor<?> c = (Constructor) proxyHelper;
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                String methodName = method.getName();
                if (methodName.equals("equals")) {
                    Object other = args[0];
                    return proxy == other;
                }

                if (methodName.equals("hashCode")) {
                    return target.hashCode();
                }

                if (methodName.equals("toString")) {
                    return "Proxy[" + target.toString() + "]";
                }
            }
            // A SAM callback implements the abstract method. Optional Java default methods
            // (such as Android's long-press haptic policy) must not invoke that callback again.
            if (Build.VERSION.SDK_INT >= 33 && method.isDefault()
                    && (target instanceof Callable
                    || (target instanceof Scriptable
                    && !ScriptableObject.hasProperty((Scriptable) target, method.getName())))) {
                return DefaultMethodApi33.invoke(proxy, method, args);
            }
            // Add thread check
            //Check if the current thread is ui thread
            if (Looper.myLooper() == Looper.getMainLooper()) {
                Runnable deferred = method.getDeclaringClass() == Runnable.class && method.getName().equals("run")
                        ? (Runnable) proxy : null;
                if (RhinoJavaCallbacks.skipOrDefer(engine, deferred)) return defaultValue(method.getReturnType());
                boolean nested = RhinoJavaCallbacks.withinScript();
                // If so, catch any exception of invoking
                // Because an exception on ui thread will cause the whole app to crash
                try {
                    Object result = adapterWrapper.invoke(cf, target, topScope, proxy, method, args);
                    return castReturnValue(method, result);
                } catch (ContinuationPending pending) {
                    return defaultValue(method.getReturnType());
                } catch (Exception e) {
                    if (RhinoJavaCallbacks.isStoppedAtJavaBoundary(engine, nested, e)) {
                        return defaultValue(method.getReturnType());
                    }
                    if (engine == null || engine.getRuntime() == null) throw e;
                    // task-134：裸 printStackTrace 在 release 里只进 stdout ⇒ 改 Log.w，保留异常链（不改控制流）。
                    android.util.Log.w("VMBridge_custom", "protected Object newInterfaceProxy(Objec failed", e);
                    // notify the script thread to exit
                    com.stardust.autojs.runtime.ScriptRuntime runtime = engine.getRuntime();
                    Log.d(LOG_TAG, "runtime = " + runtime);
                    // exit() throws again after stopping the engine; contain only that
                    // second throw at the UI boundary. Host defects still propagate.
                    MainThreadCallback.terminate(e, runtime::exit);
                    // even if we caught the exception, we must return a value to for the method call.
                    return defaultValue(method.getReturnType());
                }
            } else {
                return castReturnValue(method, adapterWrapper.invoke(cf, target, topScope, proxy, method, args));
            }
        };

        // --- The following code is copied from super class --
        try {
            Object proxy = c.newInstance(handler);
            return proxy;
        } catch (InvocationTargetException var10) {
            throw Context.throwAsScriptRuntimeEx(var10);
        } catch (IllegalAccessException var11) {
            // SPIKE(2026-10-05): 1.7.14.1 已移除 Kit.initCause，改用 Throwable 构造函数
            throw new IllegalStateException(var11);
        } catch (InstantiationException var12) {
            throw new IllegalStateException(var12);
        }
    }

    // cast the return value to boolean if needed.
    // if a javascript function that implements a java interface returns nothing,
    // it will be regarded as "false", like javascript behavior, instead of reporting error "undefined cannot be cast to boolean"
    protected Object castReturnValue(Method method, Object returnValue) {
        if (method.getReturnType().equals(Boolean.TYPE) || method.getReturnType().equals(Boolean.class)) {
            return ScriptRuntime.toBoolean(returnValue);
        }
        return returnValue;
    }

    protected Object defaultValue(Class<?> type) {
        if (type.equals(Boolean.TYPE) || type.equals(Boolean.class)) {
            return false;
        }
        if (type.equals(Integer.TYPE) || type.equals(Integer.class)) {
            return 0;
        }
        if (type.equals(Long.TYPE) || type.equals(Long.class)) {
            return 0L;
        }
        if (type.equals(Float.TYPE) || type.equals(Float.class)) {
            return 0F;
        }
        if (type.equals(Double.TYPE) || type.equals(Double.class)) {
            return 0.0;
        }
        if (type.equals(Byte.TYPE) || type.equals(Byte.class)) {
            return (byte) 0;
        }
        if (type.equals(Short.TYPE) || type.equals(Short.class)) {
            return (short) 0;
        }
        if (type.equals(Character.TYPE) || type.equals(Character.class)) {
            return (char) 0;
        }
        if (type.isAssignableFrom(CharSequence.class)) {
            return "";
        }
        return null;
    }

    @RequiresApi(33)
    private static final class DefaultMethodApi33 {
        static Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            Class<?> owner = method.getDeclaringClass();
            MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(owner, MethodHandles.lookup());
            return lookup.unreflectSpecial(method, owner).bindTo(proxy)
                    .invokeWithArguments(args == null ? Context.emptyArgs : args);
        }
    }

    private class InterfaceAdapterWrapper {

        private final InterfaceAdapter mInterfaceAdapter;
        private final Context mCallerContext;

        private InterfaceAdapterWrapper(InterfaceAdapter interfaceAdapter, Context callerContext) {
            mInterfaceAdapter = interfaceAdapter;
            mCallerContext = callerContext;
        }

        public Object invoke(ContextFactory cf, Object target, Scriptable topScope, Object thisObject, Method method, Object[] args) {
            ContextAction action = cx -> invokeImpl(cx, target, topScope, thisObject, method, args);
            return call(cf, action);
        }

        private Object call(ContextFactory cf, ContextAction action) {
            Context cx = Context.enter(null, cf);
            //TODO null check
            cx.setWrapFactory(mCallerContext.getWrapFactory());
            try {
                Object result = action.run(cx);
                // Timers and Java listeners can resolve promises. Drain after an external
                // callback returns, leaving nested calls in the current JavaScript turn.
                if (!ScriptRuntime.hasTopCall(cx)) cx.processMicrotasks();
                return result;
            } finally {
                Context.exit();
            }
        }


        public Object invokeImpl(Context cx, Object target, Scriptable topScope, Object thisObject, Method method, Object[] args) {
            cx.isContinuationsTopCall = true;
            return mInterfaceAdapter.invokeImpl(cx, target, topScope, thisObject, method, args);
        }
    }
}
