package com.stardust.autojs.core.accessibility;

import android.app.ActivityManager;
import android.app.AppOpsManager;
import android.content.Context;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import com.stardust.app.AppOpsKt;
import com.stardust.automator.UiObject;
import com.stardust.autojs.runtime.accessibility.AccessibilityConfig;
import com.stardust.autojs.runtime.exception.ScriptException;
import com.stardust.util.IntentUtil;
import com.stardust.util.UiHandler;
import com.stardust.autojs.core.activity.ActivityInfoProvider;
import com.stardust.view.accessibility.AccessibilityNotificationObserver;
import com.stardust.view.accessibility.AccessibilityService;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;


/**
 * Created by Stardust on 2017/4/2.
 */

public abstract class AccessibilityBridge {

    public interface WindowFilter {
        boolean filter(AccessibilityWindowInfo info);
    }

    public static final int MODE_NORMAL = 0;
    public static final int MODE_FAST = 1;

    public static final int FLAG_FIND_ON_UI_THREAD = 1;
    public static final int FLAG_USE_USAGE_STATS = 2;
    public static final int FLAG_USE_SHELL = 4;

    private int mMode = MODE_NORMAL;
    private int mFlags = 0;
    private final AccessibilityConfig mConfig;
    private volatile WindowFilter mWindowFilter;
    private final UiHandler mUiHandler;
    private final Context mContext;
    private volatile AccessibilityRequest.Session requestSession;
    private java.util.function.Supplier<String> scriptLabel;

    public AccessibilityBridge(Context context, AccessibilityConfig config, UiHandler uiHandler) {
        mConfig = config;
        mUiHandler = uiHandler;
        mConfig.seal();
        mContext = context;
    }

    public abstract void ensureServiceEnabled();

    public abstract void waitForServiceEnabled();

    public final void bindAccessibilityRequest(AccessibilityRequest.Session session,
                                               java.util.function.Supplier<String> label) {
        if (requestSession != null) throw new IllegalStateException("脚本已绑定无障碍请求");
        scriptLabel = label;
        requestSession = session;
    }

    /** Called only for operations requiring the service. getService() stays observational. */
    public final boolean requestAccessibilityIfNeeded() {
        if (scriptDisplayId > 0) {
            if (getService() == null) {
                throw new ScriptException("虚拟屏脚本需要无障碍服务，请先在侧栏开启后重试");
            }
            return true;
        }
        if (requestSession == null) return false;
        String label = scriptLabel.get();
        return requestSession.requestIfNeeded(mContext,
                label == null || label.trim().isEmpty() ? "脚本" : label, 60000L);
    }

    protected final boolean isDisplayScript() { return scriptDisplayId > 0; }

    @Nullable
    private AccessibilityService serviceForNodes() {
        AccessibilityService service = getService();
        if (service == null && !isDisplayScript() && requestAccessibilityIfNeeded()) return getService();
        return service;
    }

    public void post(Runnable r) {
        mUiHandler.post(r);
    }

    @Nullable
    public abstract AccessibilityService getService();

    private int scriptDisplayId = -1;
    private kotlin.jvm.functions.Function2<Integer, Integer, Boolean> nodeClicker;

    public void setCoordinateClicker(kotlin.jvm.functions.Function2<Integer, Integer, Boolean> clicker) {
        nodeClicker = clicker;
    }

    public UiObject bindNode(UiObject node) {
        if (node != null) node.setBoundClicker(nodeClicker);
        return node;
    }

    public void setScriptDisplayId(int displayId) {
        if (displayId <= 0) throw new IllegalArgumentException("VD_INVALID_DISPLAY");
        scriptDisplayId = displayId;
    }

    private AccessibilityNodeInfo firstDisplayRoot() {
        List<AccessibilityNodeInfo> roots = windowRoots();
        return roots.isEmpty() ? null : roots.get(0);
    }

