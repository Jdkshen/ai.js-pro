package com.stardust.autojs.execution;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.Resources;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import androidx.appcompat.app.AppCompatActivity;

import android.util.Log;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewTreeObserver;

import com.stardust.autojs.ScriptEngineService;
import com.stardust.autojs.core.console.ScriptRunLog;
import com.stardust.autojs.core.eventloop.EventEmitter;
import com.stardust.autojs.core.eventloop.SimpleEvent;
import com.stardust.autojs.core.looper.MainThreadCallback;
import com.stardust.autojs.core.ui.inflater.CompiledProjectResources;
import com.stardust.autojs.engine.JavaScriptEngine;
import com.stardust.autojs.engine.LoopBasedJavaScriptEngine;
import com.stardust.autojs.engine.Node24JavaScriptEngine;
import com.stardust.autojs.engine.QuickJsJavaScriptEngine;
import com.stardust.autojs.engine.ScriptEngine;
import com.stardust.autojs.engine.ScriptEngineManager;
import com.stardust.autojs.engine.node24.StudioLiveRoot;
import com.stardust.autojs.rhino.debug.Debugger;
import com.stardust.autojs.rhino.debug.RhinoUiDebugPause;
import com.stardust.autojs.runtime.ScriptRuntime;
import com.stardust.autojs.runtime.exception.ScriptException;
import com.stardust.autojs.runtime.exception.ScriptInterruptedException;
import com.stardust.autojs.script.ScriptSource;

import org.mozilla.javascript.ContinuationPending;

/**
 * Created by Stardust on 2017/2/5.
 */

public class ScriptExecuteActivity extends AppCompatActivity implements HostedSpinnerDialog.Host, com.stardust.autojs.runtime.api.HostedAlertDialog.Owner {
    @Override public android.widget.FrameLayout alertPlane() { return hostedDialogPlane; }
    private android.widget.FrameLayout hostedDialogPlane;

    private android.view.View externalHostedPage;

    @Override public boolean hasExternalSpinnerHost(android.widget.Spinner spinner) {
        if (externalHostedPage == null || hostedDialogPlane == null) return false;
        // The same Activity may own other windows. Only redirect descendants of the hosted page.
        for (android.view.View v = spinner; v != null; ) {
            if (v == externalHostedPage || v == hostedDialogPlane) return true;
            android.view.ViewParent parent = v.getParent();
            v = parent instanceof android.view.View ? (android.view.View) parent : null;
        }
        return false;
    }

    @Override public boolean showHostedSpinner(android.widget.Spinner spinner) {
        return HostedSpinnerDialog.show(spinner, hostedDialogPlane, null);
    }


    private static final String LOG_TAG = "ScriptExecuteActivity";
    private static final String EXTRA_EXECUTION_ID = ScriptExecuteActivity.class.getName() + ".execution_id";
    private Object mResult;
    private ScriptEngine mScriptEngine;
    private ViewTreeObserver.OnPreDrawListener mWindowReady;
    private ScriptRunLog mRunLog;
    private ScriptExecutionListener mExecutionListener;
    private ScriptSource mScriptSource;
    private ActivityScriptExecution mScriptExecution;
    private ScriptRuntime mRuntime;
    private Debugger mDebugger;
    private boolean mDebugStopRequested;


    private EventEmitter mEventEmitter;

    public static ActivityScriptExecution execute(Context context, ScriptEngineManager manager, ScriptExecutionTask task) {
        return execute(context, manager, task, null);
    }

