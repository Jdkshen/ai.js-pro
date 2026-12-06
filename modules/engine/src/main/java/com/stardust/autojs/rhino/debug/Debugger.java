package com.stardust.autojs.rhino.debug;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import androidx.annotation.Nullable;
import android.util.Log;

import com.stardust.autojs.ScriptEngineService;
import com.stardust.autojs.engine.RhinoJavaScriptEngine;
import com.stardust.autojs.execution.ScriptExecution;

import org.mozilla.javascript.ContextFactory;

import java.lang.ref.WeakReference;
import java.util.function.BooleanSupplier;

public class Debugger implements DebugCallbackInternal {


    private static final String LOG_TAG = "Debugger";

    private final ScriptEngineService mScriptEngineService;
    private final ContextFactory mContextFactory;

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Dim mDim = createDim();

    private volatile DebugCallback mDebugCallback;
    private volatile RhinoUiDebugPause mUiPause;

    private boolean mSkipOtherFileBreakpoint = false;
    @Nullable
    private String mSourceUrl;
    @Nullable
    private ScriptExecution mScriptExecution;
    @Nullable
    private volatile Dim.SourceInfo mCurrentSourceInfo;
    private WeakReference<DebugCallback> mWeakDebugCallback;


    public Debugger(ScriptEngineService scriptEngineService, ContextFactory contextFactory) {
        mScriptEngineService = scriptEngineService;
        mContextFactory = contextFactory;
    }

    public void attach(ScriptExecution execution) {
        attach(execution, true);
    }

    public void attach(ScriptExecution execution, boolean breakOnEntry) {
        if(isAttached()){
            detach();
        }
        mScriptExecution = execution;
        mSkipOtherFileBreakpoint = true;
        mSourceUrl = execution.getSource().toString();
        mDim.setBreakOnNextLine(breakOnEntry);
        mDim.attachTo(mScriptEngineService, mContextFactory);
    }

    @Override
    public void updateSourceText(Dim.SourceInfo sourceInfo) {
        if (!sourceInfo.url().equals(mSourceUrl)) {
            return;
        }
        mCurrentSourceInfo = sourceInfo;
        DebugCallback directCallback = mDebugCallback;
        if (directCallback != null) {
            directCallback.updateSourceText(sourceInfo);
        }
        DebugCallback callback = mWeakDebugCallback == null ? null : mWeakDebugCallback.get();
        if(callback != null){
            callback.updateSourceText(sourceInfo);
        }
    }

    @Override
    public void enterInterrupt(Dim.StackFrame lastFrame, String threadTitle, String alertMessage) {
        Log.d(LOG_TAG, "enterInterrupt: threadName = " + threadTitle + ", url = " + lastFrame.getUrl() + ", line = " + lastFrame.getLineNumber());
        //刚启动调试时会在init脚本的第一行自动停下，此时应该让脚本继续运行
        if (mSkipOtherFileBreakpoint && !lastFrame.getUrl().equals(mSourceUrl)) {
            if (isGuiEventThread()) resume();
            else mHandler.post(this::resume);
            return;
        }
        mSkipOtherFileBreakpoint = false;
        mCurrentSourceInfo = lastFrame.sourceInfo();
        DebugCallback directCallback = mDebugCallback;
        if (directCallback != null) {
            directCallback.enterInterrupt(lastFrame, threadTitle, alertMessage);
        }
        DebugCallback callback = mWeakDebugCallback == null ? null : mWeakDebugCallback.get();
        if(callback != null){
            callback.enterInterrupt(lastFrame, threadTitle, alertMessage);
        }
    }

    @Override
    public boolean isGuiEventThread() {
        return Looper.getMainLooper() == Looper.myLooper();
    }

    @Override
    public boolean canPauseGuiThread() {
        return mUiPause != null;
    }

    @Override
    public void awaitGuiCommand(RhinoJavaScriptEngine engine, Dim.StackFrame frame,
                                String message, BooleanSupplier done) {
        RhinoUiDebugPause pause = mUiPause;
        if (pause != null && engine != null) {
            pause.await(engine, frame, message, this, done);
            DebugCallback directCallback = mDebugCallback;
            if (directCallback != null) directCallback.leaveUiInterrupt();
        }
    }

    @Override
    public void wakeGuiThread() {
        RhinoUiDebugPause pause = mUiPause;
        if (pause != null) pause.wake();
    }

    public void bindUiHost(Activity activity, Runnable stop) {
        mUiPause = new RhinoUiDebugPause(activity, stop);
    }

    public void clearUiHost(Activity activity) {
        RhinoUiDebugPause pause = mUiPause;
        if (pause != null && pause.activity == activity) {
            resume();
            mUiPause = null;
        }
    }

    public boolean isUiPaused() {
        RhinoUiDebugPause pause = mUiPause;
        return pause != null && pause.isActive();
    }

    public void runAfterUiPause(Runnable action) {
        RhinoUiDebugPause pause = mUiPause;
        if (pause != null) pause.runAfterPause(action);
        else mHandler.post(action);
    }

    @Override
    public boolean shouldAttachDebugger(RhinoJavaScriptEngine engine) {
        return mScriptExecution != null && mScriptExecution.getId() == engine.getId();

    }

    public void breakpoint(int line, boolean enabled) {
        Dim.SourceInfo sourceInfo = mCurrentSourceInfo;
        if (sourceInfo != null) {
            sourceInfo.breakpoint(line, enabled);
        }
    }

    public void breakpoint(String url, int line, boolean enabled) {
        Dim.SourceInfo sourceInfo = mDim.sourceInfo(url);
        if (sourceInfo != null && sourceInfo.breakableLine(line)) {
            sourceInfo.breakpoint(line, enabled);
        }
    }

    private Dim createDim() {
        Dim dim = new Dim();
        dim.setBreakOnExceptions(true);
        dim.setGuiCallback(this);
        return dim;
    }

    public void resume() {
        mDim.setReturnValue(Dim.GO);
    }

    /**
     * 暴露内部 Dim：自研 VS Code 调试会话用它读取调用栈/变量、按帧求值。
     * （编辑器调试 UI 只用到断点/单步/求值，不需要直接访问 Dim。）
     */
    public Dim dim() {
        return mDim;
    }

    public void stepOut() {
        mDim.setReturnValue(Dim.STEP_OUT);
    }

    public void stepInto() {
        mDim.setReturnValue(Dim.STEP_INTO);
    }

    public void stepOver() {
        mDim.setReturnValue(Dim.STEP_OVER);
    }

    public boolean isAttached() {
        return mDim.isAttached();
    }

    public String eval(String expr) {
        if (expr == null || !mDim.isAttached() || !mDim.stringIsCompilableUnit(expr)) {
            return null;
        }
        mDim.contextSwitch(0);
        return mDim.eval(expr);
    }

    public void clearAllBreakpoints() {
        mDim.clearAllBreakpoints();
    }

    public void detach() {
        mDim.detach();
        mScriptExecution = null;
        mSourceUrl = null;
        mCurrentSourceInfo = null;
    }

    public void setDebugCallback(DebugCallback debugCallback) {
        mDebugCallback = debugCallback;
    }

    public void setWeakDebugCallback(WeakReference<DebugCallback> debugCallback) {
        mWeakDebugCallback = debugCallback;
    }
}
