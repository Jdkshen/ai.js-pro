package com.stardust.autojs.execution;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.LocalActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.autofill.AutofillManager;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * One process-local child per explicit ViewHost launch. The parent is a lifecycle
 * delegate only; neither it nor its child is submitted to ActivityTaskManager.
 * LocalActivityManager is deprecated, but unlike a Fragment it instantiates the
 * existing script Activity with its own Intent, theme, Window and onDestroy.
 * Only the child's content is attached to the real overlay by ViewHost.
 */
@SuppressWarnings("deprecation")
@SuppressLint("Registered")
public final class ViewHostActivityOwner extends Activity {
    private static final String TAG = "ViewHostOwner";
    private static final String CHILD = "source";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LocalActivityManager children = new LocalActivityManager(this, true);
    private final AtomicBoolean closing = new AtomicBoolean();
    private final Failure failure;
    private final Context autofillContext;
    private boolean started;
    private boolean resumed;
    private boolean destroyed;

    public interface Failure {
        void onFailure(Throwable error);
    }

    private ViewHostActivityOwner(Context app, Failure failure) {
        attachBaseContext(app);
        this.failure = failure;
        // A separate non-Activity context has no AutofillClient. Do not use the
        // Application directly: it can delegate to a foreground Activity.
        autofillContext = Build.VERSION.SDK_INT >= 26
                ? app.createConfigurationContext(new Configuration()) : null;
    }

    /**
     * The local Activity token is unknown to system_server. Starting an autofill
     * session with it can block ACTION_UP for 5s on Xiaomi, even for a view
     * marked unimportant. Keep a real manager for framework lifecycle calls,
     * but one without a client, from first inflation through teardown. Never
     * change the services of a regular Activity moved into an overlay later.
     */
    public static Context autofillContextFor(Activity child, String service) {
        Activity parent = child.getParent();
        if (!(parent instanceof ViewHostActivityOwner) || Build.VERSION.SDK_INT < 26
                || service == null) return null;
        Context context = ((ViewHostActivityOwner) parent).autofillContext;
        return service.equals(context.getSystemServiceName(AutofillManager.class)) ? context : null;
    }

    /** Always enqueue. ScriptEngineService registers the execution before onCreate reads it. */
    public static void launch(Context context, Intent source, Failure failure) {
        Context app = context.getApplicationContext();
        Intent intent = new Intent(source).setFlags(0);
        if (intent.getComponent() == null || !app.getPackageName().equals(intent.getComponent().getPackageName()))
            throw new IllegalArgumentException("Expected a local ViewHost component");
        if (!new Handler(Looper.getMainLooper()).post(() -> open(app, intent, failure)))
            throw new IllegalStateException("ViewHost main looper has stopped");
    }

    private static void open(Context app, Intent intent, Failure failure) {
        ViewHostActivityOwner owner = null;
        try {
            owner = new ViewHostActivityOwner(app, failure);
            owner.children.dispatchCreate(null);
            if (owner.children.startActivity(CHILD, intent) == null)
                throw new IllegalStateException("ViewHost child did not create a Window");
            owner.started = true;
            if (!owner.closing.get()) {
                owner.children.dispatchResume();
                owner.resumed = true;
            }
        } catch (RuntimeException | LinkageError problem) {
            // Never retry with startActivity: a child may already have run user code.
            Log.e(TAG, "Local ViewHost launch failed", problem);
            failure.onFailure(problem);
            if (owner != null) {
                try {
                    owner.destroy(true);
                } catch (RuntimeException | LinkageError cleanup) {
                    Log.w(TAG, "Could not destroy incomplete ViewHost child", cleanup);
                }
            }
        }
    }

    @Override public void finishFromChild(Activity child) {
        // finish() can run inside onCreate or a JS callback. Never tear down a
        // partial Activity, or the engine under the currently dispatching callback.
        if (closing.compareAndSet(false, true)) main.post(() -> destroy(true));
    }

    public static boolean isClosing(Activity child) {
        Activity parent = child.getParent();
        return parent instanceof ViewHostActivityOwner && ((ViewHostActivityOwner) parent).closing.get();
    }

    /** Node has already installed its new layout and marked the session as recreating. */
    public static boolean recreateLocal(Activity child) {
        if (!(child.getParent() instanceof ViewHostActivityOwner)) return false;
        ViewHostActivityOwner owner = (ViewHostActivityOwner) child.getParent();
        if (owner.destroyed || owner.closing.get() || owner.children.getActivity(CHILD) != child)
            throw new IllegalStateException("Stale ViewHost child");
        Intent replacement = new Intent(child.getIntent()).setFlags(0);
        owner.main.post(() -> {
            if (owner.destroyed || owner.closing.get()) return;
            owner.destroy(false);
            open(owner.getApplicationContext(), replacement, owner.failure);
        });
        return true;
    }

    private void destroy(boolean finishing) {
        if (destroyed) return;
        destroyed = true;
        if (finishing) closing.set(true);
        try {
            if (resumed) children.dispatchPause(finishing);
        } finally {
            try {
                // dispatchStop moves INITIALIZING records through onCreate again.
                // A failed launch must only be destroyed, never started twice.
                if (started) children.dispatchStop();
            } finally {
                children.dispatchDestroy(finishing);
            }
        }
    }

    // There is no task token on this parent. An explicit external navigation
    // request must use the application context, not an uninitialized Activity.
    @Override public void startActivityFromChild(Activity child, Intent intent, int requestCode, Bundle options) {
        if (requestCode >= 0)
            throw new UnsupportedOperationException("托管界面不支持启动需要返回结果的 Activity，请用普通运行");
        getApplicationContext().startActivity(new Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options);
    }

    @Override public void startActivityFromChild(Activity child, Intent intent, int requestCode) {
        startActivityFromChild(child, intent, requestCode, null);
    }
}
