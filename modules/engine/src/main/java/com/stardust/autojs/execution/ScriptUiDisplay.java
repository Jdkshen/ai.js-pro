package com.stardust.autojs.execution;

import android.app.Activity;
import android.app.ActivityOptions;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.util.DisplayMetrics;

import java.io.IOException;
import java.io.InputStream;
import android.os.Build;
import android.os.Bundle;
import android.view.Display;
import android.view.View;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.UUID;

/** Private, per-run UI destination. Never redirect another run or an implicit app launch. */
public final class ScriptUiDisplay {
    private static final String FIELD = "_aijsUiDisplay";
    private static final String LAUNCH_WINDOWING_MODE_KEY = "android.activity.windowingMode";
    private static final int WINDOWING_MODE_FULLSCREEN = 1;
    private final int id;
    private final String runId;
    /** Host task run that owns this display. Child runs inherit it; action() stays per run. */
    private final String authRunId;

    public ScriptUiDisplay(int id, String runId) {
        this(id, runId, runId);
    }

    /** @param runId attach identity of this execution; @param authRunId live host run owning the display. */
    public ScriptUiDisplay(int id, String runId, String authRunId) {
        if (id <= Display.DEFAULT_DISPLAY || !uuid(runId) || !uuid(authRunId)) {
            throw new IllegalArgumentException("无效的脚本虚拟屏目标");
        }
        this.id = id;
        this.runId = runId;
        this.authRunId = authRunId;
    }

    private static boolean uuid(String value) {
        if (value == null) return false;
        try {
            return UUID.fromString(value).toString().equals(value);
        } catch (IllegalArgumentException malformed) {
            return false;
        }
    }

    /** A child execution targets the same display under the parent run's authority. */
    public ScriptUiDisplay forChild() {
        return new ScriptUiDisplay(id, UUID.randomUUID().toString(), authRunId);
    }

    /** One-shot handle for an already display-bound node (RemoteUiObject.clickCenter). */
    public static ScriptUiDisplay forDisplay(int id, String authRunId) {
        return new ScriptUiDisplay(id, UUID.randomUUID().toString(), authRunId);
    }

    public String action(Context context) {
        return context.getPackageName() + ".SCRIPT_UI_ATTACHED." + runId;
    }

    public static ScriptUiDisplay read(JSONObject envelope) throws JSONException {
        if (!envelope.has(FIELD)) return null;
        JSONObject target = envelope.getJSONObject(FIELD);
        String runId = target.getString("runId");
        String auth = target.optString("authRunId", "");
        return new ScriptUiDisplay(target.getInt("displayId"), runId, auth.isEmpty() ? runId : auth);
    }

    public static void write(JSONObject envelope, ScriptUiDisplay target) throws JSONException {
        if (target == null) {
            envelope.remove(FIELD);
        } else {
            envelope.put(FIELD, new JSONObject().put("displayId", target.id)
                    .put("runId", target.runId).put("authRunId", target.authRunId));
        }
    }

    public int getId() { return id; }

    /** Per-execution attach identity (also the attach broadcast suffix). */
    public String getRunId() { return runId; }

    /** The live :script host run whose display is the only target allowed for this execution. */
    public String getAuthRunId() { return authRunId; }

    public Context overlayContext(Context context) {
        Display screen = display(context);
        if (!android.provider.Settings.canDrawOverlays(context)) {
            throw new IllegalStateException("请先在 AI.js Pro 中手动授予悬浮窗权限");
        }
        Context visual = context.createDisplayContext(screen);
        if (Build.VERSION.SDK_INT >= 30) {
            visual = visual.createWindowContext(android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null);
        }
        return visual;
    }

    /** The system toast service can route text to the default display. Keep a short, non-interactive
     * message on the target instead. Only the most recent message of this run is shown. */
    private transient View message;
    private transient Runnable removeMessage;

