package com.jdkshen.aijspro.privilege;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

/** Resume only an opted-in continuous session after our own APK is replaced. */
public final class AdbUpdateReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (Build.VERSION.SDK_INT < 30 || intent == null ||
                !Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())) return;
        PendingResult pending = goAsync();
        try {
            InternalAdbController.onAppUpdated(context.getApplicationContext(), pending::finish);
        } catch (RuntimeException failed) {
            pending.finish();
            Log.w("AdbUpdateReceiver", "更新后未能安排恢复，等待下次打开应用", failed);
        }
    }
}
