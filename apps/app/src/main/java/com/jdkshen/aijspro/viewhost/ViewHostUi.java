package com.jdkshen.aijspro.viewhost;

import android.os.Handler;
import android.os.Looper;
import androidx.annotation.Keep;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Bounded ViewHost rendezvous. A timed-out queued Runnable must not touch a later session. */
@Keep
public final class ViewHostUi {
    private ViewHostUi() {}

    public static boolean runBefore(long deadlineMs, Runnable work) throws Exception {
        long remaining = deadlineMs - System.currentTimeMillis();
        if (remaining <= 0) return false;
        Looper main = Looper.getMainLooper();
        if (Looper.myLooper() == main) {
            work.run();
            return true;
        }
        Handler handler = new Handler(main);
        FutureTask<Boolean> task = new FutureTask<>(() -> {
            if (System.currentTimeMillis() >= deadlineMs) return false;
            work.run();
            return true;
        });
        if (!handler.post(task)) return false;
        try {
            return task.get(remaining, TimeUnit.MILLISECONDS);
        } catch (TimeoutException expired) {
            return false;
        } finally {
            if (!task.isDone()) {
                task.cancel(false); // Never interrupt the Android UI thread.
                handler.removeCallbacks(task);
            }
        }
    }
}