    public static ActivityScriptExecution execute(Context context, ScriptEngineManager manager,
            ScriptExecutionTask task, Debugger debugger) {
        ActivityScriptExecution execution = new ActivityScriptExecution(manager, task, debugger);
        String process = ScriptProcessIdentity.suffix(context);
        Class<? extends ScriptExecuteActivity> activityClass;
        if (":script".equals(process)) activityClass = ScriptExecuteActivity.class;
        else if (":native".equals(process)) activityClass = NativeScriptExecuteActivity.class;
        else if (process.isEmpty()) activityClass = MainScriptExecuteActivity.class;
        else throw new IllegalStateException("UI execution must be dispatched to :script from " + process);
        Intent i = new Intent(context, activityClass)
                .putExtra(EXTRA_EXECUTION_ID, execution.getId())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .addFlags(task.getConfig().getIntentFlags());
        try {
            if (debugger != null) debugger.attach(execution, false);
            ScriptUiDisplay display = task.getConfig().getUiDisplay();
            if (display != null) {
                display.launch(context, i);
            } else if (debugger == null && activityClass == ScriptExecuteActivity.class
                    && ViewHostScriptExecuteActivity.requested(task.getConfig())) {
                ViewHostScriptExecuteActivity.launchLocal(context, i, task.getConfig(),
                        error -> execution.reportResult(null, error));
            } else {
                context.startActivity(i);
            }
        } catch (RuntimeException | Error failure) {
            if (debugger != null) debugger.detach();
            throw failure;
        }
        return execution;
    }

    public static boolean isDebugExecution(ScriptExecution execution) {
        return execution instanceof ActivityScriptExecution
                && ((ActivityScriptExecution) execution).mDebugger != null;
    }

    public static boolean stopDebugExecution(ScriptExecution execution) {
        if (!isDebugExecution(execution)) return false;
        ActivityScriptExecution activityExecution = (ActivityScriptExecution) execution;
        if (Looper.myLooper() == Looper.getMainLooper()) activityExecution.stopDebugExecution();
        else new Handler(Looper.getMainLooper()).post(activityExecution::stopDebugExecution);
        return true;
    }

    /** A queued or rejected Activity launch may never create an engine to interrupt. */
    public static boolean stopPendingExecution(ScriptExecution execution) {
        if (!(execution instanceof ActivityScriptExecution) || execution.getEngine() != null) return false;
        ActivityScriptExecution pending = (ActivityScriptExecution) execution;
        if (Looper.myLooper() == Looper.getMainLooper()) pending.stopBeforeAttach();
        else return new Handler(Looper.getMainLooper()).post(pending::stopBeforeAttach);
        return true;
    }

