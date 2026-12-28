package com.stardust.autojs.runtime.api;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.res.AssetManager;

import com.stardust.autojs.core.plugin.Plugin;
import com.stardust.autojs.core.plugin.PluginDisplayContext;
import com.stardust.autojs.runtime.ScriptRuntime;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;

public class Plugins {

    private final Context mContext;
    private final ScriptRuntime mRuntime;
    private final PluginScriptCache scripts;

    public Plugins(Context context, ScriptRuntime runtime) {
        mContext = context;
        mRuntime = runtime;
        scripts = new PluginScriptCache(new File(mContext.getCacheDir(), "plugin-scripts"));
        runtime.addCleanable(scripts);
    }

    /** 只读取组件和 APK 的安装状态，检查本身不触发下载。 */
    public boolean isInstalled(String packageName) {
        return com.stardust.autojs.components.ComponentPluginBridge.isInstalled(mContext, packageName);
    }

    public String displayInfoJson() {
        return String.valueOf(PluginDisplayContext.info(mContext, mRuntime.getScriptDisplay()));
    }

    public boolean launch(String packageName) {
        return PluginDisplayContext.launch(mContext, mRuntime.getScriptDisplay(), packageName);
    }

    public Plugin load(String packageName) {
        try {
            // ScriptRuntime learns its target in init(), after constructing Plugins.
            Context host = PluginDisplayContext.forRun(mContext, mRuntime.getScriptDisplay(), packageName);
            if (!(host instanceof PluginDisplayContext)) return loadIn(host, packageName);
            boolean registered = false;
            try {
                Plugin plugin = loadIn(host, packageName);
                if (plugin != null) {
                    mRuntime.addCleanable(() -> PluginDisplayContext.release(host));
                    registered = true;
                }
                return plugin;
            } finally {
                if (!registered) PluginDisplayContext.release(host);
            }
        } catch (Exception e) {
            throw new Plugin.PluginLoadException(e);
        }
    }

    private Plugin loadIn(Context host, String packageName) throws Exception {
        if (com.stardust.autojs.components.ComponentPluginBridge.preferFileComponent(mContext, packageName)) {
            com.stardust.autojs.components.ComponentPluginBridge.Loaded loaded =
                    com.stardust.autojs.components.ComponentPluginBridge.load(host, packageName,
                            mRuntime, mRuntime.getTopLevelScope());
            Plugin plugin = new Plugin(loaded.instance);
            plugin.setMainScriptPath(loaded.mainScript.getAbsolutePath());
            return plugin;
        }
        Context packageContext = host.createPackageContext(packageName, Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
        Plugin plugin = Plugin.load(host, packageContext, mRuntime, mRuntime.getTopLevelScope());
        if (plugin == null) {
            return null;
        }
        PackageInfo info = packageContext.getPackageManager().getPackageInfo(packageName, 0);
        String codePath = packageContext.getPackageCodePath();
        if (info.applicationInfo != null && !codePath.equals(info.applicationInfo.sourceDir)) {
            throw new IOException("插件已更新，请重新加载：" + packageName);
        }
        String revision = info.lastUpdateTime + ":" + info.versionCode + ":" + codePath;
        AssetManager assets = packageContext.getAssets();
        File main = scripts.publish(packageName, revision, plugin.getAssetsScriptDir(), new PluginScriptCache.Assets() {
            @Override public String[] list(String path) throws IOException { return assets.list(path); }
            @Override public InputStream open(String path) throws IOException { return assets.open(path); }
        });
        plugin.setMainScriptPath(main.getPath());
        if (host instanceof PluginDisplayContext) plugin.bindDisplayService(host);
        return plugin;
    }

    public void clear() {
        scripts.clear();
    }
}