    public void toast(Context context, String text) {
        Context app = context.getApplicationContext();
        android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());
        ui.post(() -> {
            if (removeMessage != null) removeMessage.run();
            try {
                Context visual = overlayContext(app);
                android.view.WindowManager wm = visual.getSystemService(android.view.WindowManager.class);
                android.widget.TextView label = new android.widget.TextView(visual);
                float density = visual.getResources().getDisplayMetrics().density;
                int inset = Math.round(12 * density);
                label.setPadding(inset * 2, inset, inset * 2, inset);
                label.setMaxWidth(Math.max(1, width(app) - 2 * inset));
                label.setMaxLines(3);
                label.setEllipsize(android.text.TextUtils.TruncateAt.END);
                label.setTextSize(14);
                label.setTextColor(android.graphics.Color.WHITE);
                label.setText(text);
                android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
                bg.setColor(0xeb252631);
                bg.setCornerRadius(inset * 2f);
                label.setBackground(bg);
                android.view.WindowManager.LayoutParams p = new android.view.WindowManager.LayoutParams(
                        -2, -2, android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE |
                        android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                        android.graphics.PixelFormat.TRANSLUCENT);
                p.gravity = android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL;
                p.y = inset * 5;
                p.alpha = .8f;
                p.setTitle("AI.js Pro 虚拟屏提示");
                wm.addView(label, p);
                message = label;
                removeMessage = () -> {
                    if (message != label) return;
                    message = null;
                    removeMessage = null;
                    try { wm.removeViewImmediate(label); } catch (RuntimeException ignored) {}
                };
                ui.postDelayed(removeMessage, 2000);
            } catch (RuntimeException unavailable) {
                android.util.Log.w("ScriptUiDisplay", "Cannot attach message on display " + id, unavailable);
            }
        });
    }

    private Uri provider(Context context) {
        return Uri.parse("content://" + context.getPackageName() + ".vd.script");
    }

    private Bundle call(Context context, String method, String arg, Bundle args) {
        checkAvailable(context);
        return callBound(context, method, arg, args);
    }

    private Bundle callBound(Context context, String method, String arg, Bundle args) {
        args.putInt("displayId", id);
        args.putString("runId", authRunId);
        Bundle reply = context.getContentResolver().call(provider(context), method, arg, args);
        if (reply == null || reply.getInt("displayId", -1) != id) throw new IllegalStateException("VD_DISPLAY_CHANGED");
        return reply;
    }

    private boolean send(Context context, String method, String arg, Bundle args) {
        call(context, method, arg, args);
        return true;
    }

    public String foreground(Context context, boolean activity) {
        String value = call(context, "foreground", null, new Bundle()).getString("component", "");
        android.content.ComponentName top = android.content.ComponentName.unflattenFromString(value);
        if (top == null) return "";
        return activity ? top.getClassName() : top.getPackageName();
    }

    public boolean tap(Context context, int x, int y) {
        Bundle args = new Bundle();
        args.putInt("x", x);
        args.putInt("y", y);
        return send(context, "tap", null, args);
    }

    public boolean swipe(Context context, int x, int y, int toX, int toY, long ms) {
        if (ms < 0 || ms > 60000) throw new IllegalArgumentException("VD_INVALID_DURATION");
        Bundle args = new Bundle();
        args.putInt("x", x);
        args.putInt("y", y);
        args.putInt("toX", toX);
        args.putInt("toY", toY);
        args.putInt("ms", (int) ms);
        return send(context, "swipe", null, args);
    }

    public boolean key(Context context, String key) {
        if (ScriptDisplayKey.fromWire(key) == null) throw new IllegalArgumentException("VD_UNSUPPORTED_KEY");
        return send(context, "key", key, new Bundle());
    }

    public boolean launchComponent(Context context, String component) {
        return send(context, "launchComponent", component, new Bundle());
    }

    public boolean text(Context context, String text) {
        if (text == null || text.length() > 4096) throw new IllegalArgumentException("VD_INVALID_TEXT");
        return send(context, "text", text, new Bundle());
    }

    /** Wait on the script worker only. A stopped execution cancels just its own pointer stream. */
    public boolean gesture(Context context, String strokesJson) {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            throw new IllegalStateException("请在工作线程运行虚拟屏手势，或使用异步手势");
        }
        if (Thread.currentThread().isInterrupted()) throw new IllegalStateException("VD_GESTURE_CANCELLED");
        byte[] bytes = strokesJson.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        if (bytes.length > 512 * 1024) throw new IllegalArgumentException("VD_GESTURE_TOO_LARGE");
        android.os.Binder token = new android.os.Binder();
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<String> outcome = new java.util.concurrent.atomic.AtomicReference<>();
        Bundle request = new Bundle();
        request.putBinder("token", token);
        request.putByteArray("strokes", bytes);
        android.os.ResultReceiver callback = new android.os.ResultReceiver(null) {
            @Override protected void onReceiveResult(int code, Bundle data) {
                outcome.set(code == 0 ? "OK" : data == null ? null : data.getString("error"));
                done.countDown();
            }
        };
        // Only send a platform receiver: the remote service cannot unmarshal a script class.
        android.os.Parcel parcel = android.os.Parcel.obtain();
        try {
            callback.writeToParcel(parcel, 0);
            parcel.setDataPosition(0);
            request.putParcelable("completion", android.os.ResultReceiver.CREATOR.createFromParcel(parcel));
        } finally {
            parcel.recycle();
        }
        try {
            call(context, "gesture", null, request);
            if (!done.await(63, java.util.concurrent.TimeUnit.SECONDS)) {
                throw new IllegalStateException("VD_GESTURE_TIMEOUT");
            }
            if (!"OK".equals(outcome.get())) {
                throw new IllegalStateException(outcome.get() == null ? "VD_GESTURE_FAILED" : outcome.get());
            }
            return true;
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("VD_GESTURE_CANCELLED", stopped);
        } finally {
            if (done.getCount() != 0) {
                Bundle cancel = new Bundle();
                cancel.putBinder("token", token);
                try { call(context, "cancelGesture", null, cancel); }
                catch (RuntimeException ignored) { /* The display may have already gone away. */ }
            }
        }
    }

    public boolean launch(Context context, String packageName) {
        return send(context, "launch", packageName, new Bundle());
    }

    public boolean launchPlugin(Context context, String packageName) {
        return send(context, "launchPlugin", packageName, new Bundle());
    }

    public void launchPluginEntry(Context host, ComponentName entry) {
        Bundle args = new Bundle();
        args.putString("pluginEntry", entry.flattenToString());
        call(host, "launchPlugin", entry.getPackageName(), args);
    }

    android.content.ContentProviderClient openReader(Context context) {
        return context.getContentResolver().acquireUnstableContentProviderClient(provider(context));
    }

    Bundle readStreamFrame(android.content.ContentProviderClient client, Bundle request, Display screen)
            throws android.os.RemoteException {
        // Stream reads already resolved and validated this display for the region.
        // The provider still verifies the live run before and after acquiring pixels.
        if (screen.getDisplayId() != id || !screen.isValid()) throw new IllegalStateException("VD_DISPLAY_CHANGED");
        request.putInt("displayId", id);
        request.putString("runId", authRunId);
        Bundle reply = client.call("frameStream", null, request);
        if (reply == null || reply.getInt("displayId", -1) != id) throw new IllegalStateException("VD_DISPLAY_CHANGED");
        return reply;
    }

    /** Remote pixel data is provisional until the provider confirms run, source and lease. */
    public Bundle captureBound(Context context, boolean raw, String requestId, long startNs,
                               long deadlineNs, boolean trace) {
        Display target = display(context);
        int rotation = target.getRotation();
        Bundle args = new Bundle();
        args.putString("requestId", requestId);
        args.putBoolean("trace", trace);
        args.putLong("startedNs", startNs);
        args.putLong("deadlineNs", deadlineNs);
        try (ScriptFrameSink receipt = new ScriptFrameSink(requestId, raw)) {
            args.putBinder("sink", receipt);
            long sent = android.os.SystemClock.elapsedRealtimeNanos();
            Bundle reply = callBound(context, raw ? "captureIndependent" : "traceScriptFrame", null, args);
            if (trace) reply.putLong("providerNs", android.os.SystemClock.elapsedRealtimeNanos() - sent);
            if (!requestId.equals(reply.getString("requestId")) || !target.isValid()
                    || rotation != target.getRotation()) throw new IllegalStateException("VD_DISPLAY_CHANGED");
            if (!reply.containsKey("error")) receipt.commit(reply, trace);
            return reply;
        }
    }

    public Bitmap capture(Context context) {
        checkAvailable(context);
        Uri frame = provider(context).buildUpon().appendPath(String.valueOf(id))
                .appendQueryParameter("runId", authRunId).build();
        try (InputStream stream = context.getContentResolver().openInputStream(frame)) {
            Bitmap result = stream == null ? null : BitmapFactory.decodeStream(stream);
            if (result == null) throw new IllegalStateException("VD_FRAME_DECODE_FAILED");
            return result;
        } catch (IOException e) {
            throw new IllegalStateException("VD_FRAME_READ_FAILED", e);
        }
    }

    @SuppressWarnings("deprecation")
    public DisplayMetrics metrics(Context context) {
        DisplayMetrics metrics = new DisplayMetrics();
        display(context).getRealMetrics(metrics);
        return metrics;
    }

    public int width(Context context) { return metrics(context).widthPixels; }
    public int height(Context context) { return metrics(context).heightPixels; }

    public void checkAvailable(Context context) { display(context); }

    Display display(Context context) {
        if (Build.VERSION.SDK_INT < 26) throw new IllegalStateException("虚拟屏脚本需要 Android 8.0 及以上");
        DisplayManager manager = (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
        Display display = manager == null ? null : manager.getDisplay(id);
        if (display == null || !display.isValid()) throw new IllegalStateException("虚拟屏已关闭或不可用");
        return display;
    }

    public void launch(Context context, Intent intent) {
        checkAvailable(context);
        if (Build.VERSION.SDK_INT < 26) throw new IllegalStateException("系统不支持定向启动");
        // Do not inherit SINGLE_TOP, CLEAR_TASK or a script's task-reuse flags.
        intent.setFlags((intent.getFlags() & (Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
                | Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
        try {
            Bundle options = ActivityOptions.makeBasic().setLaunchDisplayId(id).toBundle();
            // Match am start --display <id> --windowingMode 1. A display can default
            // to freeform. Setting launch bounds would itself request a freeform task.
            options.putInt(LAUNCH_WINDOWING_MODE_KEY, WINDOWING_MODE_FULLSCREEN);
            context.startActivity(intent, options);
        } catch (SecurityException denied) {
            throw new IllegalStateException("系统不允许在该虚拟屏启动界面脚本", denied);
        }
    }

    @SuppressWarnings("deprecation")
    public void verify(Activity activity) {
        if (activity.getWindowManager().getDefaultDisplay().getDisplayId() != id) {
            throw new IllegalStateException("系统未将脚本界面放到指定虚拟屏，已终止本次启动");
        }
    }

    /** Announce actual content attachment, not submission to the script process. */
    public void confirm(Activity activity, View root) {
        confirm((Context) activity, root);
    }

    public void confirm(Context context, View root) {
        root.post(() -> {
            if (context instanceof Activity && (((Activity) context).isFinishing()
                    || ((Activity) context).isDestroyed())) return;
            Display display = root.getDisplay();
            if (root.isAttachedToWindow() && display != null && display.isValid() && display.getDisplayId() == id) {
                context.sendBroadcast(new Intent(action(context)).setPackage(context.getPackageName())
                        .addFlags(Intent.FLAG_RECEIVER_FOREGROUND).putExtra("displayId", id));
            }
        });
    }
}
