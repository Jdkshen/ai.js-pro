package com.stardust.autojs;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;

import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;

import com.stardust.app.OnActivityResultDelegate;
import com.stardust.app.SimpleActivityLifecycleCallbacks;
import com.stardust.autojs.core.accessibility.AccessibilityBridge;
import com.stardust.autojs.core.console.GlobalConsole;
import com.stardust.autojs.core.console.ConsoleImpl;
import com.stardust.autojs.core.image.capture.ScreenCaptureRequestActivity;
import com.stardust.autojs.core.image.capture.ScreenCaptureRequester;
import com.stardust.autojs.core.record.accessibility.AccessibilityActionRecorder;
import com.stardust.autojs.core.util.Shell;
import com.stardust.autojs.engine.Node24JavaScriptEngine;
import com.stardust.autojs.engine.QuickJsJavaScriptEngine;
import com.stardust.autojs.engine.RhinoEngineLoader;
import com.stardust.autojs.engine.RootAutomatorEngine;
import com.stardust.autojs.engine.ScriptEngineManager;
import com.stardust.autojs.runtime.ScriptRuntime;
import com.stardust.autojs.runtime.accessibility.AccessibilityConfig;
import com.stardust.autojs.runtime.api.AppUtils;
import com.stardust.autojs.script.AutoFileSource;
import com.stardust.autojs.script.JavaScriptSource;
import com.stardust.util.ResourceMonitor;
import com.stardust.util.ScreenMetrics;
import com.stardust.util.UiHandler;
import com.stardust.autojs.core.activity.ActivityInfoProvider;
import com.stardust.view.accessibility.AccessibilityNotificationObserver;
import com.stardust.view.accessibility.AccessibilityService;
import com.stardust.view.accessibility.LayoutInspector;


/**
 * Created by Stardust on 2017/11/29.
 */

public abstract class AutoJs {

    private final AccessibilityActionRecorder mAccessibilityActionRecorder = new AccessibilityActionRecorder();
    private final AccessibilityNotificationObserver mNotificationObserver;
    private ScriptEngineManager mScriptEngineManager;
    private final LayoutInspector mLayoutInspector;
    private final Context mContext;
    private final Application mApplication;
    private final UiHandler mUiHandler;
    private final AppUtils mAppUtils;
    private final ActivityInfoProvider mActivityInfoProvider;
    // The delegate runs in the accessibility service process. Do not share Activities
    // or initialize another AutoJs instance to report the latest observed class.
    private static volatile java.lang.ref.WeakReference<ActivityInfoProvider> installedInfo =
            new java.lang.ref.WeakReference<>(null);

    public static String latestObservedActivity() {
        ActivityInfoProvider info = installedInfo.get();
        String name = info == null ? null : info.getLatestActivity();
        return name == null || name.isEmpty() ? null : name;
    }
    private final ScriptEngineService mScriptEngineService;
    private final GlobalConsole mGlobalConsole;


    protected AutoJs(final Application application) {
        com.stardust.autojs.core.floaty.RuntimeFloatyService.installRouting();
        com.stardust.autojs.runtime.api.remote.ScriptAutomationBootstrap.install(application);
        mContext = application.getApplicationContext();
        mApplication = application;
        mLayoutInspector = new LayoutInspector(mContext);
        mUiHandler = new UiHandler(mContext);
        mAppUtils = createAppUtils(mContext);
        mGlobalConsole = createGlobalConsole();
        mNotificationObserver = new AccessibilityNotificationObserver(mContext);
        mActivityInfoProvider = new ActivityInfoProvider(mContext);
        mScriptEngineService = buildScriptEngineService();
        ScriptEngineService.setInstance(mScriptEngineService);
        init();
    }

    protected AppUtils createAppUtils(Context context) {
        return new AppUtils(mContext);
    }

    protected GlobalConsole createGlobalConsole() {
        return new GlobalConsole(mUiHandler);
    }

    protected void init() {
        addAccessibilityServiceDelegates();
        registerActivityLifecycleCallbacks();
        ResourceMonitor.setExceptionCreator(resource -> {
            Exception exception = RhinoEngineLoader.wrapExceptionIfNeeded(
                    new ResourceMonitor.UnclosedResourceException(resource));
            exception.fillInStackTrace();
            return exception;
        });
        ResourceMonitor.setUnclosedResourceDetectedHandler(detectedException -> mGlobalConsole.error(detectedException));
    }

    public abstract void ensureAccessibilityServiceEnabled();

    protected Application getApplication() {
        return mApplication;
    }

    public ScriptEngineManager getScriptEngineManager() {
        return mScriptEngineManager;
    }

    protected ScriptEngineService buildScriptEngineService() {
        initScriptEngineManager();
        return new ScriptEngineServiceBuilder()
                .uiHandler(mUiHandler)
                .globalConsole(mGlobalConsole)
                .engineManger(mScriptEngineManager)
                .build();
    }

