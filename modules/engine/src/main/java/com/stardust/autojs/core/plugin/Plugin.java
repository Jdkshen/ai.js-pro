package com.stardust.autojs.core.plugin;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;

import com.stardust.autojs.rhino.TopLevelScope;
import com.stardust.autojs.runtime.ScriptRuntime;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.LinkedHashSet;
import java.util.Set;

public class Plugin {

    public static class PluginLoadException extends RuntimeException {
        public PluginLoadException(Throwable cause) {
            super(cause);
        }

        public PluginLoadException(String message) {
            super(message);
        }
    }

    private static final String KEY_REGISTRY = "org.autojs.plugin.sdk.registry";

    public static Plugin load(Context context, Context packageContext, ScriptRuntime runtime, TopLevelScope scope) {
        try {
            ApplicationInfo applicationInfo = packageContext.getPackageManager().getApplicationInfo(packageContext.getPackageName(), PackageManager.GET_META_DATA);
            String registryClass = applicationInfo.metaData.getString(KEY_REGISTRY);
            if (registryClass == null) {
                throw new PluginLoadException("no registry in metadata");
            }
            Class<?> pluginClass = Class.forName(registryClass, true, packageContext.getClassLoader());
            Method loadDefault = pluginClass.getMethod("loadDefault", Context.class, Context.class, Object.class, Object.class);
            return Plugin.create(loadDefault.invoke(null, context, packageContext, runtime, scope));
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        } catch (Throwable e) {
            // task-134：裸 printStackTrace 在 release 里只进 stdout（设备上常常看不到）⇒ 改 Log.w，保留异常链。
            android.util.Log.w("Plugin", "public static Plugin load(Context contex failed", e);
            throw new PluginLoadException(e);
        }
    }

    private static Plugin create(Object pluginInstance) {
        if (pluginInstance == null)
            return null;
        return new Plugin(pluginInstance);
    }

    private final Object mPluginInstance;
    private Method mGetVersion;
    private Method mGetScriptDir;
    private String mMainScriptPath;

    public Plugin(Object pluginInstance) {
        mPluginInstance = pluginInstance;
        findMethods(pluginInstance.getClass());
    }

    private void findMethods(Class<?> pluginClass) {
        try {
            mGetVersion = pluginClass.getMethod("getVersion");
        } catch (NoSuchMethodException e) {
            // task-134：裸 printStackTrace 在 release 里只进 stdout（设备上常常看不到）⇒ 改 Log.w，保留异常链。
            android.util.Log.w("Plugin", "private void findMethods(Class pluginCla failed", e);
        }
        try {
            mGetScriptDir = pluginClass.getMethod("getAssetsScriptDir");
        } catch (NoSuchMethodException e) {
            // task-134：裸 printStackTrace 在 release 里只进 stdout（设备上常常看不到）⇒ 改 Log.w，保留异常链。
            android.util.Log.w("Plugin", "private void findMethods(Class pluginCla failed", e);
        }
    }

    /** Both JS bridges expose the SDK's instance methods alongside the handle API.
     * Leave overload dispatch to each engine's Java bridge. */
    public String[] getPluginMethodNames() {
        Set<String> names = new LinkedHashSet<>();
        Method[] methods;
        try {
            methods = mPluginInstance.getClass().getMethods();
        } catch (LinkageError | SecurityException unavailable) {
            // Optional type missing from an SDK signature. The handle API may still work.
            android.util.Log.w("Plugin", "无法枚举插件方法，保留 unwrap 接口", unavailable);
            return new String[0];
        }
        for (Method method : methods) {
            if (method.getDeclaringClass() != Object.class && !Modifier.isStatic(method.getModifiers())
                    && !method.isSynthetic() && !method.isBridge()) {
                names.add(method.getName());
            }
        }
        return names.toArray(new String[0]);
    }

    /** The virtual-screen host owns the connection, including failed-load cleanup. */
    public void bindDisplayService(Context host) throws ReflectiveOperationException {
        if (mGetVersion == null || !(mPluginInstance instanceof android.content.ServiceConnection)) return;
        Object protocol = mGetVersion.invoke(mPluginInstance);
        if (!(protocol instanceof Number) || ((Number) protocol).intValue() < 2) return;
        android.content.ComponentName service = (android.content.ComponentName)
                mPluginInstance.getClass().getMethod("getService").invoke(mPluginInstance);
        if (service == null || !host.bindService(new android.content.Intent().setComponent(service),
                (android.content.ServiceConnection) mPluginInstance, Context.BIND_AUTO_CREATE)) {
            throw new IllegalStateException("VD_PLUGIN_SERVICE_UNAVAILABLE");
        }
    }

    public Object unwrap() {
        return mPluginInstance;
    }

    public String getMainScriptPath() {
        return mMainScriptPath;
    }

    public void setMainScriptPath(String mainScriptPath) {
        mMainScriptPath = mainScriptPath;
    }

    public String getAssetsScriptDir() {
        try {
            return (String) mGetScriptDir.invoke(mPluginInstance);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }
}
