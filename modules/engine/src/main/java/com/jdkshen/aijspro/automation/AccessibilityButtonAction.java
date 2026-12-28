package com.jdkshen.aijspro.automation;

import android.accessibilityservice.AccessibilityService;
import android.content.ComponentName;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.List;

/** Floating navigation on some systems exposes a SystemUI button but no global action 11. */
final class AccessibilityButtonAction {
    private static final String TARGETS = "accessibility_button_targets";

    private AccessibilityButtonAction() {}

    static boolean perform(AccessibilityService service, long deadline) {
        final int action = AccessibilityService.GLOBAL_ACTION_ACCESSIBILITY_BUTTON;
        try {
            String target = Settings.Secure.getString(service.getContentResolver(), TARGETS);
            if (target == null || target.trim().isEmpty()) return false;
            for (AccessibilityNodeInfo.AccessibilityAction item : service.getSystemActions()) {
                if (item.getId() == action) return service.performGlobalAction(action);
            }
            // The button mode setting is private on Android 12+. Match the real visible
            // SystemUI menu, never infer the user's selected navigation mode.
            if (target.contains(":")) return false;
            ComponentName component = ComponentName.unflattenFromString(target);
            if (component == null) return false;
            PackageManager pm = service.getPackageManager();
            CharSequence label;
            try {
                label = pm.getActivityInfo(component, 0).loadLabel(pm);
            } catch (PackageManager.NameNotFoundException missing) {
                label = pm.getServiceInfo(component, 0).loadLabel(pm);
            }
            if (label == null || label.length() == 0) return false;
            List<AccessibilityWindowInfo> windows = service.getWindows();
            if (windows == null) return false;
            try {
                AccessibilityNodeInfo match = null;
                try {
                    for (AccessibilityWindowInfo window : windows) {
                        if (window.getType() != AccessibilityWindowInfo.TYPE_SYSTEM
                                || window.getDisplayId() != 0) continue;
                        if (SystemClock.uptimeMillis() >= deadline) return false;
                        AccessibilityNodeInfo node = singleButton(window);
                        if (node == null) continue;
                        if (match != null) {
                            node.recycle();
                            return false;
                        }
                        match = node;
                    }
                    return match != null && match.refresh() && match.isVisibleToUser()
                            && match.isEnabled() && match.isClickable()
                            && android.text.TextUtils.equals(label, match.getContentDescription())
                            && target.equals(Settings.Secure.getString(service.getContentResolver(), TARGETS))
                            && SystemClock.uptimeMillis() < deadline
                            && match.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                } finally {
                    if (match != null) match.recycle();
                }
            } finally {
                for (AccessibilityWindowInfo window : windows) window.recycle();
            }
        } catch (PackageManager.NameNotFoundException | SecurityException | IllegalStateException unavailable) {
            return false;
        }
    }

    // Reject ambiguous menus. Never click by coordinates or search an app window by label.
    private static AccessibilityNodeInfo singleButton(AccessibilityWindowInfo window) {
        AccessibilityNodeInfo node = window.getRoot();
        try {
            for (int level = 0; node != null && level <= 2; level++) {
                if (!"com.android.systemui".equals(String.valueOf(node.getPackageName()))
                        || node.getChildCount() != 1) return null;
                boolean menu = level == 2;
                String expected = menu ? "androidx.recyclerview.widget.RecyclerView" : "android.widget.FrameLayout";
                if (!expected.equals(String.valueOf(node.getClassName()))) return null;
                AccessibilityNodeInfo child = node.getChild(0);
                node.recycle();
                node = child;
                if (menu) {
                    if (node == null || !"com.android.systemui".equals(String.valueOf(node.getPackageName()))
                            || !"android.view.ViewGroup".equals(String.valueOf(node.getClassName()))) return null;
                    AccessibilityNodeInfo result = node;
                    node = null;
                    return result;
                }
            }
            return null;
        } finally {
            if (node != null) node.recycle();
        }
    }
}
