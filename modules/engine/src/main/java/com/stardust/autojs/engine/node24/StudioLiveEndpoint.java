package com.stardust.autojs.engine.node24;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;

import androidx.core.content.ContextCompat;

import org.json.JSONObject;

/** One process-local endpoint. Discovery exposes no view data. Only this app's UID can send commands. */
public final class StudioLiveEndpoint {
    private StudioLiveEndpoint() {}
    private static Messenger server;
    public static final String ACTION = ".STUDIO_LIVE_DISCOVER";

    public static synchronized void install(Context context) {
        if (server != null) return;
        Context app=context.getApplicationContext();
        if (app==null) return;
        Messenger endpoint=new Messenger(new Handler(Looper.getMainLooper(),StudioLiveEndpoint::handle));
        try {
            ContextCompat.registerReceiver(app,new BroadcastReceiver() {
                @Override public void onReceive(Context context,Intent intent) {
                    try {
                        Messenger inbox=intent.getParcelableExtra("inbox");
                        if (inbox==null) return;
                        Message hello=Message.obtain();
                        hello.replyTo=endpoint;
                        hello.arg1=Process.myPid();
                        inbox.send(hello);
                    } catch (RemoteException | RuntimeException ignored) {}
                }
            },new IntentFilter(app.getPackageName()+ACTION),ContextCompat.RECEIVER_NOT_EXPORTED);
        } catch (RuntimeException error) {
            android.util.Log.w("StudioLive","Cannot register window discovery",error);
        }
        server=endpoint;
        // Some ROMs defer background broadcasts. Advertise once per process off the UI thread.
        // The receiver also lets a restarted editor discover an already-running script.
        new Thread(() -> {
            String authority = app.getPackageName() + ".studio.live";
            try {
                android.content.pm.ProviderInfo info = app.getPackageManager().resolveContentProvider(authority, 0);
                if (info == null || info.exported || info.applicationInfo.uid != Process.myUid()) return;
                Bundle extras = new Bundle();
                extras.putBinder("endpoint", endpoint.getBinder());
                app.getContentResolver().call(Uri.parse("content://" + authority), "register", null, extras);
            } catch (RuntimeException unavailable) {
                android.util.Log.w("StudioLive","Live registration unavailable",unavailable);
            }
        }, "studio-live-register").start();
    }

    private static boolean handle(Message msg) {
        if (msg.sendingUid!=Process.myUid() || msg.replyTo==null) return true;
        Message reply=Message.obtain();
        try {
            if (msg.getData().getLong("until")<=SystemClock.elapsedRealtime())
                throw new IllegalStateException("联动请求已过期");
            String raw=msg.getData().getString("request","");
            if (raw.length()>64000) throw new IllegalArgumentException("联动请求过大");
            String data=StudioLiveRoot.execute(new JSONObject(raw)).toString();
            if (data.length()>160000) throw new IllegalStateException("窗口内容过大，请选取较小的窗口");
            reply.getData().putString("result",data);
        } catch (Exception error) {
            reply.getData().putString("error",error.getMessage()==null?"窗口已失效":error.getMessage());
        }
        try { msg.replyTo.send(reply); } catch (RemoteException ignored) {}
        return true;
    }
}
