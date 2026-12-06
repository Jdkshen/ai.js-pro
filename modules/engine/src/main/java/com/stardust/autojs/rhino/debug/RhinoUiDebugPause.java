package com.stardust.autojs.rhino.debug;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.widget.Button;
import android.widget.LinearLayout;

import com.stardust.autojs.engine.RhinoJavaScriptEngine;
import com.stardust.autojs.runtime.ScriptRuntime;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Keeps Android dispatching the debug controls while Rhino holds its original UI stack. */
public final class RhinoUiDebugPause {
    private static final ThreadLocal<Pause> MAIN_PAUSE = new ThreadLocal<>();

    private final Handler handler = Build.VERSION.SDK_INT >= 28
            ? Handler.createAsync(Looper.getMainLooper()) : new Handler(Looper.getMainLooper());
    final Activity activity;
    private final Runnable stop;
    private volatile Pause active;

    RhinoUiDebugPause(Activity activity, Runnable stop) {
        this.activity = activity;
        this.stop = stop;
    }

    boolean isActive() {
        return active != null;
    }

    public static boolean isPaused(ScriptRuntime runtime) {
        Pause pause = MAIN_PAUSE.get();
        return pause != null && pause.runtime == runtime;
    }

    /** Queue owned UI callbacks outside the pause loop so they cannot reenter suspended JS. */
    public static boolean deferCallback(ScriptRuntime runtime, Runnable callback) {
        Pause pause = MAIN_PAUSE.get();
        if (pause == null || pause.runtime != runtime) return false;
        pause.deferred.add(callback);
        return true;
    }

    void wake() {
        Pause pause = active;
        if (pause != null) handler.post(pause.wake);
    }

    void runAfterPause(Runnable action) {
        Pause pause = MAIN_PAUSE.get();
        if (pause != null && active == pause) pause.after.add(action);
        else handler.post(action);
    }

    void await(RhinoJavaScriptEngine engine, Dim.StackFrame frame, String message,
               Debugger debugger, BooleanSupplier done) {
        if (MAIN_PAUSE.get() != null || done.getAsBoolean()
                || activity.isFinishing() || activity.isDestroyed()) return;
        Pause pause = new Pause(engine.getRuntime());
        AlertDialog dialog = createDialog(frame, message, debugger);
        MAIN_PAUSE.set(pause);
        active = pause;
        try {
            dialog.show();
            if (!done.getAsBoolean()) Looper.loop();
        } catch (LeavePause exit) {
            if (exit != pause.exit) throw exit;
        } finally {
            active = null;
            MAIN_PAUSE.remove();
            handler.removeCallbacks(pause.wake);
            dialog.dismiss();
            for (Runnable action : pause.after) handler.post(action);
            if (!engine.isStopRequested()) {
                for (Runnable callback : pause.deferred) {
                    handler.post(() -> {
                        if (!engine.isStopRequested() && !engine.isDestroyed()) callback.run();
                    });
                }
            }
        }
    }

    private AlertDialog createDialog(Dim.StackFrame frame, String message, Debugger debugger) {
        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.VERTICAL);
        int horizontalPadding = Math.round(16 * activity.getResources().getDisplayMetrics().density);
        actions.setPadding(horizontalPadding, 0, horizontalPadding, horizontalPadding);
        LinearLayout step = new LinearLayout(activity);
        addButton(step, "步过", debugger::stepOver);
        addButton(step, "步入", debugger::stepInto);
        addButton(step, "步出", debugger::stepOut);
        actions.addView(step);
        LinearLayout run = new LinearLayout(activity);
        addButton(run, "继续", debugger::resume);
        addButton(run, "停止调试", stop);
        actions.addView(run);

        String url = frame.getUrl();
        int slash = url.lastIndexOf('/');
        AlertDialog.Builder builder = new AlertDialog.Builder(activity)
                .setTitle("断点 · " + url.substring(slash + 1) + ":" + frame.getLineNumber())
                .setCancelable(false)
                .setOnKeyListener((dialog, keyCode, event) -> keyCode == KeyEvent.KEYCODE_VOLUME_UP
                        && activity.dispatchKeyEvent(event))
                .setView(actions);
        if (message != null) builder.setMessage(message);
        return builder.create();
    }

    private void addButton(LinearLayout row, String label, Runnable action) {
        Button button = new Button(activity);
        button.setText(label);
        button.setOnClickListener(view -> {
            Pause pause = active;
            if (pause == null || pause.commandSelected) return;
            pause.commandSelected = true;
            action.run();
        });
        row.addView(button, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
    }

    private final class Pause {
        final ScriptRuntime runtime;
        final LeavePause exit = new LeavePause();
        final List<Runnable> after = new ArrayList<>();
        final List<Runnable> deferred = new ArrayList<>();
        boolean commandSelected;
        final Runnable wake = () -> {
            if (active == this) throw exit;
        };

        Pause(ScriptRuntime runtime) {
            this.runtime = runtime;
        }
    }

    /** Sentinel caught at the nested loop boundary. It never escapes into the script or outer loop. */
    private static final class LeavePause extends RuntimeException {
        LeavePause() {
            super(null, null, false, false);
        }
    }
}
