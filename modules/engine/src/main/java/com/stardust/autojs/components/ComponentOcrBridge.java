package com.stardust.autojs.components;

import android.content.Context;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/**
 * Shared file-component OCR factory for Rhino, QuickJS and Node.
 * Native libraries and models come from the verified private component directory;
 * the actual OCR algorithms remain the existing host PPOcr/Ocr implementations.
 * Missing components trigger the component downloader and a named error, never a PackageManager fallback.
 * Null ScriptRuntime is valid for Node: its host bridge owns the OCR handle lifecycle.
 * Reflection keeps this Android glue independent of the engine implementation at compile time.
 */
public final class ComponentOcrBridge {

    public static final String TAG = "ComponentOcrBridge";
    /** 三个引擎共用的 OCR 文件组件 id。 */
    public static final String DEFAULT_OCR_ID = "ocr";
    public static final String DEFAULT_BACKEND = "ppocr";
    /** 组件里 OCR 模型的约定相对路径（今天 APK 内的 {@code assets/ocr/models/**} 原样保留相对路径）。 */
    public static final String DEFAULT_MODELS_RELATIVE = "assets/ocr/models";
    /** 与 {@code PluginNativeLoader.createOcrSession:155} 同一份有序清单（依赖在前）。 */
    public static final String[] OCR_LIBRARY_ORDER = {
            "libc++_shared.so", "libppocr.so", "libmlkit_google_ocr_pipeline.so"
    };

    private static final String CLASS_RUNTIME = "com.stardust.autojs.runtime.ScriptRuntime";
    private static final String CLASS_PPOCR = "com.stardust.autojs.runtime.api.PPOcr";
    private static final String CLASS_OCR = "com.stardust.autojs.runtime.api.Ocr";

    private static volatile String sLastError = "";
    private static volatile String sLastUsed = "";

    static {
        ComponentRegistry.installAndroidSink();
    }

    private ComponentOcrBridge() { }

    // ------------------------------------------------------------------ 取数路径（$ocr 接入点）

    public static boolean isInstalled(Context host) {
        return isInstalled(host, DEFAULT_OCR_ID);
    }

    /**
     * 文件形态的 OCR 组件是否已安装且 active 可用。
     *
     * <p>未装时请求后台自动下载，不阻塞查询。本次仍返回 false；实际创建接口会点名报错，
     * 下载或修复完成后重试即可。查询首先尝试恢复独立打包产物中声明的内嵌组件。
     */
    public static boolean isInstalled(Context host, String id) {
        try {
            boolean installed = ComponentRegistry.activeOrNull(host, id) != null;
            if (!installed) {
                ComponentAutoProvisioner.ensureAsync(host, id, ComponentAutoProvisioner.TRIGGER_OCR_FIRST_USE);
            }
            return installed;
        } catch (Throwable error) {
            return false;
        }
    }

    /** {@code <versionDir>/lib/<abi>}；组件没有 native 或未安装时 null（对齐 {@code PluginNativeLoader.libsDirOrNull}）。 */
    public static File libsDirOrNull(Context host, String id) {
        ComponentDescriptor descriptor = ComponentRegistry.activeOrNull(host, id);
        if (descriptor == null) {
            return null;
        }
        File libs = descriptor.libsDirOrNull();
        if (libs == null || !libs.isDirectory()) {
            return null;
        }
        File[] files = libs.listFiles();
        return files == null || files.length == 0 ? null : libs;
    }

    /** 模型目录：清单 {@code modelsDir} 优先，否则回退 {@code assets/ocr/models}；都没有返回 null。 */
    public static File modelsDirOrNull(Context host, String id) {
        ComponentDescriptor descriptor = ComponentRegistry.activeOrNull(host, id);
        return descriptor == null ? null : modelsDirOrNull(descriptor);
    }

    static File modelsDirOrNull(ComponentDescriptor descriptor) {
        File declared = descriptor.modelsDirOrNull();
        if (declared != null) {
            return declared;
        }
        File conventional = new File(descriptor.versionDir(), DEFAULT_MODELS_RELATIVE);
        return conventional.isDirectory() ? conventional : null;
    }

    /** 上一次失败的原因（{@code ""} = 没有失败）。 */
    public static String lastError() {
        return sLastError;
    }

    /** 上一次成功用的是哪个版本（诊断用）。 */
    public static String lastUsed() {
        return sLastUsed;
    }

