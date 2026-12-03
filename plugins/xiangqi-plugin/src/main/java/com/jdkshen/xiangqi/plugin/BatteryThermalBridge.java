package com.jdkshen.xiangqi.plugin;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Process;
import android.os.SystemClock;
import android.system.Os;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Reads public battery broadcasts in the host; native children consume private,
 * atomic, UID-bound samples without requiring a change to old UCI callers. */
final class BatteryThermalBridge {
    private static BatteryThermalBridge instance;
    private final Context context;
    private final File sample;
    private final ScheduledExecutorService worker;
    private long writtenAt = -1;
    private int tenths = -1;
    private String error = "";

    static synchronized BatteryThermalBridge ensure(Context host) {
        if (instance == null) instance = new BatteryThermalBridge(host);
        instance.refreshEnvironment();
        return instance;
    }

    private BatteryThermalBridge(Context host) {
        Context app = host.getApplicationContext();
        context = app != null ? app : host;
        File directory = new File(context.getCacheDir(), "xiangqi-thermal");
        sample = new File(directory, "battery-" + Process.myPid() + ".v1");
        collect();
        worker = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "XqBattery");
            thread.setDaemon(true);
            return thread;
        });
        worker.scheduleWithFixedDelay(this::collect, 5, 5, TimeUnit.SECONDS);
    }

    static String encode(long uid, long uptimeMs, int batteryTenths) {
        return "XQTHERMAL1 " + uid + " " + uptimeMs + " " + batteryTenths + "\n";
    }

    private synchronized void collect() {
        File temporary = new File(sample.getPath() + ".tmp");
        try {
            File directory = sample.getParentFile();
            if (!directory.isDirectory() && !directory.mkdirs()) throw new IllegalStateException("cache directory unavailable");
            Os.chmod(directory.getAbsolutePath(), 0700);
            Intent battery = context.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            int raw = battery == null ? -1 : battery.getIntExtra("temperature", -1);
            if (raw < 0 || raw > 1000) raw = -1;
            long now = SystemClock.uptimeMillis();
            try (FileOutputStream output = new FileOutputStream(temporary)) {
                Os.chmod(temporary.getAbsolutePath(), 0600);
                output.write(encode(Process.myUid(), now, raw).getBytes(StandardCharsets.US_ASCII));
            }
            Os.rename(temporary.getAbsolutePath(), sample.getAbsolutePath());
            tenths = raw;
            writtenAt = now;
            error = raw >= 0 ? "" : "battery broadcast unavailable";
        } catch (Throwable failure) {
            error = failure.toString();
            // Keep the last complete sample; native code expires it after 15s.
            temporary.delete();
        }
    }

    private synchronized void refreshEnvironment() {
        try {
            if (writtenAt < 0 || SystemClock.uptimeMillis() - writtenAt > 5000) collect();
            NativeEngine.nativeSetThermalSource(sample.getAbsolutePath());
        } catch (Throwable failure) { error = failure.toString(); }
    }

    synchronized JSONObject info() throws JSONException {
        return new JSONObject().put("ready", writtenAt >= 0 && tenths >= 0 && error.isEmpty())
                .put("path", sample.getAbsolutePath()).put("lastWriteUptimeMs", writtenAt)
                .put("batteryC", tenths >= 0 ? tenths / 10.0 : JSONObject.NULL).put("error", error);
    }
}
