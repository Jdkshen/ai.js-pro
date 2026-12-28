package com.jdkshen.aijspro.autojs;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import androidx.localbroadcastmanager.content.LocalBroadcastManager;

import com.stardust.autojs.core.console.GlobalConsole;
import com.stardust.autojs.runtime.ScriptRuntime;
import com.stardust.autojs.runtime.accessibility.AccessibilityConfig;
import com.stardust.autojs.runtime.api.AppUtils;

import com.jdkshen.aijspro.BuildConfig;
import com.jdkshen.aijspro.external.fileprovider.AppFileProvider;
import com.jdkshen.aijspro.pluginclient.DevPluginService;
import com.jdkshen.aijspro.ui.floating.FloatyWindowManger;
import com.jdkshen.aijspro.ui.floating.FullScreenFloatyWindow;
import com.jdkshen.aijspro.ui.floating.layoutinspector.LayoutBoundsFloatyWindow;
import com.jdkshen.aijspro.ui.floating.layoutinspector.LayoutHierarchyFloatyWindow;
import com.jdkshen.aijspro.ui.floating.layoutinspector.LayoutInspectorDiagnostics;
import com.jdkshen.aijspro.ui.log.LogActivity;
import com.jdkshen.aijspro.ui.settings.SettingsActivity;

import com.stardust.view.accessibility.LayoutInspector;
import com.stardust.view.accessibility.NodeInfo;

import com.jdkshen.aijspro.tool.AccessibilityServiceTool;


/**
 * Created by Stardust on 2017/4/2.
 */

public class AutoJs extends com.stardust.autojs.AutoJs {

    private static AutoJs instance;

    public static AutoJs getInstance() {
        return instance;
    }


    public synchronized static void initInstance(Application application) {
        if (instance != null) {
            return;
        }
        instance = new AutoJs(application);
    }

    private interface LayoutInspectFloatyWindow {
        FullScreenFloatyWindow create(NodeInfo nodeInfo);
    }

    private BroadcastReceiver mLayoutInspectBroadcastReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            LayoutInspectFloatyWindow factory;
            if (LayoutBoundsFloatyWindow.class.getName().equals(action)) {
                factory = LayoutBoundsFloatyWindow::new;
            } else if (LayoutHierarchyFloatyWindow.class.getName().equals(action)) {
                factory = LayoutHierarchyFloatyWindow::new;
            } else return;
            if (AccessibilityServiceTool.isConnected(context)) capture(factory);
            else com.jdkshen.aijspro.tool.AccessibilityConsentHost.forTool(context,
                    "布局分析", () -> capture(factory), () -> {});
        }
    };

    private AutoJs(final Application application) {
        super(application);
        getScriptEngineService().registerGlobalScriptExecutionListener(new ScriptExecutionGlobalListener());
        IntentFilter intentFilter = new IntentFilter();
        intentFilter.addAction(LayoutBoundsFloatyWindow.class.getName());
        intentFilter.addAction(LayoutHierarchyFloatyWindow.class.getName());
        LocalBroadcastManager.getInstance(application).registerReceiver(mLayoutInspectBroadcastReceiver, intentFilter);
    }

    private void capture(LayoutInspectFloatyWindow window) {
        LayoutInspector inspector = getLayoutInspector();
        LayoutInspector.CaptureAvailableListener listener = new LayoutInspector.CaptureAvailableListener() {
            @Override
            public void onCaptureAvailable(NodeInfo capture) {
                inspector.removeCaptureAvailableListener(this);
                if (capture == null) {
                    LayoutInspectorDiagnostics.show(getApplication(), inspector);
                    return;
                }
                getUiHandler().post(() ->
                        FloatyWindowManger.addWindow(getApplication().getApplicationContext(), window.create(capture))
                );
            }
        };
        inspector.addCaptureAvailableListener(listener);
        if (!inspector.captureCurrentWindow()) {
            listener.onCaptureAvailable(null);
        }
    }

    @Override
    protected AppUtils createAppUtils(Context context) {
        return new AppUtils(context, AppFileProvider.AUTHORITY);
    }

    @Override
    protected GlobalConsole createGlobalConsole() {
        return new GlobalConsole(getUiHandler()) {
            @Override
            public String printlnAt(int level, CharSequence charSequence, long time, String source) {
                // Both direct println calls and the unified multi-process console use this entry.
                String log = super.printlnAt(level, charSequence, time, source);
                DevPluginService.getInstance().log(log);
                return log;
            }
        };
    }

    public void ensureAccessibilityServiceEnabled() {
        new com.stardust.autojs.core.accessibility.AccessibilityRequest.Session()
                .requestIfNeeded(getApplication(), "自动化操作", 60000L);
    }

    @Override
    public void waitForAccessibilityServiceEnabled() {
        ensureAccessibilityServiceEnabled();
    }

    @Override
    protected AccessibilityConfig createAccessibilityConfig() {
        AccessibilityConfig config = super.createAccessibilityConfig();
        if (BuildConfig.CHANNEL.equals("coolapk")) {
            config.addWhiteList("com.coolapk.market");
        }
        return config;
    }

    @Override
    protected ScriptRuntime createRuntime() {
        ScriptRuntime runtime = super.createRuntime();
        runtime.putProperty("class.settings", SettingsActivity.class);
        runtime.putProperty("class.console", LogActivity.class);
        runtime.putProperty("broadcast.inspect_layout_bounds", LayoutBoundsFloatyWindow.class.getName());
        runtime.putProperty("broadcast.inspect_layout_hierarchy", LayoutHierarchyFloatyWindow.class.getName());
        // AI.js Pro 的 $work_manager（定时任务）：实现类在 app 模块，引擎 init.js 负责暴露成全局变量
        runtime.putProperty("work_manager", new com.jdkshen.aijspro.autojs.api.timing.WorkManagerModule());
        // AI.js Pro 的 $settings（应用设置开关，PDF §2.28）
        runtime.putProperty("settings", com.stardust.autojs.core.pref.ScriptSettings.getHost());
        return runtime;
    }

}
