package com.stardust.autojs.rhino;

import android.os.Looper;

import androidx.annotation.Keep;

import com.stardust.autojs.engine.RhinoJavaScriptEngine;
import com.stardust.autojs.rhino.debug.RhinoUiDebugPause;
import com.stardust.autojs.runtime.ScriptRuntime;
import com.stardust.autojs.runtime.exception.ScriptInterruptedException;

import org.mozilla.javascript.Context;
import org.mozilla.javascript.ContextFactory;
import org.mozilla.javascript.Function;
import org.mozilla.javascript.JavaAdapter;
import org.mozilla.javascript.Scriptable;
import org.mozilla.javascript.ScriptableObject;

/** The UI-debug boundary for JS entered directly by Android or other Java code. */
@Keep
public final class RhinoJavaCallbacks {
    private static final Object UI_DEBUG_ENGINE = new Object();

    private RhinoJavaCallbacks() {}

    public static void associateUiDebugEngine(ScriptableObject scope, RhinoJavaScriptEngine engine) {
        scope.associateValue(UI_DEBUG_ENGINE, engine);
    }

    public static boolean isUiDebugContext() {
        Context context = Context.getCurrentContext();
        if (context == null) return false;
        RhinoJavaScriptEngine engine = RhinoJavaScriptEngine.Companion.getEngineOfContext(context);
        return isUiDebugEngine(engine);
    }

    private static boolean isUiDebugEngine(RhinoJavaScriptEngine engine) {
        return engine != null && getUiDebugEngine(engine.getScriptable()) == engine;
    }

    public static RhinoJavaScriptEngine getUiDebugEngine(Scriptable scope) {
        return (RhinoJavaScriptEngine) ScriptableObject.getTopScopeValue(scope, UI_DEBUG_ENGINE);
    }

    /**
     * A synchronous Java callback cannot report a result after returning. Only a Runnable
     * without live event arguments may be replayed after the current JS stack resumes.
     */
    public static boolean skipOrDefer(RhinoJavaScriptEngine engine, Runnable runnable) {
        if (!isUiDebugEngine(engine)) return false;
        if (engine.isStopRequested() || engine.isDestroyed()) return true;
        ScriptRuntime runtime = engine.getRuntime();
        return runnable == null ? RhinoUiDebugPause.isPaused(runtime)
                : RhinoUiDebugPause.deferCallback(runtime, runnable);
    }

    public static boolean withinScript() {
        Context context = Context.getCurrentContext();
        return context != null && org.mozilla.javascript.ScriptRuntime.hasTopCall(context);
    }

    public static boolean isStoppedAtJavaBoundary(RhinoJavaScriptEngine engine, boolean nested,
                                                   Throwable error) {
        return !nested && isUiDebugEngine(engine) && engine.isStopRequested()
                && ScriptInterruptedException.causedByInterrupted(error);
    }

    /** Entry called by Rhino's generated adapter methods in a UI debugging session. */
    public static Object callAdapter(ContextFactory factory, Scriptable self, Function function,
                                     Object[] args, long argumentMask, Class<?> returnType,
                                     boolean runnable) {
        RhinoJavaScriptEngine engine = getUiDebugEngine(self);
        if (engine == null || Looper.myLooper() != Looper.getMainLooper()) {
            return JavaAdapter.callMethod(factory, self, function, args, argumentMask);
        }
        if (skipOrDefer(engine, runnable
                ? () -> callAdapter(factory, self, function, args, argumentMask, returnType, true)
                : null)) return adapterDefault(returnType);

        boolean nested = withinScript();
        try {
            return JavaAdapter.callMethod(factory, self, function, args, argumentMask);
        } catch (RuntimeException error) {
            if (!isStoppedAtJavaBoundary(engine, nested, error)) throw error;
            return adapterDefault(returnType);
        }
    }

    private static Object adapterDefault(Class<?> type) {
        // The generated adapter converts the returned JS value to its Java signature.
        if (type == boolean.class) return false;
        if (type == char.class) return String.valueOf((char) 0);
        if (type.isPrimitive() && type != void.class) return 0;
        return null;
    }
}
