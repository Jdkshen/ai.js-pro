package com.stardust.autojs.engine;

import android.util.Log;
import android.os.Process;

import com.stardust.autojs.core.looper.LooperHelper;
import com.stardust.autojs.overlay.OverlayRegistry;
import com.stardust.autojs.runtime.ScriptRuntime;
import com.stardust.autojs.script.JavaScriptSource;
import com.stardust.autojs.script.QuickJsBytecodeSource;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * QuickJS-backed engine for opt-in scripts. Rhino remains the compatibility
 * engine and continues to own the complete legacy AI.js Pro API surface.
 */
public class QuickJsJavaScriptEngine extends JavaScriptEngine {

    private static final String TAG = "QuickJsEngine";
    private static final long DEFAULT_MEMORY_LIMIT = 64L * 1024L * 1024L;
    private static final long DEFAULT_STACK_LIMIT = 2L * 1024L * 1024L;

    private final Map<String, Object> mPendingGlobals = new LinkedHashMap<>();
    private final java.util.concurrent.atomic.AtomicBoolean mNativeDestroyStarted =
            new java.util.concurrent.atomic.AtomicBoolean();
    private volatile long mNativeHandle;
    private volatile Thread mThread;
    private volatile QuickJsHostBridge mHostBridge;
    /** `"ui"` 模式（跑在 ScriptExecuteActivity 里）注入的宿主 Activity；普通脚本为 null。 */
    private volatile android.app.Activity mHostActivity;
    private int mOriginalThreadPriority = Process.THREAD_PRIORITY_DEFAULT;
    private boolean mPriorityRaised;
    /** forceStop() 过：用于把 native 的通用“interrupted”异常识刷为正常停止。 */
    private volatile boolean mInterruptRequested;

    @Override
    public synchronized void put(String name, Object value) {
        if (mNativeDestroyStarted.get()) throw new IllegalStateException("QuickJS engine is closing");
        if (!isSupportedGlobal(value)) {
            Log.d(TAG, "Ignoring non-primitive global for QuickJS: " + name);
            return;
        }
        if (mNativeHandle == 0) {
            mPendingGlobals.put(name, value);
        } else {
            QuickJsNativeBridge.setGlobal(mNativeHandle, name, value);
        }
    }

    @Override
    public void init() {
        if (executionLifecycle().stopRequested() || mNativeDestroyStarted.get()) {
            throw new com.stardust.autojs.runtime.exception.ScriptInterruptedException();
        }
        mThread = Thread.currentThread();
        try {
            mOriginalThreadPriority = Process.getThreadPriority(Process.myTid());
            Process.setThreadPriority(Process.THREAD_PRIORITY_DISPLAY);
            mPriorityRaised = true;
        } catch (Throwable error) {
            Log.w(TAG, "Cannot raise QuickJS thread priority", error);
        }
        LooperHelper.prepare();

        ScriptRuntime runtime = getRuntime();
        runtime.init();
        QuickJsHostBridge hostBridge = new QuickJsHostBridge(runtime);
        hostBridge.setOwnerEngineId(getId());
        boolean accepted;
        synchronized (this) {
            accepted = !mNativeDestroyStarted.get();
            if (accepted) mHostBridge = hostBridge;
        }
        if (!accepted) {
            hostBridge.close();
            throw new com.stardust.autojs.runtime.exception.ScriptInterruptedException();
        }
        long handle = QuickJsNativeBridge.create(
                hostBridge,
                DEFAULT_MEMORY_LIMIT,
                DEFAULT_STACK_LIMIT
        );
        if (handle == 0) {
            throw new QuickJsException("Unable to create QuickJS runtime");
        }
        synchronized (this) {
            if (mNativeDestroyStarted.get()) {
                QuickJsNativeBridge.destroy(handle);
                throw new com.stardust.autojs.runtime.exception.ScriptInterruptedException();
            }
            hostBridge.attachEngine(handle);
            // task-90：注册要用**有效**的引擎 id —— 构造期 getId() 可能还是 0（id 由 ScriptEngineManager 后分配），
            // 那时 setOwnerEngineId 会跳过注册（只登记 >0），于是 JS 侧 forEngine(id)/兜底都拿不到 bridge。
            hostBridge.setOwnerEngineId(getId());
            hostBridge.setUiHostActivity(mHostActivity);
            mNativeHandle = handle;
            for (Map.Entry<String, Object> entry : mPendingGlobals.entrySet()) {
                QuickJsNativeBridge.setGlobal(handle, entry.getKey(), entry.getValue());
            }
            mPendingGlobals.clear();
        }
    }

    /**
     * task-90：引擎 id 是 `ScriptEngineManager` **后分配**的（`ScriptEngineManager.java:115 engine.setId(id)`），
     * 而 bridge 注册需要有效 id（`QuickJsHostBridge.setOwnerEngineId` 只登记 >0）⇒ 这里在 id 落定后**补登记**。
     */
    @Override
    public void setId(int id) {
        super.setId(id);
        QuickJsHostBridge bridge = mHostBridge;
        if (bridge != null && id > 0) {
            bridge.setOwnerEngineId(id);
            android.util.Log.i("QuickJsEngine", "quickjs bridge registered for engine id=" + id);
        }
    }