    public List<AccessibilityNodeInfo> windowRoots() {
        AccessibilityService service = serviceForNodes();
        if (service == null)
            return Collections.emptyList();
        ArrayList<AccessibilityNodeInfo> roots = new ArrayList<>();
        if (scriptDisplayId > 0) {
            if (Build.VERSION.SDK_INT < 30) return roots;
            List<AccessibilityWindowInfo> windows = service.getWindowsOnAllDisplays().get(scriptDisplayId);
            if (windows == null) return roots;
            WindowFilter selected = mWindowFilter;
            for (AccessibilityWindowInfo window : windows) {
                if (window.getDisplayId() != scriptDisplayId || (selected != null && !selected.filter(window))) continue;
                AccessibilityNodeInfo root = window.getRoot();
                if (root != null) roots.add(root);
                if (selected == null && !roots.isEmpty()) break;
            }
            return roots;
        }
        WindowFilter filter = mWindowFilter;
        if (filter != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            for (AccessibilityWindowInfo window : service.getWindows()) {
                if (filter.filter(window)) {
                    AccessibilityNodeInfo root = window.getRoot();
                    if (root != null) {
                        roots.add(root);
                    }
                }
            }
            return roots;
        }
        if ((mMode & MODE_FAST) != 0) {
            return Collections.singletonList(service.fastRootInActiveWindow());
        }
        return Collections.singletonList(service.getRootInActiveWindow());
    }

    @Nullable
    public AccessibilityNodeInfo getRootInCurrentWindow() {
        if (scriptDisplayId > 0) return firstDisplayRoot();
        AccessibilityService service = serviceForNodes();
        if (service == null)
            return null;
        WindowFilter filter = mWindowFilter;
        if (filter != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            for (AccessibilityWindowInfo window : service.getWindows()) {
                if (filter.filter(window)) {
                    return window.getRoot();
                }
            }
            return null;
        }
        if ((mMode & MODE_FAST) != 0) {
            return service.fastRootInActiveWindow();
        }
        return service.getRootInActiveWindow();
    }

    public AccessibilityNodeInfo getRootInActiveWindow() {
        if (scriptDisplayId > 0) return firstDisplayRoot();
        AccessibilityService service = serviceForNodes();
        if (service == null)
            return null;
        if ((mMode & MODE_FAST) != 0) {
            return service.fastRootInActiveWindow();
        }
        return service.getRootInActiveWindow();
    }

    public void setWindowFilter(WindowFilter windowFilter) {
        mWindowFilter = windowFilter;
    }

    /**
     * PDF §2.1.4 `auto.clearCache()`：清空无障碍缓存。
     * 控件已经出现在屏幕上、但选择器始终找不到时，通常是服务缓存（fastRootInActiveWindow）没刷新。
     */
    public void clearCache() {
        AccessibilityService service = AccessibilityService.Companion.getInstance();
        if (service != null) {
            service.clearNodeCache();
        }
    }

    public abstract ActivityInfoProvider getInfoProvider();

    public void setMode(int mode) {
        mMode = mode;
    }

    public int getFlags() {
        return mFlags;
    }

    public void setFlags(int flags) {
        mFlags = flags;
        if ((mFlags & FLAG_USE_USAGE_STATS) != 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            if (!AppOpsKt.isOpPermissionGranted(mContext, AppOpsManager.OPSTR_GET_USAGE_STATS)) {
                IntentUtil.requestAppUsagePermission(mContext);
                throw new SecurityException("没有\"查看使用情况\"权限");
            }
        }
        getInfoProvider().setUseUsageStats((mFlags & FLAG_USE_USAGE_STATS) != 0);
        getInfoProvider().setUseShell((mFlags & FLAG_USE_SHELL) != 0);
    }

    @NonNull
    public abstract AccessibilityNotificationObserver getNotificationObserver();

    public AccessibilityConfig getConfig() {
        return mConfig;
    }
}
