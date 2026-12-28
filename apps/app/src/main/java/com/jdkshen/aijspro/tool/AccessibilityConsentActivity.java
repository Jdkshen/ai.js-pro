package com.jdkshen.aijspro.tool;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.RemoteException;
import android.provider.Settings;
import android.view.WindowManager;

import static com.jdkshen.aijspro.tool.AccessibilityConsentHost.*;

/** Non-exported, local confirmation shared by script processes. No remembered consent. */
public final class AccessibilityConsentActivity extends Activity {
    private static final int OPEN_SETTINGS = 33;
    private static boolean showing;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean ownsDialog;
    private IAccessibilityConsent channel;
    private AlertDialog dialog;
    private int decision = REFUSED;

    private final Runnable checkPending = new Runnable() {
        @Override public void run() {
            if (isFinishing()) return;
            if (!pending()) finish();
            else handler.postDelayed(this, 500L);
        }
    };

    private boolean pending() {
        try {
            return channel != null && channel.pending();
        } catch (RemoteException ended) {
            return false;
        }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        Bundle extras = getIntent().getExtras();
        channel = extras == null ? null : IAccessibilityConsent.Stub.asInterface(extras.getBinder(CHANNEL));
        if (state != null || !pending() || showing) {
            if (showing) decision = BUSY;
            finish();
            return;
        }
        showing = ownsDialog = true;
        String source = getIntent().getStringExtra("source");
        if (source == null || source.isEmpty()) source = "当前操作";
        boolean quick = AccessibilityServiceTool.hasSecureSettingsPermission()
                || AccessibilityServiceTool.accessibilityAdbOnDemand(this)
                || (AccessibilityServiceTool.isShizukuAvailable() && AccessibilityServiceTool.hasShizukuPermission());
        source = source.replaceAll("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]", " ").trim();
        if (source.length() > 64) source = source.substring(0, 63) + "…";
        String message = "请求来源「" + source + "」\n开启后，AI.js Pro 和运行中的脚本可以读取屏幕内容、执行点击和输入。"
                + "请仅在信任当前操作时允许。\n\n"
                + (quick ? "将使用已有授权开启，必要时连接已配对的内置 ADB。可随时在系统设置中关闭。"
                : "请在系统设置中开启 AI.js Pro 无障碍服务，然后返回。");
        dialog = new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("开启无障碍服务？").setMessage(message)
                .setNegativeButton("取消", (d, w) -> finish())
                .setOnCancelListener(d -> finish())
                .setPositiveButton(quick ? "同意并开启" : "去系统设置", (d, w) -> {
                    if (!pending()) { finish(); return; }
                    if (quick) {
                        decision = ALLOW;
                        finish();
                    } else {
                        try {
                            startActivityForResult(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), OPEN_SETTINGS);
                        } catch (RuntimeException unavailable) {
                            decision = UNAVAILABLE;
                            finish();
                        }
                    }
                }).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
        handler.postDelayed(checkPending, 500L);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == OPEN_SETTINGS) {
            decision = SETTINGS;
            finish();
        }
    }

    @Override protected void onDestroy() {
        handler.removeCallbacks(checkPending);
        if (dialog != null) dialog.dismiss();
        if (ownsDialog) showing = false;
        super.onDestroy();
        // Respond only once the confirmation window is gone.
        try {
            if (channel != null) channel.respond(decision);
        } catch (RemoteException ignored) { /* The requester has already stopped. */ }
    }
}
