package com.jdkshen.aijspro.ui.floating.layoutinspector;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;

import com.afollestad.materialdialogs.MaterialDialog;
import com.jdkshen.aijspro.R;
import com.jdkshen.aijspro.tool.AccessibilityServiceTool;
import com.jdkshen.aijspro.ui.floating.FloatingUiStyle;
import com.stardust.app.DialogUtils;
import com.stardust.util.ClipboardUtil;
import com.stardust.view.accessibility.LayoutInspector;

/** Displays the last capture report without collecting node text. */
public final class LayoutInspectorDiagnostics {
    private static java.lang.ref.WeakReference<MaterialDialog> sDialog = new java.lang.ref.WeakReference<>(null);

    private LayoutInspectorDiagnostics() {}

    public static void show(Context context, LayoutInspector inspector) {
        show(context, inspector, null);
    }

    public static void show(Context context, LayoutInspector inspector, Runnable onDismiss) {
        show(context, inspector, onDismiss, false);
    }

    public static void showCaptureFailure(Context context, LayoutInspector inspector, Runnable onDismiss) {
        show(context, inspector, onDismiss, true);
    }

    private static void show(Context context, LayoutInspector inspector, Runnable onDismiss, boolean captureFailed) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            new Handler(Looper.getMainLooper()).post(() -> show(context, inspector, onDismiss, captureFailed));
            return;
        }
        MaterialDialog previous = sDialog.get();
        if (previous != null) previous.dismiss();
        final String report = inspector.getCaptureLog();
        Context themed = FloatingUiStyle.context(context);
        boolean needsPermission = captureFailed && !AccessibilityServiceTool.isAccessibilityServiceEnabled(context);
        String content = report;
        if (captureFailed) {
            int message = needsPermission ? R.string.text_need_to_enable_accessibility_service
                    : R.string.text_layout_inspector_capture_failed;
            content = themed.getString(message) + "\n\n" + report;
        }
        MaterialDialog.Builder builder = FloatingUiStyle.dialogBuilder(themed)
                .title(captureFailed ? R.string.text_layout_inspector_unavailable : R.string.text_layout_inspector_diagnostics)
                .content(content)
                .positiveText(R.string.text_layout_inspector_copy_log)
                .negativeText("关闭")
                .onPositive((d, which) -> {
                    ClipboardUtil.setClip(themed, report);
                    Toast.makeText(themed, R.string.text_already_copy_to_clip, Toast.LENGTH_SHORT).show();
                })
                .dismissListener(d -> {
                    if (sDialog.get() == d) sDialog.clear();
                    if (onDismiss != null) onDismiss.run();
                });
        if (needsPermission) {
            builder.neutralText(R.string.text_accessibility_settings).onNeutral((d, which) -> {
                try {
                    themed.startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (RuntimeException failure) {
                    Toast.makeText(themed, R.string.text_need_to_enable_accessibility_service, Toast.LENGTH_SHORT).show();
                }
            });
        }
        MaterialDialog dialog = builder.build();
        if (dialog.getContentView() != null) {
            dialog.getContentView().setTextIsSelectable(true);
            dialog.getContentView().setTextSize(FloatingUiStyle.BODY_SP);
        }
        sDialog = new java.lang.ref.WeakReference<>(dialog);
        FloatingUiStyle.prepareDialog(dialog);
        FloatingUiStyle.applyDialog(dialog);
        DialogUtils.showDialog(dialog);
    }
}