    // FIXME: 2018/3/16 如果Activity被回收则得不到改进
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        int executionId = getIntent().getIntExtra(EXTRA_EXECUTION_ID, ScriptExecution.NO_ID);
        if (executionId == ScriptExecution.NO_ID) {
            super.finish();
            return;
        }
        ScriptExecution execution = ScriptEngineService.getInstance().getScriptExecution(executionId);
        if (!(execution instanceof ActivityScriptExecution)
                || ((ActivityScriptExecution) execution).mResultReported) {
            super.finish();
            return;
        }
        mScriptExecution = (ActivityScriptExecution) execution;
        mDebugger = mScriptExecution.mDebugger;
        if (mDebugger != null) {
            mScriptExecution.mActivity = this;
            mDebugger.bindUiHost(this, this::requestDebugStop);
        }
        mScriptSource = mScriptExecution.getSource();
        mExecutionListener = mScriptExecution.getListener();
        try {
            ScriptUiDisplay display = mScriptExecution.getConfig().getUiDisplay();
            if (display != null) display.verify(this);
            mScriptEngine = mScriptExecution.createEngine(this);
        } catch (Throwable error) {
            // 引擎创建/注册失败也要走脚本错误回调，不能让 Activity 启动异常把主进程带崩。
            rejectUiExecution(error);
            return;
        }
        // task-59 B：Node24 UI 不再硬拒绝。Node UI 的 Activity/界面由 :node24 进程里的
        // NodeUiHost 用 DynamicLayoutInflater inflate 到全屏 overlay（A 的 prelude 注入
        // ui 模块 → __autojsHost → NodeUiHost）；这里只负责让 Node24 引擎正常运行。
        // 没有真实 Activity 生命周期（无 getWindow/返回键），第一阶段见 task-59 报告。
        mRunLog = ScriptRunLog.attach(mScriptEngine, mScriptSource, this);
        mRuntime = ((JavaScriptEngine) mScriptEngine).getRuntime();
        // Node24 不初始化 ScriptRuntime（getRuntime() 为 null，见 Node24JavaScriptEngine），
        // 不能构造 EventEmitter；emit() 已做空保护。
        if (mRuntime != null) {
            mEventEmitter = new EventEmitter(mRuntime.bridges);
        }
        runScript();
        emit("create", savedInstanceState);
    }

    // Scripts call activity.setTheme() after AppCompat has already applied ScriptTheme to
    // the Window. Only follow the change while the original solid default is still in use.
    @Override
    public void setTheme(int resId) {
        android.view.View decor = mRuntime != null && Looper.myLooper() == Looper.getMainLooper()
                && getWindow() != null ? getWindow().peekDecorView() : null;
        android.graphics.drawable.Drawable current = decor == null ? null : decor.getBackground();
        android.graphics.drawable.ColorDrawable before =
                current instanceof android.graphics.drawable.ColorDrawable ? solidWindowBackground() : null;
        super.setTheme(resId);
        if (before == null || decor.getBackground() != current
                || ((android.graphics.drawable.ColorDrawable) current).getColor() != before.getColor()) return;
        android.graphics.drawable.ColorDrawable after = solidWindowBackground();
        if (after != null && after.getColor() != before.getColor()) {
            getWindow().setBackgroundDrawable(after);
        }
    }

    private android.graphics.drawable.ColorDrawable solidWindowBackground() {
        android.content.res.TypedArray attrs = getTheme().obtainStyledAttributes(new int[] {
                android.R.attr.windowBackground, android.R.attr.windowIsTranslucent
        });
        try {
            if (attrs.getBoolean(1, false)) return null;
            android.graphics.drawable.Drawable background = attrs.getDrawable(0);
            if (background instanceof android.graphics.drawable.ColorDrawable && background.getAlpha() == 255) {
                return (android.graphics.drawable.ColorDrawable) background;
            }
            return null;
        } finally {
            attrs.recycle();
        }
    }

    /** Query the script's modal surface without replacing its registered content. */
    @androidx.annotation.Keep
    public android.view.View getHostedDialogRoot() {
        if (!(getParent() instanceof ViewHostActivityOwner) || mRuntime == null
                || isFinishing() || isDestroyed()) return null;
        android.view.View popup = com.stardust.autojs.runtime.api.HostedPopup.top(hostedDialogPlane);
        if (popup != null) return popup;
        android.view.View spinner = HostedSpinnerDialog.top(hostedDialogPlane);
        if (spinner == null) spinner = com.stardust.autojs.runtime.api.HostedAlertDialog.top(hostedDialogPlane);
        return spinner != null ? spinner : mRuntime.dialogs.topDialogRoot();
    }

    /** External ViewHost moves this Activity's content, but must keep the Activity restorable. */
    @androidx.annotation.Keep
    public android.widget.FrameLayout attachExternalDialogs(android.view.View page) {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()
                || getParent() instanceof ViewHostActivityOwner || mRuntime == null
                || isFinishing() || isDestroyed() || page == null || hostedDialogPlane != null) return null;
        android.view.View decor = getWindow().peekDecorView();
        if (decor == null || page.getParent() == null
                || page.getParent() != decor.findViewById(android.R.id.content)) return null;
        android.widget.FrameLayout plane = new android.widget.FrameLayout(this);
        plane.setClickable(false);
        mRuntime.dialogs.setExternalDialogContainer(plane);
        externalHostedPage = page;
        hostedDialogPlane = plane;
        return plane;
    }

    @androidx.annotation.Keep
    public boolean ownsExternalDialogDecor(android.view.View decor) {
        return externalHostedPage != null && mRuntime != null && mRuntime.dialogs.isHostedDialogDecor(decor);
    }

    @androidx.annotation.Keep
    public void detachExternalDialogs(android.widget.FrameLayout plane) {
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()
                || externalHostedPage == null || plane == null || plane != hostedDialogPlane) return;
        externalHostedPage = null;
        hostedDialogPlane = null;
        HostedSpinnerDialog.dismiss(plane);
        if (mRuntime != null) mRuntime.dialogs.setExternalDialogContainer(null);
    }

    /** The controller passes a page-sized sibling of the script content, or null on restore. */
    @androidx.annotation.Keep
    public void setHostedDialogContainer(android.widget.FrameLayout container) {
        if (!(getParent() instanceof ViewHostActivityOwner) || mRuntime == null) return;
        if (container != null && (isFinishing() || isDestroyed())) return;
        if (hostedDialogPlane != container) {
            com.stardust.autojs.runtime.api.HostedPopup.closeAll(hostedDialogPlane);
            HostedSpinnerDialog.dismiss(hostedDialogPlane);
            com.stardust.autojs.runtime.api.HostedAlertDialog.closeAll(hostedDialogPlane);
        }
        hostedDialogPlane = container;
        mRuntime.dialogs.setHostedDialogContainer(container);
    }

    @Override public void onContentChanged() {
        super.onContentChanged();
        if (mScriptEngine == null || mScriptSource == null || isFinishing() || isDestroyed()) return;
        android.view.ViewGroup content = getWindow().getDecorView().findViewById(android.R.id.content);
        // Keep the actual child: ViewHost may reparent it outside android.R.id.content.
        if (content != null && content.getChildCount() != 0) {
            String engine = mScriptEngine instanceof QuickJsJavaScriptEngine ? "quickjs" :
                    mScriptEngine instanceof Node24JavaScriptEngine ? "node" : "rhino";
            StudioLiveRoot.activity(this, content.getChildAt(0), engine, mScriptSource.toString());
            ScriptUiDisplay display = mScriptExecution == null ? null : mScriptExecution.getConfig().getUiDisplay();
            if (display != null) display.confirm(this, content.getChildAt(0));
        }
    }

    public EventEmitter getEventEmitter() {
        return mEventEmitter;
    }

    /** Called on main immediately before a hosted input is queued or delivered. */
    public final boolean isScriptInteractionAllowed() {
        ActivityScriptExecution execution = mScriptExecution;
        return execution != null && execution.getEngine() == mScriptEngine
                && ScriptActivityBinding.canDispatch(mScriptEngine, execution.mResultReported);
    }

    /**
     * UI 模式下如果挂了工程资源包（{@code build/project-res.apk}），这里返回**合并**后的资源表（宿主 + 工程）。
     *
     * <p>为什么必须换：{@code AnimationUtils.loadAnimation(activity, ui.R.anim.ball)}、
     * {@code activity.resources.getColor(ui.R.color.x)} 这类调用只认真 resource id，
     * 而它们拿的是 **Activity 自己的** Resources —— 不换掉就永远解析不到工程里的资源。
     * 挂载是懒的（脚本调 {@code ui.useAndroidResources()} 时才发生），所以这里每次读一下，没挂就原样返回。
     */
    @Override
    public Resources getResources() {
        Resources overlay = CompiledProjectResources.overlay();
        return overlay == null ? super.getResources() : overlay;
    }

    private void runScript() {
        if (mScriptEngine instanceof QuickJsJavaScriptEngine || mScriptEngine instanceof Node24JavaScriptEngine) {
            // QuickJS / Node24 的脚本必须在引擎自己的线程上跑：native 事件循环会一直占住执行线程
            // （界面还在就用定时器维持），在 onCreate 里同步执行会把主线程占死（输入超时 ANR）。
            // Rhino 的 LoopBasedJavaScriptEngine 本来就是异步回调，这里对齐它的语义：
            // 主线程只负责建界面，脚本在后台线程跑。
            new Thread(() -> {
                try {
                    prepare();
                    doExecution();
                } catch (Throwable e) {
                    onException(e);
                }
            }, "QuickJsScriptHost").start();
            return;
        }
        try {
            prepare();
            doExecution();
        } catch (ContinuationPending pending) {
            // task-134：裸 printStackTrace 在 release 里只进 stdout ⇒ 改 Log.w，保留异常链（不改控制流）。
            android.util.Log.w("ScriptExecuteActivity", "private void runScript() failed", pending);
        } catch (Exception e) {
            onException(e);
        }
    }

    private void onException(Throwable e) {
        // 异常可能来自脚本线程（QuickJS），而监听器/收尾都要在主线程做。
        if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            runOnUiThread(() -> onException(e));
            return;
        }
        // Activity 已经收掉时（返回键/停止脚本/音量键停止都会走到这里）execution 已被置空，
        // 此时脚本的结束本来就是预期结果，再上报只会把 null 塞给监听器（曾因此 NPE 崩溃）。
        if (mScriptExecution == null || mExecutionListener == null) {
            Log.d(LOG_TAG, "ignore exception after the activity was destroyed: " + e);
            return;
        }
        if (mDebugger != null) {
            finishDebug(e);
            return;
        }
        mScriptExecution.reportResult(null, e);
        super.finish();
    }

    private void doExecution() {
        // 脚本线程可能晚于 Activity 生命周期启动：此时 execution/listener 已被 onDestroy 置空，
        // 直接不跑（监听器要求非空参数，传 null 会直接崩溃）。
        final ScriptExecution execution = mScriptExecution;
        final ScriptExecutionListener listener = mExecutionListener;
        if (execution == null || listener == null) {
            Log.d(LOG_TAG, "activity was destroyed before the script started; abort");
            return;
        }
        mScriptEngine.setTag(ScriptEngine.TAG_SOURCE, mScriptSource);
        listener.onStart(execution);
        if (mScriptEngine instanceof LoopBasedJavaScriptEngine) {
            startRhinoUi((LoopBasedJavaScriptEngine) mScriptEngine);
            return;
        }
        // QuickJS：同步执行，native 事件循环在脚本存活期间继续派发定时器/回调；
        // 界面收在本 Activity 里，退到后台与返回键的行为与 Rhino 一致。
        try {
            mResult = mScriptEngine.execute(mScriptSource);
        } catch (Exception e) {
            onException(e);
        }
    }

    private void startRhinoUi(LoopBasedJavaScriptEngine engine) {
        // ViewHost has no Activity window traversal. It measures the script content itself.
        if (this instanceof ViewHostScriptExecuteActivity) {
            executeRhinoUi(engine);
            return;
        }
        View decor = getWindow().getDecorView();
        if (decor.getWidth() > 0 && decor.getHeight() > 0) {
            executeRhinoUi(engine);
            return;
        }
        // Scripts can size a Dialog from decorView before ever calling ui.layout().
        // A Handler.post from onCreate can still run before the first window layout.
        mWindowReady = () -> {
            if (decor.getWidth() == 0 || decor.getHeight() == 0) return true;
            removeWindowReadyListener();
            if (isFinishing() || isDestroyed() || mScriptExecution == null
                    || mScriptExecution.mResultReported || engine.isDestroyed()
                    || engine.executionLifecycle().stopRequested()) return true;
            // execute queues the script on the main looper. Skip the empty first draw.
            executeRhinoUi(engine);
            decor.postInvalidateOnAnimation();
            return false;
        };
        decor.getViewTreeObserver().addOnPreDrawListener(mWindowReady);
    }

    private void removeWindowReadyListener() {
        if (mWindowReady == null) return;
        ViewTreeObserver observer = getWindow().getDecorView().getViewTreeObserver();
        if (observer.isAlive()) observer.removeOnPreDrawListener(mWindowReady);
        mWindowReady = null;
    }

    private void executeRhinoUi(LoopBasedJavaScriptEngine engine) {
        engine.execute(mScriptSource, new LoopBasedJavaScriptEngine.ExecuteCallback() {
            @Override public void onResult(Object r) { mResult = r; }
            @Override public void onException(Exception e) { ScriptExecuteActivity.this.onException(e); }
        });
    }

    /**
     * task-78：把「宿主 Activity → 引擎」的注入抽成**唯一实现**（app 版与打包版共用，不写第二份）。
     *
     * <p>`activity` 全局不是引擎自带的：`LoopBasedJavaScriptEngine` 只从 tag 读（`getTag("activity")`），
     * 谁执行脚本谁注入。打包版（inrt）里 UI 脚本路由到本 Activity 后，注入点就是这里。
     */
    public static void attach(ScriptEngine engine, Activity activity) {
        if (engine == null) {
            return;
        }
        ScriptActivityBinding.attach(engine, activity);
    }

    private void prepare() {
        attach(mScriptEngine, this);
        mScriptEngine.setTag(ScriptEngine.TAG_ENV_PATH, mScriptExecution.getConfig().getPath());
        mScriptEngine.setTag(ScriptEngine.TAG_WORKING_DIRECTORY, mScriptExecution.getConfig().getWorkingDirectory());
        mScriptEngine.init();
    }

    /**
     * 拒绝在界面里执行当前脚本：给监听器报异常并关闭 Activity，绝不让异常冒到主线程。
     *
     * <p>用于两类情况：① 引擎创建/注册失败（{@link ActivityScriptExecution#createEngine} 抛错）；
     * ② Node24 UI 脚本策略（P0）——Node24 没有 Activity 界面桥、也没有 rhino 兼容模块，硬跑会先
     * 报 {@code Cannot find module 'rhino'}、再在 onDestroy 里销毁未初始化的 runtime 把主进程
     * 崩掉（dev-969 真机 FATAL: Unable to destroy activity ScriptExecuteActivity: NPE）。
     *
     * <p>先摘掉 mScriptExecution / mExecutionListener，避免 finish()/onDestroy 再上报一次
     * 成功/异常；引擎（如果已经创建）仍由 onDestroy 正常 destroy，执行表由引擎生命周期回调清理。
     */
    private void rejectUiExecution(Throwable error) {
        String message = error == null || error.getMessage() == null
                ? "脚本无法在界面中启动" : error.getMessage();
        Log.w(LOG_TAG, "reject UI script: " + message, error);
        if (mDebugger != null) {
            finishDebug(error);
            return;
        }
        ActivityScriptExecution execution = mScriptExecution;
        mScriptExecution = null;
        mExecutionListener = null;
        if (execution != null) execution.reportResult(null, error);
        finish();
    }

    @Override
    public void finish() {
        if (mScriptExecution == null || mExecutionListener == null) {
            super.finish();
            return;
        }
        Throwable exception = mScriptEngine == null ? null : mScriptEngine.getUncaughtException();
        if (mDebugger != null) {
            finishDebug(exception);
            return;
        }
        if (exception != null) {
            onException(exception);
        } else {
            mScriptExecution.reportResult(mResult, null);
        }
        super.finish();
    }

    @Override
    protected void onDestroy() {
        removeWindowReadyListener();
        detachExternalDialogs(hostedDialogPlane);
        setHostedDialogContainer(null);
        StudioLiveRoot.release(this);
        super.onDestroy();
        if (mDebugger != null && mDebugger.isUiPaused()) {
            requestDebugStop();
            mDebugger.runAfterUiPause(this::destroyExecution);
            return;
        }
        destroyExecution();
    }

    private void requestDebugStop() {
        if (mDebugStopRequested || mScriptExecution == null) return;
        boolean alreadyStopping = isDebugStopRequested();
        mDebugStopRequested = true;
        try {
            if (!alreadyStopping && mScriptEngine != null) mScriptEngine.forceStop();
        } finally {
            mDebugger.resume();
            mDebugger.runAfterUiPause(this::finish);
        }
    }

    private void finishDebug(Throwable error) {
        if (mDebugger.isUiPaused()) {
            requestDebugStop();
            return;
        }
        try {
            mScriptExecution.reportResult(mResult, debugFailure(error));
        } finally {
            super.finish();
        }
    }

    private Throwable debugFailure(Throwable failure) {
        if (failure != null) return failure;
        return isDebugStopRequested() ? new ScriptInterruptedException() : null;
    }

    private boolean isDebugStopRequested() {
        return mDebugStopRequested || (mScriptEngine instanceof LoopBasedJavaScriptEngine
                && ((LoopBasedJavaScriptEngine) mScriptEngine).isStopRequested());
    }

    private void destroyExecution() {
        Log.d(LOG_TAG, "onDestroy");
        if (mDebugger != null && mScriptExecution != null) {
            Throwable failure = mScriptEngine == null ? null : mScriptEngine.getUncaughtException();
            mScriptExecution.reportResult(mResult, debugFailure(failure));
            mScriptExecution.mActivity = null;
            mDebugger.clearUiHost(this);
            mDebugger.detach();
        } else if (mScriptExecution != null) {
            // The system can destroy the window without calling finish().
            // Report once, even if the script thread has no more JS to execute.
            mScriptExecution.reportDestroyed();
        }
        if (mScriptEngine != null) {
            Throwable failure = null;
            try {
                try {
                    failure = mScriptEngine.getUncaughtException();
                } finally {
                    ScriptActivityBinding.release(mScriptEngine);
                }
            } catch (Throwable error) {
                // P0 防御：destroy 链（engine -> ScriptRuntime.onExit）已对未初始化 runtime 的
                // null 字段做判空；这里再兜一层，Activity 销毁失败绝不能把主进程带崩
                // （dev-969 的 FATAL: Unable to destroy activity ScriptExecuteActivity: NPE）。
                Log.w(LOG_TAG, "destroy engine failed, ignored", error);
            } finally {
                if (mRunLog != null) {
                    try {
                        if (mScriptExecution != null) failure = mScriptExecution.runLogFailure(failure);
                        mRunLog.finish(failure);
                    } catch (Throwable error) {
                        Log.w(LOG_TAG, "finish run log failed, ignored", error);
                    }
                    mRunLog = null;
                }
            }
        }
        mScriptExecution = null;
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (mScriptExecution != null)
            outState.putInt(EXTRA_EXECUTION_ID, mScriptExecution.getId());
        emit("save_instance_state", outState);
    }

    @Override
    public void onBackPressed() {
        SimpleEvent event = new SimpleEvent();
        emit("back_pressed", event);
        if (!event.consumed) {
            super.onBackPressed();
        }
    }

    @Override
    protected void onPause() {
        emit("pause");
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        emit("resume");
    }

    @Override
    protected void onRestart() {
        super.onRestart();
    }

    @Override
    protected void onRestoreInstanceState(Bundle savedInstanceState) {
        super.onRestoreInstanceState(savedInstanceState);
        emit("restore_instance_state", savedInstanceState);
    }

    /**
     * 音量上键 = 停止全部脚本（脚本界面聚焦时的窗口路径）。
     *
     * <p>全局音量键监听依赖无障碍/root（HyperOS 上无障碍设置会被系统重置，物理按键就失效）；
     * 但脚本 Activity 聚焦时这里能直接收到 {@code KEYCODE_VOLUME_UP}，所以不依赖无障碍：
     * 执行宿主停止 hook（:script/:native）+ 主进程 {@link ScriptEngineService#stopAll()}，
     * 然后关闭界面。音量下键等其它键维持原逻辑。
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_UP) {
            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                stopAllByVolumeUp();
            }
            // 按下/抬起都消费：避免同时触发系统音量变化（脚本 UI 聚焦时音量上键专用于停止）。
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private void stopAllByVolumeUp() {
        Log.i(LOG_TAG, "VOLUME_UP: stop all scripts (script activity focused)");
        int stopped = 0;
        try {
            stopped = ScriptEngineService.stopAllByVolumeUp();
        } catch (Throwable error) {
            Log.w(LOG_TAG, "VOLUME_UP stop-all failed", error);
        }
        Log.i(LOG_TAG, "VOLUME_UP stop-all finished, main-process engines=" + stopped);
        finish();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        SimpleEvent e = new SimpleEvent();
        emit("key_down", keyCode, event, e);
        return e.consumed || super.onKeyDown(keyCode, event);

    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent event) {
        SimpleEvent e = new SimpleEvent();
        emit("generic_motion_event", event, e);
        return super.onGenericMotionEvent(event);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        emit("activity_result", requestCode, resultCode, data);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        emit("create_options_menu", menu);
        return menu.size() > 0;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        SimpleEvent e = new SimpleEvent();
        emit("options_item_selected", e, item);
        return e.consumed || super.onOptionsItemSelected(item);
    }

    public void emit(String event, Object... args) {
        if (mEventEmitter == null) {
            // Node24 没有 ScriptRuntime/EventEmitter（task-59）：Activity 生命周期事件不派发。
            return;
        }
        if (mDebugger != null && RhinoUiDebugPause.isPaused(mRuntime)) {
            if ("pause".equals(event) || "resume".equals(event)) {
                RhinoUiDebugPause.deferCallback(mRuntime, () -> emit(event));
            }
            return;
        }
        try {
            mEventEmitter.emit(event, (Object[]) args);
        } catch (Exception e) {
            if (mDebugger != null && mScriptExecution != null && isDebugStopRequested()
                    && ScriptInterruptedException.causedByInterrupted(e)) {
                finishDebug(e);
                return;
            }
            if (mRuntime == null) {
                return;
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                // exit() throws again after stopping the engine. Contain that second
                // throw only at the Android UI callback boundary; host defects propagate.
                MainThreadCallback.terminate(e, mRuntime::exit);
            } else {
                // Background callers still need the exit exception to unwind their script thread.
                mRuntime.exit(e);
            }
        }
    }

    static final class ActivityScriptExecution extends ScriptExecution.AbstractScriptExecution {

        private volatile ScriptEngine mScriptEngine;
        private final ScriptEngineManager mScriptEngineManager;
        private final Debugger mDebugger;
        private ScriptExecuteActivity mActivity;
        private boolean mResultReported;
        private Throwable mReportedFailure;
        volatile boolean viewHostStopRequested;

        ActivityScriptExecution(ScriptEngineManager manager, ScriptExecutionTask task, Debugger debugger) {
            super(task);
            mScriptEngineManager = manager;
            mDebugger = debugger;
        }

        // Serialized with Activity.onCreate() on the Android main thread.
        void stopBeforeAttach() {
            if (mResultReported) return;
            if (mDebugger != null) stopDebugExecution();
            else if (mScriptEngine != null) mScriptEngine.forceStop();
            else reportResult(null, new ScriptInterruptedException());
        }

        void reportDestroyed() {
            if (!mResultReported) reportResult(null, new ScriptInterruptedException());
        }

        // UI execution callbacks can report a failure without ever setting the
        // engine's uncaught slot. A synthetic stop must not mask either error.
        Throwable runLogFailure(Throwable uncaught) {
            if (mReportedFailure == null) return uncaught;
            if (uncaught != null && ScriptInterruptedException.causedByInterrupted(mReportedFailure)
                    && !ScriptInterruptedException.causedByInterrupted(uncaught)) return uncaught;
            return mReportedFailure;
        }

        private void stopDebugExecution() {
            if (mResultReported) return;
            if (mActivity != null) {
                mActivity.requestDebugStop();
            } else {
                try {
                    reportResult(null, new ScriptInterruptedException());
                } finally {
                    mDebugger.detach();
                }
            }
        }

        void reportResult(Object result, Throwable failure) {
            if (mResultReported) return;
            mResultReported = true;
            // Rhino exit() on the main looper calls forceStop(), which can re-enter
            // finish() before the interrupt exception unwinds the callback stack.
            // Check the execution's own stop request, never the shared UI thread.
            ScriptEngine engine = mScriptEngine;
            if (failure == null && (viewHostStopRequested ||
                    (engine instanceof ScriptEngine.AbstractScriptEngine &&
                     ((ScriptEngine.AbstractScriptEngine<?>) engine).executionLifecycle().stopRequested()))) {
                failure = new ScriptInterruptedException();
            }
            mReportedFailure = failure;
            try {
                if (failure == null) getListener().onSuccess(this, result);
                else getListener().onException(this, failure);
            } catch (RuntimeException error) {
                Log.w(LOG_TAG, "report UI execution result failed", error);
            }
        }

        @SuppressWarnings("unchecked")
        public ScriptEngine createEngine(Activity activity) {
            if (mScriptEngine != null) {
                mScriptEngine.forceStop();
            }
            mScriptEngine = mScriptEngineManager.createEngineOfSourceOrThrow(getSource(), getId());
            mScriptEngine.setTag(ExecutionConfig.getTag(), getConfig());
            return mScriptEngine;
        }

        @Override
        public ScriptEngine getEngine() {
            return mScriptEngine;
        }

    }


}
