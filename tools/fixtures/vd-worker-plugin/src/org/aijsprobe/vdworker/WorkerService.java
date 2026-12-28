package org.aijsprobe.vdworker;

import android.app.Application;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.hardware.display.DisplayManager;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Message;
import android.os.Messenger;
import android.os.Parcel;
import android.os.Process;
import android.os.RemoteException;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.WindowManager;

import org.json.JSONObject;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Runs outside the host UID. Launches only through the bound host's Messenger. */
public final class WorkerService extends Service {
    private static final String HOST = "com.jdkshen.aijspro";
    private static final String TARGET = HOST + ".vd.TARGET";
    private final Handler main = new Handler(android.os.Looper.getMainLooper());

    @Override public IBinder onBind(Intent intent) {
        return new Session(intent.getBundleExtra(TARGET));
    }

    private final class Session extends Binder {
        final Bundle target;
        final AtomicReference<Bundle> response = new AtomicReference<>();
        final CountDownLatch replied = new CountDownLatch(1);
        PluginActivity.Ticket ticket;

        Session(Bundle target) { this.target = target; }

        @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                throws RemoteException {
            if (code != Registry.PROBE && code != Registry.FINISH)
                return super.onTransact(code, data, reply, flags);
            data.enforceInterface(Registry.PKG);
            try {
                if (Binder.getCallingUid() != getPackageManager().getPackageUid(HOST, 0))
                    throw new SecurityException("Unexpected caller");
                // Binder thread only. Both the Activity and the Messenger reply use our main looper.
                long identity = Binder.clearCallingIdentity();
                try {
                    String answer = code == Registry.PROBE ? inspect().toString() : closeOwnActivity();
                    reply.writeNoException();
                    reply.writeString(answer);
                } finally {
                    Binder.restoreCallingIdentity(identity);
                }
            } catch (Exception e) {
                reply.writeException(new IllegalStateException(e.toString()));
            }
            return true;
        }

        private JSONObject inspect() throws Exception {
            if (target == null || target.getInt("version") != 1)
                throw new IllegalStateException("Missing v1 TARGET");
            int id = target.getInt("displayId", -1);
            if (id <= 0) throw new IllegalArgumentException("No virtual screen");
            Display screen = getSystemService(DisplayManager.class).getDisplay(id);
            if (screen == null || !screen.isValid()) throw new IllegalStateException("Target not visible");
            Context scoped = createDisplayContext(screen);
            Display current = scoped.getSystemService(WindowManager.class).getDefaultDisplay();
            DisplayMetrics actual = new DisplayMetrics();
            current.getRealMetrics(actual);
            if (current.getDisplayId() != id || actual.widthPixels != target.getInt("width")
                    || actual.heightPixels != target.getInt("height") || actual.densityDpi != target.getInt("dpi"))
                throw new IllegalStateException("Worker screen does not match TARGET");
            Messenger launcher = target.getParcelable("launcher");
            if (launcher == null) throw new IllegalArgumentException("Missing launcher");

            JSONObject result = new JSONObject().put("workerPackage", getPackageName())
                .put("workerProcess", Application.getProcessName()).put("workerPid", Process.myPid())
                .put("workerUid", Process.myUid()).put("displayId", current.getDisplayId())
                .put("width", actual.widthPixels).put("height", actual.heightPixels).put("dpi", actual.densityDpi);
            Message launch = Message.obtain(null, 1);
            launch.replyTo = new Messenger(new Handler(getMainLooper(), reply -> {
                if (reply.what == 1) {
                    response.compareAndSet(null, new Bundle(reply.getData()));
                    replied.countDown();
                }
                return true;
            }));
            if (ticket != null) throw new IllegalStateException("One probe per binding");
            ticket = PluginActivity.request(id);
            try {
                launcher.send(launch);
                if (!replied.await(12, TimeUnit.SECONDS))
                    throw new IllegalStateException("Plugin launch acknowledgement timed out");
                Bundle ack = response.get();
                boolean ok = ack.getBoolean("ok");
                result.put("ok", ok).put("ackDisplay", ack.getInt("displayId", -1))
                    .put("error", ack.getString("error", ""));
                if (ok && !ticket.ready.await(5, TimeUnit.SECONDS))
                    result.put("error", "Activity not drawn");
                return result.put("activityDisplay", ticket.screen)
                    .put("task", ticket.task).put("isTaskRoot", ticket.root)
                    .put("windowWidth", ticket.width).put("windowHeight", ticket.height);
            } finally {
                PluginActivity.expire(ticket);
            }
        }

        private String closeOwnActivity() throws Exception {
            PluginActivity.Ticket mine = ticket;
            if (mine == null || mine.activity == null) return "not open";
            main.post(mine::finishOwned);
            return mine.destroyed.await(4, TimeUnit.SECONDS) ? "closed" : "not closed";
        }
    }
}
