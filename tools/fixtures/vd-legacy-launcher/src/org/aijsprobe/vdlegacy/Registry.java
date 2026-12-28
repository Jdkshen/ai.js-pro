package org.aijsprobe.vdlegacy;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.os.Process;
import android.view.WindowManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.UUID;

/** An SDK v1 plugin. All launch calls below are ordinary Android calls. */
public final class Registry {
    private static final String PKG = "org.aijsprobe.vdlegacy";
    private final Context host, plugin;

    private Registry(Context host, Context plugin) {
        this.host = host;
        this.plugin = plugin;
    }

    public static Object loadDefault(Context host, Context plugin, Object runtime, Object scope) {
        return new Registry(host, plugin);
    }

    public String getAssetsScriptDir() { return "plugin"; }
    public int getVersion() { return 1; }

    @SuppressWarnings("deprecation")
    private static int screen(Context context) {
        return context.getSystemService(WindowManager.class).getDefaultDisplay().getDisplayId();
    }

    private Intent launcher() {
        Intent intent = host.getPackageManager().getLaunchIntentForPackage(PKG);
        if (intent == null) throw new IllegalStateException("Test launcher missing");
        return intent;
    }

    private static Intent explicit() {
        return new Intent().setComponent(new ComponentName(PKG, PKG + ".LaunchActivity"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    private Bundle observe(String operation, String id) {
        Bundle result = host.getContentResolver().call(ReceiptProvider.URI, operation, id, null);
        if (result == null) throw new IllegalStateException("Lost test observer");
        return result;
    }

    private JSONObject launchAndFinish(String name, Runnable action) throws Exception {
        JSONObject page = new JSONObject().put("case", name);
        String id = UUID.randomUUID().toString();
        observe("prepare", id);
        try {
            action.run();
            Bundle result = observe("read", id);
            for (String key : result.keySet()) page.put(key, result.get(key));
        } finally {
            page.put("closed", observe("finish", id).getBoolean("closed"));
        }
        if (!page.getBoolean("closed")) throw new IllegalStateException("Activity did not close: " + name);
        return page;
    }

    private static String reject(Runnable action) {
        try {
            action.run();
            return "unexpected acceptance";
        } catch (RuntimeException failure) {
            return String.valueOf(failure.getMessage());
        }
    }

    public String probe() throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IllegalStateException("Use a script worker");
        int display = screen(host);
        if (display <= 0 || screen(plugin) != display) throw new IllegalStateException("Wrong SDK display");
        JSONObject report = new JSONObject().put("hostPid", Process.myPid()).put("hostUid", Process.myUid())
                .put("hostDisplay", display).put("pluginDisplay", screen(plugin));
        JSONArray pages = new JSONArray();
        pages.put(launchAndFinish("host launcher", () -> host.startActivity(launcher())));
        pages.put(launchAndFinish("plugin explicit", () -> plugin.startActivity(explicit(), null)));
        pages.put(launchAndFinish("one intent", () -> plugin.getApplicationContext()
                .startActivities(new Intent[]{launcher()}, null)));
        report.put("pages", pages);
        JSONObject rejected = new JSONObject();
        // Never target an unrelated installed application, even on a broken build.
        rejected.put("otherPackage", reject(() -> host.startActivity(new Intent()
                .setClassName("org.aijsprobe.missing", "org.aijsprobe.missing.Main"))));
        rejected.put("otherActivity", reject(() -> plugin.startActivity(new Intent()
                .setClassName(PKG, PKG + ".Missing"))));
        rejected.put("extras", reject(() -> host.startActivity(explicit().putExtra("probe", true))));
        Bundle options = new Bundle();
        options.putBoolean("option", true);
        rejected.put("options", reject(() -> plugin.startActivity(launcher(), options)));
        rejected.put("data", reject(() -> host.startActivity(explicit().setData(Uri.parse("probe:unused")))));
        rejected.put("multiple", reject(() -> plugin.startActivities(new Intent[]{launcher(), explicit()})));
        return report.put("rejected", rejected).toString();
    }
}