    protected void initScriptEngineManager() {
        mScriptEngineManager = new ScriptEngineManager(mContext);
        if (RhinoEngineLoader.initialize(mContext)) {
            mScriptEngineManager.registerEngine(JavaScriptSource.ENGINE_RHINO, () -> {
                com.stardust.autojs.engine.JavaScriptEngine engine = RhinoEngineLoader.create(mContext);
                engine.setRuntime(createRuntime());
                return engine;
            });
        }
        mScriptEngineManager.registerEngine(JavaScriptSource.ENGINE_QUICKJS, () -> {
            QuickJsJavaScriptEngine engine = new QuickJsJavaScriptEngine();
            engine.setRuntime(createRuntime());
            return engine;
        });
        mScriptEngineManager.registerEngine(JavaScriptSource.ENGINE_NODE24, () -> {
            Node24JavaScriptEngine engine = new Node24JavaScriptEngine(mContext);
            engine.setRuntime(createRuntime());
            return engine;
        });
        mScriptEngineManager.registerEngine(AutoFileSource.ENGINE, () -> new RootAutomatorEngine(mContext));
    }

    protected ScriptRuntime createRuntime() {
        return new ScriptRuntime.Builder()
                .setConsole(new ConsoleImpl(mUiHandler, mGlobalConsole))
                .setScreenCaptureRequester(new ScreenCaptureRequesterImpl())
                .setAccessibilityBridge(new AccessibilityBridgeImpl(mUiHandler))
                .setUiHandler(mUiHandler)
                .setAppUtils(mAppUtils)
                .setEngineService(mScriptEngineService)
                .setShellSupplier(() -> new Shell(mContext, true)).build();
    }

    protected void registerActivityLifecycleCallbacks() {
        getApplication().registerActivityLifecycleCallbacks(new SimpleActivityLifecycleCallbacks() {

            @Override
            public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
                ScreenMetrics.initIfNeeded(activity);
                mAppUtils.setCurrentActivity(activity);
                mAppUtils.setTopActivity(activity);
            }

            @Override
            public void onActivityStarted(Activity activity) {
                mAppUtils.setTopActivity(activity);
            }

            @Override
            public void onActivityPaused(Activity activity) {
                mAppUtils.setCurrentActivity(null);
            }

            @Override
            public void onActivityResumed(Activity activity) {
                mAppUtils.setCurrentActivity(activity);
                mAppUtils.setTopActivity(activity);
            }

            @Override
            public void onActivityDestroyed(Activity activity) {
                // 与 Pro 一致：top activity 只在其自身被销毁时清空（重叠切换/透明 Activity 不影响）
                if (mAppUtils.getTopActivity() == activity) {
                    mAppUtils.setTopActivity(null);
                }
            }
        });
    }


    private void addAccessibilityServiceDelegates() {
        AccessibilityService.Companion.addDelegate(100, mActivityInfoProvider);
        installedInfo = new java.lang.ref.WeakReference<>(mActivityInfoProvider);
        AccessibilityService.Companion.addDelegate(200, mNotificationObserver);
        AccessibilityService.Companion.addDelegate(300, mAccessibilityActionRecorder);
    }

    public AccessibilityActionRecorder getAccessibilityActionRecorder() {
        return mAccessibilityActionRecorder;
    }

    public AppUtils getAppUtils() {
        return mAppUtils;
    }

    public UiHandler getUiHandler() {
        return mUiHandler;
    }

    public LayoutInspector getLayoutInspector() {
        return mLayoutInspector;
    }

    public GlobalConsole getGlobalConsole() {
        return mGlobalConsole;
    }

    public ScriptEngineService getScriptEngineService() {
        return mScriptEngineService;
    }

    public ActivityInfoProvider getInfoProvider() {
        return mActivityInfoProvider;
    }


    public abstract void waitForAccessibilityServiceEnabled();

    protected AccessibilityConfig createAccessibilityConfig() {
        return new AccessibilityConfig();
    }

    private class AccessibilityBridgeImpl extends AccessibilityBridge {

        public AccessibilityBridgeImpl(UiHandler uiHandler) {
            super(mContext, createAccessibilityConfig(), uiHandler);
        }

        @Override
        public void ensureServiceEnabled() {
            if (requestAccessibilityIfNeeded()) return;
            AutoJs.this.ensureAccessibilityServiceEnabled();
        }

        @Override
        public void waitForServiceEnabled() {
            if (requestAccessibilityIfNeeded()) return;
            AutoJs.this.waitForAccessibilityServiceEnabled();
        }

        @Nullable
        @Override
        public AccessibilityService getService() {
            return AccessibilityService.Companion.getInstance();
        }

        @Override
        public ActivityInfoProvider getInfoProvider() {
            return mActivityInfoProvider;
        }

        @Override
        public AccessibilityNotificationObserver getNotificationObserver() {
            return mNotificationObserver;
        }

    }

    private class ScreenCaptureRequesterImpl extends ScreenCaptureRequester.AbstractScreenCaptureRequester {

        @Override
        public void setOnActivityResultCallback(Callback callback) {
            super.setOnActivityResultCallback((result, data) -> {
                mResult = data;
                callback.onRequestResult(result, data);
            });
        }

        @RequiresApi(api = Build.VERSION_CODES.LOLLIPOP)
        @Override
        public void request() {
            Callback result = callbackForRequest();
            ScreenCaptureRequestActivity.request(mContext, result);
        }
    }
}