    /** 诊断 JSON：装上没、哪一版、库/模型在哪、上次失败原因。 */
    public static String describe(Context host, String id) {
        try {
            JSONObject json = new JSONObject();
            ComponentDescriptor descriptor = ComponentRegistry.activeOrNull(host, id);
            json.put("id", id);
            json.put("installed", descriptor != null);
            if (descriptor != null) {
                json.put("version", descriptor.version());
                json.put("dir", descriptor.versionDir().getAbsolutePath());
                File libs = libsDirOrNull(host, id);
                json.put("libsDir", libs == null ? JSONObject.NULL : libs.getAbsolutePath());
                File models = modelsDirOrNull(host, id);
                json.put("modelsDir", models == null ? JSONObject.NULL : models.getAbsolutePath());
                json.put("entryClass", descriptor.manifest().entryClass);
                json.put("entryMethod", descriptor.manifest().entryMethod);
                json.put("nativeLoad", descriptor.manifest().nativeLoad);
            }
            json.put("lastError", sLastError);
            json.put("lastUsed", sLastUsed);
            return json.toString();
        } catch (JSONException error) {
            return "{\"id\":\"" + id + "\",\"installed\":false,\"error\":\"toJson failed\"}";
        }
    }

    // ------------------------------------------------------------------ 会话工厂

    public static Object createOcrSessionOrNull(Object runtime, Context host) {
        return createOcrSessionOrNull(runtime, host, DEFAULT_OCR_ID, DEFAULT_BACKEND);
    }

    /**
     * 文件形态会话工厂，<b>永不抛</b>：装了就返回宿主实现建的会话，没装/装坏返回 null 并记录 {@link #lastError()}。
     *
     * <p>保留给诊断调用；三个引擎的实际创建路径使用会抛出明确错误的工厂，不回落到安装式 APK。
     */
    public static Object createOcrSessionOrNull(Object runtime, Context host, String id, String backend) {
        try {
            return createOcrSession(runtime, host, id, backend);
        } catch (ComponentException error) {
            sLastError = error.describe();
            ComponentLog.w(TAG, "文件形态 OCR 组件不可用：" + error.describe());
            // 未装或损坏时请求修复；诊断本次返回 null，修复完成后重试。
            if (!"COMPONENT_RESTART_REQUIRED".equals(error.code)) {
                ComponentAutoProvisioner.ensureRepairAsync(host, id, ComponentAutoProvisioner.TRIGGER_OCR_FIRST_USE);
            }
            return null;
        } catch (Throwable error) {
            sLastError = "[OCR_COMPONENT_FAILED] " + error;
            ComponentLog.w(TAG, "文件形态 OCR 组件装配失败：" + error, error);
            return null;
        }
    }

    /**
     * 文件形态会话工厂（失败点名抛）：加载组件库 → 定位模型 → 用宿主既有实现建会话。
     *
     * @param runtime {@code ScriptRuntime}（{@code $ocr} 传进来的那个；Node 可传 null 并由宿主会话表负责释放）
     * @param id      组件 id，通常是 {@value #DEFAULT_OCR_ID}
     * @param backend {@code ppocr} | {@code mlkit}
     */
    public static Object createOcrSession(Object runtime, Context host, String id, String backend) {
        return createOcrSession(runtime, host, id, backend, null, 0, 4, 0.2f, 512, false, 0);
    }

    /** Shared actual factory. Node owns cleanup through its OCR handle table and has no ScriptRuntime. */
    public static Object createOcrSession(Object runtime, Context host, String id, String backend,
                                         String requestedModels, int cpuPower, int threads, float minScore,
                                         int targetSize, boolean useFp16, int recMaxWidth) {
        try {
            return createSessionChecked(runtime, host, id, backend, requestedModels,
                    cpuPower, threads, minScore, targetSize, useFp16, recMaxWidth);
        } catch (ComponentException failure) {
            sLastError = failure.describe();
            if ("OCR_MLKIT_COMPONENT_UPGRADE_REQUIRED".equals(failure.code)) {
                ComponentAutoProvisioner.ensureRepairAsync(host, id, ComponentAutoProvisioner.TRIGGER_OCR_FIRST_USE);
            }
            throw failure;
        }
    }