    @Override
    protected Object doExecution(JavaScriptSource scriptSource) {
        long handle = mNativeHandle;
        if (handle == 0) {
            throw new IllegalStateException("QuickJS engine has not been initialized");
        }
        if (mInterruptRequested || executionLifecycle().stopRequested()) {
            throw new com.stardust.autojs.runtime.exception.ScriptInterruptedException();
        }
        try {
            // 打包加密等级 ≥ 2 的产物是 QuickJS 字节码（没有源码文本），走执行字节码。
            if (scriptSource instanceof QuickJsBytecodeSource) {
                return QuickJsNativeBridge.evaluateBytecode(handle,
                        ((QuickJsBytecodeSource) scriptSource).getBytecode(),
                        scriptSource.toString());
            }
            // QuickJS 没有 E4X：AI.js Pro 那套 ui.layout(<xml>) 写法在它这里是语法错
            // （unexpected token in expression: '<'）。交给引擎之前先把 XML 字面量包成
            // 模板字符串 —— 改写保留换行，所以行号、报错位置都不变。
            return QuickJsNativeBridge.evaluate(handle,
                    XmlLiteralPreprocessor.apply(scriptSource.getScript()),
                    scriptSource.toString());
        } catch (QuickJsException error) {            // 主动停止 / 超时会中断 JS 执行，native 侧抛的是通用 QuickJsException，
            // 这里换成引擎统一的 ScriptInterruptedException，让上层（MCP / 历史记录）
            // 能把“正常停止”和“真出错”区分开。
            if (mInterruptRequested || isInterruptMessage(error.getMessage())) {
                throw new com.stardust.autojs.runtime.exception.ScriptInterruptedException(error);
            }
            throw EngineSyntaxHint.decorateQuickJs(error);
        }
    }

    private static boolean isInterruptMessage(String message) {
        return message != null && message.contains("interrupted");
    }

    @Override
    public void forceStop() {
        executionLifecycle().requestStop();
        executionLifecycle().cancelling();
        mInterruptRequested = true;
        try {
            interruptScript();
        } finally {
            // A UI script may already have returned from evaluate(). In that
            // case interrupting QuickJS cannot produce another listener callback.
            // Finish only the window still attached to this particular engine.
            android.app.Activity host = mHostActivity;
            if (host != null) {
                host.runOnUiThread(() -> {
                    if (mHostActivity == host && !host.isFinishing() && !host.isDestroyed()) {
                        host.finish();
                    }
                });
            }
        }
    }

    private void interruptScript() {
        long handle = mNativeHandle;
        if (handle != 0) {
            QuickJsNativeBridge.requestInterrupt(handle);
        }
        QuickJsHostBridge hostBridge = mHostBridge;
        if (hostBridge != null) {
            hostBridge.stopOwnPikafishSearch();
        }
        Thread thread = mThread;
        if (thread != null) {
            thread.interrupt();
            LooperHelper.quitForThread(thread);
        }
    }

    /**
     * `"ui"` 模式的脚本跑在 {@code ScriptExecuteActivity} 里：把宿主 Activity 交给 host bridge，
     * {@code ui.layout} 就会 inflate 到 Activity 的内容视图（按 Home 退到后台、返回键才结束），
     * 而不是挂一个一直盖在最上层的系统悬浮窗。
     */
    public void setHostActivity(android.app.Activity activity) {
        mHostActivity = activity;
        QuickJsHostBridge hostBridge = mHostBridge;
        if (hostBridge != null) {
            hostBridge.setUiHostActivity(activity);
        }
    }

    @Override
    public void destroy() {
        if (!mNativeDestroyStarted.compareAndSet(false, true)) return;
        executionLifecycle().releasingResources();
        long handle;
        QuickJsHostBridge hostBridge;
        synchronized (this) {
            handle = mNativeHandle;
            mNativeHandle = 0;
            hostBridge = mHostBridge;
            mHostBridge = null;
            mPendingGlobals.clear();
        }
        Thread thread = mThread;
        try {
            if (handle != 0) QuickJsNativeBridge.requestInterrupt(handle);
            try {
                if (getRuntime() != null) getRuntime().javaResources.detachViews();
            } finally {
                // Revoke native entries even if an Android window cannot be detached.
                try { if (handle != 0) QuickJsNativeBridge.destroy(handle); }
                finally { if (hostBridge != null) hostBridge.close(); }
            }
        } finally {
            finishRuntimeCleanup(thread);
        }
    }

    private void finishRuntimeCleanup(Thread thread) {
        try {
        // 兜底：bridge 为空/部分初始化时也要按 owner 清理残留浮窗（幂等）。
        OverlayRegistry.closeByOwner(getId(), "quickjs_destroy");
        if (thread != null) {
            LooperHelper.quitForThread(thread);
        }
        if (mPriorityRaised && Thread.currentThread() == thread) {
            try {
                Process.setThreadPriority(mOriginalThreadPriority);
            } catch (Throwable error) {
                Log.w(TAG, "Cannot restore QuickJS thread priority", error);
            }
            mPriorityRaised = false;
        }
        } finally {
            super.destroy();
        }
    }

    public String getEngineVersion() {
        return QuickJsNativeBridge.version();
    }

    private static boolean isSupportedGlobal(Object value) {
        return value == null || value instanceof String || value instanceof Number || value instanceof Boolean;
    }
}
