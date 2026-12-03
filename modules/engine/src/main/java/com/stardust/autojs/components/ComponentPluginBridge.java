package com.stardust.autojs.components;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.util.Map;

/** Shared Rhino/QuickJS/Node loader for the three built-in component names; never uses PM. */
public final class ComponentPluginBridge {
    private ComponentPluginBridge() { }

    public static final class Loaded {
        public final ComponentDescriptor descriptor;
        public final Object instance;
        public final Context context;
        public final File scriptsDir;
        public final File mainScript;

        Loaded(ComponentDescriptor descriptor, Object instance, Context context, File scriptsDir, File mainScript) {
            this.descriptor = descriptor;
            this.instance = instance;
            this.context = context;
            this.scriptsDir = scriptsDir;
            this.mainScript = mainScript;
        }
    }

    public static Loaded load(Context host, String name, Object runtime, Object scope) {
        String id = ComponentPluginAliases.idForPackage(name);
        if (id == null) throw new IllegalArgumentException("不是内置文件组件：" + name);
        ComponentDescriptor descriptor = requireInstalled(host, id);
        File scripts = descriptor.assetsScriptDir();
        File main = new File(scripts, "index.js");
        try {
            String version = descriptor.versionDir().getCanonicalPath() + File.separator;
            if (!main.getCanonicalPath().startsWith(version) || !main.isFile()) {
                throw new ComponentException("COMPONENT_SCRIPT_MISSING", id, main.getAbsolutePath(),
                        "组件没有有效的 assets/scripts/index.js，请重新安装组件包");
            }
        } catch (java.io.IOException error) {
            throw new ComponentException("COMPONENT_SCRIPT_MISSING", id, main.getAbsolutePath(),
                    "组件入口路径不可读：" + error, error);
        }
        // OCR native methods belong to host classes. Do not create a second native classloader.
        if ("ocr".equals(id)) {
            Object factory = new OcrFactory(host, descriptor, runtime);
            return new Loaded(descriptor, factory, new ComponentContext(host, descriptor, host.getClassLoader()), scripts, main);
        }
        Object instance = ComponentRuntime.createDefault(host, descriptor, runtime, scope);
        return new Loaded(descriptor, instance,
                new ComponentContext(host, descriptor, ComponentRuntime.classLoader(host, descriptor)), scripts, main);
    }

    public static ComponentDescriptor requireInstalled(Context host, String id) {
        try {
            ComponentDescriptor descriptor = ComponentRegistry.active(host, id);
            if (!ComponentPluginAliases.supportsFileContextSdk(id, descriptor.metadata().versionCode())) {
                throw new ComponentException("COMPONENT_UPGRADE_REQUIRED", id,
                        descriptor.versionDir().getAbsolutePath(),
                        "组件 SDK 尚不支持文件组件 Context：当前 versionCode=" + descriptor.metadata().versionCode()
                                + "，至少需要 " + ComponentPluginAliases.minimumFileContextSdkVersionCode(id)
                                + "；请更新组件包后重试");
            }
            return descriptor;
        } catch (ComponentException failure) {
            if (!"COMPONENT_RESTART_REQUIRED".equals(failure.code)) {
                ComponentAutoProvisioner.ensureRepairAsync(host, id, "component-first-use");
            }
            throw new ComponentException(failure.code, id, failure.path,
                    "文件组件 " + id + " 不可用：" + failure.getMessage()
                            + "；已请求检查组件下载，请在“组件”页查看状态后重试，不需要安装独立 APK。", failure);
        }
    }

    public static JSONObject infoOrNull(Context host, String name, boolean required) throws Exception {
        String id = ComponentPluginAliases.idForPackage(name);
        if (id == null) return null;
        ComponentDescriptor descriptor = ComponentRegistry.activeOrNull(host, id);
        if (descriptor == null) {
            if (required) throw new ComponentException("COMPONENT_NOT_INSTALLED", id,
                    ComponentStore.activeFile(ComponentRegistry.root(host), id).getAbsolutePath(),
                    "文件组件未安装：" + id + "；请在“组件”页下载组件包，无需独立 APK");
            return null;
        }
        return new JSONObject().put("packageName", name).put("componentId", id)
                .put("kind", "file-form").put("installed", true)
                .put("label", descriptor.metadata().displayName())
                .put("versionName", descriptor.version()).put("versionCode", descriptor.metadata().versionCode())
                .put("directory", descriptor.versionDir().getAbsolutePath())
                .put("launcher", JSONObject.NULL).put("exportedServices", new JSONArray());
    }

    /** The plugin-name API remains useful even though OCR sessions are hosted, not Dex-owned. */
    public static final class OcrFactory {
        private final Context host;
        private final ComponentDescriptor descriptor;
        private final Object runtime;
        OcrFactory(Context host, ComponentDescriptor descriptor, Object runtime) {
            this.host = host; this.descriptor = descriptor; this.runtime = runtime;
        }
        public String getVersion() { return descriptor.version(); }
        public String getAssetsScriptDir() { return descriptor.metadata().assetsScriptDir(); }
        public Object create() { return create(null); }
        public Object create(Object options) {
            Object backend = options instanceof Map ? ((Map<?, ?>) options).get("backend")
                    : options instanceof JSONObject ? ((JSONObject) options).opt("backend") : null;
            return ComponentOcrBridge.createOcrSession(runtime, host, "ocr",
                    backend == null ? "ppocr" : String.valueOf(backend));
        }
    }
}
