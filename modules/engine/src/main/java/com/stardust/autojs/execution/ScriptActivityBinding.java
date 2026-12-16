package com.stardust.autojs.execution;

import android.app.Activity;

import com.stardust.autojs.engine.QuickJsJavaScriptEngine;
import com.stardust.autojs.engine.ScriptEngine;
import com.stardust.autojs.engine.ScriptExecutionLifecycle;

/** Keep attachment and detachment symmetric across the Android and script threads. */
final class ScriptActivityBinding {
    private ScriptActivityBinding() {}

    static boolean canDispatch(ScriptEngine<?> engine, boolean resultReported) {
        if (resultReported || engine == null || engine.isDestroyed()) return false;
        // A worker may already have cancelled the engine while finish() is still
        // queued on main. Check the lifecycle at delivery, without entering JS.
        return !(engine instanceof ScriptEngine.AbstractScriptEngine)
                || ((ScriptEngine.AbstractScriptEngine<?>) engine).executionLifecycle().phase()
                == ScriptExecutionLifecycle.Phase.RUNNING;
    }

    static void attach(ScriptEngine<?> engine, Activity activity) {
        if (engine instanceof QuickJsJavaScriptEngine) {
            ((QuickJsJavaScriptEngine) engine).setHostActivity(activity);
        } else {
            engine.put("activity", activity);
        }
        engine.setTag("activity", activity);
    }

    static void release(ScriptEngine<?> engine) {
        // QuickJS uses a Java bridge for its Activity. put("activity", null) would
        // write a native global on Android's main thread and skip destroy() while
        // an outstanding timer still owns the runtime, stranding MCP in STOPPING.
        QuickJsJavaScriptEngine quick = engine instanceof QuickJsJavaScriptEngine
                ? (QuickJsJavaScriptEngine) engine : null;
        try {
            if (quick == null) engine.put("activity", null);
        } finally {
            try {
                engine.setTag("activity", null);
            } finally {
                try {
                    engine.destroy();
                } finally {
                    // uiClose() needs the host during destroy to distinguish an
                    // Activity from a WindowManager overlay.
                    if (quick != null) quick.setHostActivity(null);
                }
            }
        }
    }
}