    private static Object createSessionChecked(Object runtime, Context host, String id, String backend,
                                                String requestedModels, int cpuPower, int threads, float minScore,
                                                int targetSize, boolean useFp16, int recMaxWidth) {
        ComponentDescriptor descriptor = ComponentPluginBridge.requireInstalled(host, id);
        String effectiveBackend = (backend == null || backend.trim().isEmpty())
                ? DEFAULT_BACKEND : backend.trim().toLowerCase();
        if ("paddle".equals(effectiveBackend) || "paddleocr".equals(effectiveBackend)) effectiveBackend = "ppocr";
        if (!"ppocr".equals(effectiveBackend) && !"mlkit".equals(effectiveBackend)) {
            throw new ComponentException("OCR_BACKEND_UNSUPPORTED", id, descriptor.versionDir().getAbsolutePath(),
                    "不支持的 OCR backend：" + backend + "（支持 ppocr/mlkit）");
        }
        if ("mlkit".equals(effectiveBackend)) {
            ComponentMlKitAssets.requirePayload(descriptor);
            try {
                ClassLoader owner = Class.forName(
                        "com.google.mlkit.vision.text.bundled.common.BundledTextRecognizerCreator", false,
                        ComponentOcrBridge.class.getClassLoader()).getClassLoader();
                ComponentRuntime.exposeNativeLibraryForHost(descriptor, owner, "mlkit_google_ocr_pipeline");
            } catch (ComponentException failure) {
                throw failure;
            } catch (Exception failure) {
                throw new ComponentException("OCR_MLKIT_HOST_CLASS_MISSING", id, descriptor.versionDir().getAbsolutePath(),
                        "宿主缺少 MLKit bundled 创建器：" + failure, failure);
            }
        }
        if (ComponentRuntime.hasClassLoader(id)) {
            // 事实陈述，不阻断：两个 classloader 各开一份同名 .so 会被 linker 拒绝（真机已证）。
            ComponentLog.w(TAG, "组件 " + id + " 的 DexClassLoader 已经建过（本进程有组件对象）："
                    + "本次仍由宿主 load 库；若出现 'already opened by ClassLoader' 说明两条路混用了，"
                    + "请二选一（$ocr 主路径不要建组件 loader）");
        }
        loadLibrariesOrFail(descriptor);
        File modelsDir = requestedModels == null || requestedModels.isEmpty()
                ? modelsDirOrNull(descriptor) : new File(requestedModels);
        if (requestedModels != null && !requestedModels.isEmpty() &&
                (!modelsDir.isAbsolute() || !modelsDir.isDirectory())) {
            throw new IllegalArgumentException("models 必须是存在的绝对模型目录：" + requestedModels);
        }
        if (!"mlkit".equals(effectiveBackend) && (modelsDir == null || !modelsDir.isDirectory())) {
            throw new ComponentException("OCR_COMPONENT_MODELS_MISSING", id, descriptor.versionDir().getAbsolutePath(),
                    "OCR 组件缺少识别模型目录，请在组件页重新安装组件包");
        }
        try {
            requireClass(CLASS_RUNTIME, descriptor).getMethod("setApplicationContext", Context.class).invoke(null, host);
        } catch (Exception failure) {
            throw new ComponentException("OCR_CONTEXT_MISSING", id, descriptor.versionDir().getAbsolutePath(),
                    "无法准备 OCR 的宿主 Context：" + failure, failure);
        }
        Object session = buildHostSession(runtime, descriptor, effectiveBackend, modelsDir,
                cpuPower, threads, minScore, targetSize, useFp16, recMaxWidth);
        sLastUsed = descriptor.version() + "@" + effectiveBackend;
        sLastError = "";
        ComponentLog.i(TAG, "host-built session from file-form component id=" + id
                + " version=" + descriptor.version() + " backend=" + effectiveBackend
                + " libsDir=" + (descriptor.libsDirOrNull() == null ? "<none>"
                        : descriptor.libsDirOrNull().getAbsolutePath())
                + " modelsDir=" + (modelsDir == null ? "<none>" : modelsDir.getAbsolutePath()));
        return session;
    }

    /**
     * 加载组件库 —— **直接复用** {@link ComponentRuntime#loadNativeLibrariesForHost}（唯一实现，不写第二份）。
     *
     * <p>顺序由 {@link ComponentDescriptor#hostLibraryLoadOrder()} 决定：隐式依赖 {@code libc++_shared.so}
     * 先 load（清单里写不进去，见那里的说明），再按清单声明顺序。今天 OCR 组件的插件路径
     * （{@code PluginNativeLoader.java:155}）也是这个顺序。
     *
     * <p>真实组件的 {@code libraries} 只需要写真能写进去的库（例如 {@code libppocr.so}）；
     * 目录里带了 {@code libc++_shared.so} 时这里会自动补上，不需要清单声明。
     */
    private static void loadLibrariesOrFail(ComponentDescriptor descriptor) {
        if (!descriptor.manifest().hasNative()) {
            ComponentLog.w(TAG, "组件清单没有 native.libraries：跳过宿主加载（若组件类自己要 loadLibrary"
                    + "那是 native.load=component 的路子，两条路不要同时用）id=" + descriptor.id());
            return;
        }
        ComponentRuntime.loadNativeLibrariesForHost(descriptor);
    }

    /**
     * 调宿主既有实现建会话（参数逐字对齐 {@code PluginNativeLoader.createOcrSession:149-179}）。
     *
     * <p>反射的两处是「宿主类名 + 构造形状」，拿不到时点名报错（版本过旧/类被裁时会立刻暴露）。
     */
    private static Object buildHostSession(Object runtime, ComponentDescriptor descriptor, String backend,
                                           File modelsDir, int cpuPower, int threads, float minScore,
                                           int targetSize, boolean useFp16, int recMaxWidth) {
        Class<?> runtimeType = requireClass(CLASS_RUNTIME, descriptor);
        if (runtime != null && !runtimeType.isInstance(runtime)) {
            throw new ComponentException("OCR_RUNTIME_MISSING", descriptor.id(),
                    descriptor.versionDir().getAbsolutePath(),
                    "createOcrSession 收到的 runtime 不是 " + CLASS_RUNTIME
                            + "（实际=" + runtime.getClass().getName() + "）");
        }
        if ("mlkit".equalsIgnoreCase(backend)) {
            Class<?> ocrType = requireClass(CLASS_OCR, descriptor);
            try {
                Method ensure = ocrType.getMethod("ensureMlKitInitialized");
                Object ready = ensure.invoke(null);
                if (ready instanceof Boolean && !((Boolean) ready).booleanValue()) {
                    throw new ComponentException("OCR_MLKIT_UNAVAILABLE", descriptor.id(),
                            descriptor.versionDir().getAbsolutePath(),
                            "mlkit 会话初始化返回 false（本进程起不来 ML Kit）");
                }
                Context mlkitContext = (Context) ocrType.getMethod("getMlKitApplicationContext").invoke(null);
                ComponentMlKitAssets.prepare(mlkitContext, descriptor);
            } catch (ComponentException error) {
                throw error;
            } catch (Throwable error) {
                throw new ComponentException("OCR_MLKIT_UNAVAILABLE", descriptor.id(),
                        descriptor.versionDir().getAbsolutePath(),
                        "mlkit 会话初始化失败：" + error, error);
            }
            Constructor<?> constructor = constructorOf(ocrType, descriptor, runtimeType);
            return newInstance(constructor, descriptor, new Object[]{runtime});
        }
        Class<?> ppocrType = requireClass(CLASS_PPOCR, descriptor);
        // 与 PluginNativeLoader.java:178 完全相同的默认值（0, 4, 0.2f, 512, false, 0）
        Constructor<?> constructor = constructorOf(ppocrType, descriptor, runtimeType, String.class,
                Integer.TYPE, Integer.TYPE, Float.TYPE, Integer.TYPE, Boolean.TYPE, Integer.TYPE);
        return newInstance(constructor, descriptor,
                new Object[]{runtime, modelsDir.getAbsolutePath(), Integer.valueOf(cpuPower), Integer.valueOf(threads),
                        Float.valueOf(minScore), Integer.valueOf(targetSize), Boolean.valueOf(useFp16), Integer.valueOf(recMaxWidth)});
    }

    private static Class<?> requireClass(String className, ComponentDescriptor descriptor) {
        try {
            return Class.forName(className);
        } catch (Throwable error) {
            throw new ComponentException("OCR_HOST_CLASS_MISSING", descriptor.id(),
                    descriptor.versionDir().getAbsolutePath(),
                    "宿主缺少 " + className + "（版本过旧或该类被裁剪）：" + error, error);
        }
    }

    private static Constructor<?> constructorOf(Class<?> type, ComponentDescriptor descriptor, Class<?>... types) {
        try {
            return type.getConstructor(types);
        } catch (Throwable error) {
            StringBuilder shape = new StringBuilder();
            for (Class<?> item : types) {
                if (shape.length() > 0) {
                    shape.append(", ");
                }
                shape.append(item.getSimpleName());
            }
            throw new ComponentException("OCR_HOST_API_CHANGED", descriptor.id(),
                    descriptor.versionDir().getAbsolutePath(),
                    type.getName() + " 没有构造函数 (" + shape + ")：" + error, error);
        }
    }

    private static Object newInstance(Constructor<?> constructor, ComponentDescriptor descriptor, Object[] args) {
        try {
            return constructor.newInstance(args);
        } catch (Throwable error) {
            Throwable cause = error.getCause() != null ? error.getCause() : error;
            throw new ComponentException("OCR_SESSION_FAILED", descriptor.id(),
                    descriptor.versionDir().getAbsolutePath(),
                    constructor.getDeclaringClass().getName() + " 构造失败：" + cause, cause);
        }
    }
}
