package com.stardust.autojs.components;

import android.content.Context;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 生产装配：把 {@link ComponentDescriptor} 变成一个**可用的组件对象**。
 *
 * <p>装配链（与 PoC 结论一致，PoC 只验到「探活」，这里补上生产入口）：
 * <pre>
 * 1) 重启判定（/proc/self/maps 里还有**别的版本目录**的库 ⇒ 抛 COMPONENT_RESTART_REQUIRED）
 * 2) dex 存在性 / native ABI / lib 目录 校验（失败点名，带绝对路径）
 * 3) native.load=host ⇒ 宿主用绝对路径 System.load（依赖在前、幂等）
 * 4) DexClassLoader(dex, codeCacheDir/components/&lt;id&gt;/&lt;version&gt;, 组件 lib 目录, 宿主 CL)
 * 5) 反射调 component.json 的 entry.method(host Context, 组件 Context, runtime, scope) ⇒ 组件对象
 * 6) 按 id@version 缓存（同一版本只装配一次）
 * </pre>
 *
 * <p>为什么所有细节都必须是「点名失败」：
 * <ul>
 *   <li>同名 .so 不能被两个 classloader 各开一份（真机原文 {@code already opened by ClassLoader …}）⇒
 *       升级后本进程只能继续用旧版本，必须<b>明确告诉用户重启</b>，不能静默拿旧库；</li>
 *   <li>组件是外部输入：只允许反射 {@code component.json} 写明的那<b>一个</b>方法名，不提供任意方法调用入口
 *       （与 {@code ComponentEntryProbe} 的原则一致）；</li>
 *   <li>父加载器必须是宿主 CL：组件靠反射宿主类拿能力（例如 {@code PluginNativeLoader}），父优先解析才命中。</li>
 * </ul>
 *
 * <p>本类是 Android 胶水（DexClassLoader/Context），不参与纯 JVM 离线用例；纯逻辑
 * （清单/版本/active/GC 判定/maps 解析）在 {@link ComponentStore}/{@link ComponentGc}/{@link ComponentMaps}。
 */
public final class ComponentRuntime {

    public static final String TAG = "ComponentRuntime";
    /** v1 生产入口方法名（方案 §2.2：{@code entry.method} 的生产值）。 */
    public static final String DEFAULT_ENTRY_METHOD = "loadDefault";
    private static final int MAX_LIBS = 64;

    private static final Map<String, ClassLoader> LOADERS = new LinkedHashMap<String, ClassLoader>();
    private static final Map<String, Object> COMPONENTS = new LinkedHashMap<String, Object>();
    private static final Set<String> HOST_LOADED = new LinkedHashSet<String>();
    private static final Set<String> LOADED_VERSION_DIRS = new LinkedHashSet<String>();

    static {
        ComponentRegistry.installAndroidSink();
    }

    private ComponentRuntime() { }

    // ------------------------------------------------------------------ 公开入口

    /** 组件根目录（{@code <filesDir>/components}）。 */
    public static File root(Context host) {
        return ComponentRegistry.root(host);
    }

    /** 按 active 标记装配组件；未安装抛 {@code COMPONENT_NOT_INSTALLED}（点名期望的 active 路径）。 */
    public static Object loadDefault(Context host, String id, Object runtime, Object scope) {
        return loadDefault(host, ComponentRegistry.active(host, id), runtime, scope);
    }

    /**
     * 按指定版本目录装配组件对象（同一 {@code id@version} 只装配一次，后续直接返回缓存）。
     *
     * @return 组件入口方法返回的对象（非 null；null 视为失败，与 {@code Plugin.create} 的口径一致）
     */
    public static Object loadDefault(Context host, ComponentDescriptor descriptor, Object runtime, Object scope) {
        if (host == null) {
            throw new ComponentException("COMPONENT_HOST_MISSING", "装配组件需要宿主 Context");
        }
        if (descriptor == null) {
            throw new ComponentException("COMPONENT_NOT_INSTALLED", "装配组件需要 ComponentDescriptor");
        }
        String key = key(descriptor);
        // 整个装配过程串行化：check-then-act 若放在锁外，两个线程会各建一份组件对象/静态状态
        // （脚本线程 + 主线程同时首次 $ocr 是真实场景）。嵌套锁顺序固定 COMPONENTS → LOADERS，无反向持有。
        synchronized (COMPONENTS) {
            Object cached = COMPONENTS.get(key);
            if (cached != null) {
                requireRestartOnlyIfForeignVersionsMapped(descriptor);
                ComponentLog.i(TAG, "component cached id=" + descriptor.id() + " version=" + descriptor.version());
                return cached;
            }
            return loadDefaultLocked(host, descriptor, runtime, scope, key);
        }
    }

    private static Object loadDefaultLocked(Context host, ComponentDescriptor descriptor, Object runtime,
                                            Object scope, String key) {
        ClassLoader loader = classLoader(host, descriptor);
        ComponentContext pluginContext = new ComponentContext(host, descriptor, loader);
        String methodName = entryMethodName(descriptor);
        Class<?> entryClass = loadEntryClass(loader, descriptor);
        Method method = findEntryMethod(entryClass, descriptor, methodName);
        Object instance;
        try {
            instance = method.invoke(null, host, pluginContext, runtime, scope);
        } catch (InvocationTargetException error) {
            Throwable cause = error.getCause() != null ? error.getCause() : error;
            throw new ComponentException("ENTRY_INVOCATION_FAILED", descriptor.id(),
                    descriptor.versionDir().getAbsolutePath(),
                    "组件入口方法抛异常：" + entryClass.getName() + "#" + methodName
                            + "(host, pluginContext, runtime, scope) : " + cause, cause);
        } catch (IllegalAccessException error) {
            throw new ComponentException("ENTRY_INVOCATION_FAILED", descriptor.id(),
                    descriptor.versionDir().getAbsolutePath(),
                    "组件入口方法不可调用：" + entryClass.getName() + "#" + methodName + " : " + error, error);
        } catch (Throwable error) {
            throw new ComponentException("ENTRY_INVOCATION_FAILED", descriptor.id(),
                    descriptor.versionDir().getAbsolutePath(),
                    "组件入口方法调用失败：" + entryClass.getName() + "#" + methodName + " : " + error, error);
        }
        if (instance == null) {
            throw new ComponentException("ENTRY_NULL_RETURN", descriptor.id(),
                    descriptor.versionDir().getAbsolutePath(),
                    "组件入口方法返回 null：" + entryClass.getName() + "#" + methodName
                            + "（返回 null 会被判为未加载：与今天 Plugin.create 的口径一致）");
        }
        if (key != null) COMPONENTS.put(key, instance);
        ComponentLog.i(TAG, "loaded id=" + descriptor.id() + " version=" + descriptor.version()
                + " entry=" + entryClass.getName() + "#" + methodName
                + " classLoader=" + loaderName(loader)
                + " dir=" + descriptor.versionDir().getAbsolutePath());
        return instance;
    }

    /** A script owns its runtime/scope; cache the Dex loader, never share its SDK instance across jobs. */
    public static Object createDefault(Context host, ComponentDescriptor descriptor, Object runtime, Object scope) {
        if (host == null || descriptor == null) throw new ComponentException("COMPONENT_HOST_MISSING",
                "装配组件需要宿主和已验证的组件描述");
        return loadDefaultLocked(host, descriptor, runtime, scope, null);
    }

    // ------------------------------------------------------------------ 类加载

    /**
     * 建（或复用）组件的 {@code DexClassLoader}，并在建之前做重启判定 / ABI 校验 / host 模式 .so 加载。
     */
    public static ClassLoader classLoader(Context host, ComponentDescriptor descriptor) {
        String key = key(descriptor);
        synchronized (LOADERS) {
            ClassLoader cached = LOADERS.get(key);
            if (cached != null) {
                requireRestartOnlyIfForeignVersionsMapped(descriptor);
                return cached;
            }
            return classLoaderLocked(host, descriptor, key);
        }
    }

    private static ClassLoader classLoaderLocked(Context host, ComponentDescriptor descriptor, String key) {
        if (!descriptor.manifest().resource.isEmpty()) {
            throw new ComponentException("RESOURCE_ONLY", descriptor.id(), descriptor.versionDir().getAbsolutePath(),
                    "纯资源组件没有可执行入口");
        }
        ComponentUseLease.retainForProcess(rootOf(descriptor));
        requireRestartOnlyIfForeignVersionsMapped(descriptor);

        File dexFile = descriptor.dexFile();
        if (!dexFile.isFile()) {
            throw new ComponentException("DEX_MISSING", descriptor.id(), dexFile.getAbsolutePath(),
                    "组件目录里没有清单声明的 dex（entry.dex=" + descriptor.manifest().dexName + "）");
        }
        File libsDir = requireNativeDirs(descriptor);
        // Android 14+ rejects writable dynamic code. Installed component files are immutable.
        if (dexFile.canWrite() && !dexFile.setReadOnly()) {
            throw new ComponentException("DEX_NOT_READ_ONLY", descriptor.id(), dexFile.getAbsolutePath(),
                    "无法将已校验的组件 DEX 设置为只读，拒绝动态加载");
        }

        // host 模式：宿主用绝对路径 load（必须在组件类自己 loadLibrary 之前，否则会被 linker 拒绝 —— 真机已验）
        ensureNativeLoaded(host, descriptor);

        File optDir = optDexDir(host, descriptor);
        ClassLoader loader;
        try {
            loader = new dalvik.system.DexClassLoader(dexFile.getAbsolutePath(), optDir.getAbsolutePath(),
                    libsDir == null ? null : libsDir.getAbsolutePath(), host.getClassLoader());
        } catch (Throwable error) {
            throw new ComponentException("DEX_LOADER_FAILED", descriptor.id(), dexFile.getAbsolutePath(),
                    "构造 DexClassLoader 失败（dex=" + dexFile.getAbsolutePath()
                            + "，optDir=" + optDir.getAbsolutePath()
                            + "，librarySearchPath=" + (libsDir == null ? "<null>" : libsDir.getAbsolutePath())
                            + "）：" + error, error);
        }
        LOADERS.put(key, loader);
        LOADED_VERSION_DIRS.add(descriptor.versionDir().getAbsolutePath());
        ComponentLog.i(TAG, "DexClassLoader ok dex=" + dexFile.getAbsolutePath()
                + " optDir=" + optDir.getAbsolutePath()
                + " librarySearchPath=" + (libsDir == null ? "<null>" : libsDir.getAbsolutePath())
                + " id=" + descriptor.id() + " version=" + descriptor.version());
        return loader;
    }

    /** odex 落地目录：{@code <codeCacheDir>/components/<id>/<version>}（与 PoC 一致）；建不出来退 {@code cacheDir}。 */
    public static File optDexDir(Context host, ComponentDescriptor descriptor) {
        File preferred = new File(new File(host.getCodeCacheDir(), ComponentStore.ROOT_DIR),
                descriptor.id() + "/" + descriptor.version());
        if (mkdirs(preferred)) {
            return preferred;
        }
        File fallback = new File(new File(host.getCacheDir(), ComponentStore.ROOT_DIR),
                descriptor.id() + "/" + descriptor.version());
        if (mkdirs(fallback)) {
            ComponentLog.w(TAG, "codeCacheDir 不可用，odex 退化到 " + fallback.getAbsolutePath());
            return fallback;
        }
        ComponentLog.w(TAG, "odex 目录建不出来（DexClassLoader 仍可构造，可能拿不到 dex 优化）: "
                + preferred.getAbsolutePath());
        return preferred;
    }

    /** 重启判定：maps 里有**别的版本目录**的同组件库 ⇒ 已加载的 .so 卸不掉 ⇒ 必须重启。 */
    public static void requireRestartOnlyIfForeignVersionsMapped(ComponentDescriptor descriptor) {
        requireRestartOnlyIfForeignVersionsMapped(rootOf(descriptor), descriptor.id(), descriptor.versionDir());
    }

    /** Also used by the diagnostic PoC loader, before it can load native code. */
    public static void requireRestartOnlyIfForeignVersionsMapped(File root, String id, File versionDir) {
        // A caller can hold a descriptor across a rollback while waiting for the runtime lease.
        ComponentTransaction.checkPublisher(root, id, versionDir.getName());
        String mapsText = ComponentMaps.readProcSelfMaps();
        String idDir = ComponentStore.idDir(root, id).getAbsolutePath();
        StringBuilder evidence = new StringBuilder(mapsText);
        synchronized (HOST_LOADED) {
            for (String path : HOST_LOADED) evidence.append('\n').append(path);
        }
        mapsText = evidence.toString();
        if (mapsText.isEmpty()) {
            ComponentLog.w(TAG, "读不到 /proc/self/maps：跳过「旧版本仍映射」检测（重启判定在本机不可用）");
            return;
        }
        List<String> foreign = ComponentMaps.foreignVersionPaths(mapsText, idDir,
                versionDir.getAbsolutePath());
        if (foreign.isEmpty()) {
            return;
        }
        List<String> sample = foreign.size() > 3 ? foreign.subList(0, 3) : foreign;
        throw new ComponentException("COMPONENT_RESTART_REQUIRED", id, foreign.get(0),
                "组件 " + id + " 当前 active=" + versionDir.getName()
                        + "，但本进程仍映射着别的版本目录里的库（" + String.valueOf(sample)
                        + (foreign.size() > 3 ? "…共 " + foreign.size() + " 条" : "") + "）。"
                        + "已 System.load 的 .so 不能卸载（Android 无 dlclose 公开 API），"
                        + "同一个 .so 也不能被两个 classloader 各开一份 ⇒ 必须重启 App 才生效"
                        + "（本进程会继续使用旧版本，不会静默混用）");
    }

    /**
     * host 模式按清单顺序（依赖在前）用绝对路径 {@code System.load}；component 模式交给组件自己的
     * {@code System.loadLibrary}（靠 {@code DexClassLoader} 的 librarySearchPath）。
     */
    public static void ensureNativeLoaded(Context host, ComponentDescriptor descriptor) {
        if (!descriptor.manifest().hasNative()) {
            return;
        }
        if (!ComponentManifest.LOAD_HOST.equals(descriptor.manifest().nativeLoad)) {
            ComponentLog.i(TAG, "native.load=component id=" + descriptor.id()
                    + "：由组件类自己 loadLibrary，librarySearchPath="
                    + descriptor.libsDir().getAbsolutePath());
            return;
        }
        loadNativeLibrariesForHost(descriptor);
    }

    /**
     * 宿主按绝对路径 load 组件库（**唯一实现**：{@link ComponentOcrBridge} 也走这里，不写第二份）。
     *
     * <p>顺序来自 {@link ComponentDescriptor#hostLibraryLoadOrder()}（隐式依赖 {@code libc++_shared.so}
     * 在前 → 清单声明顺序），绝对路径 + 幂等 + 失败点名，与 {@code PluginNativeLoader.load:112-131} 同形。
     *
     * <p>调用方注意：本方法**不看** {@code native.load}。{@code $ocr} 主路径需要宿主先 load（组件类不参与），
     * 而 {@link #ensureNativeLoaded} 是给 {@code native.load=host} 的装配路径用的；两条路不要对同一组件混用。
     */
    public static void loadNativeLibrariesForHost(ComponentDescriptor descriptor) {
        synchronized (HOST_LOADED) {
            loadNativeLibrariesForHostLocked(descriptor);
        }
    }

    /** Some SDKs call System.loadLibrary internally even after our absolute System.load. */
    public static void exposeNativeLibraryForHost(ComponentDescriptor descriptor, ClassLoader owner, String shortName) {
        if (owner != ComponentRuntime.class.getClassLoader()) {
            throw new ComponentException("NATIVE_HOST_CLASSLOADER_MISMATCH", descriptor.id(),
                    descriptor.versionDir().getAbsolutePath(), "SDK 与宿主 native 工厂不属于同一个类加载器，拒绝重复加载：" + shortName);
        }
        try {
            ensureNativeLookup(owner, descriptor.libsDirOrNull(), shortName);
        } catch (ComponentException failure) {
            throw new ComponentException(failure.code, descriptor.id(), descriptor.versionDir().getAbsolutePath(),
                    failure.getMessage(), failure);
        } catch (Exception failure) {
            throw new ComponentException("NATIVE_HOST_SEARCH_PATH_FAILED", descriptor.id(),
                    descriptor.versionDir().getAbsolutePath(),
                    "无法把文件组件 native 目录提供给 SDK 的 System.loadLibrary：" + shortName + "：" + failure, failure);
        }
    }

    /** Reflect the existing loader API; never create a second SDK/native classloader. */
    static void ensureNativeLookup(ClassLoader owner, File directory, String shortName) throws Exception {
        if (owner == null || directory == null || !directory.isDirectory()) {
            throw new IllegalArgumentException("缺少宿主类加载器或 native 目录");
        }
        File expected = new File(directory, System.mapLibraryName(shortName)).getCanonicalFile();
        if (!expected.isFile()) throw new java.io.IOException("组件 native 文件不存在：" + expected);
        synchronized (owner) {
            Method find = owner.getClass().getMethod("findLibrary", String.class);
            Object before = find.invoke(owner, shortName);
            if (before != null && expected.equals(new File(String.valueOf(before)).getCanonicalFile())) return;
            if (before != null) throw new ComponentException("COMPONENT_RESTART_REQUIRED",
                    "SDK native 路径已指向其它版本，不能在当前进程切换：existing=" + before + ", requested=" + expected
                            + "；请退出并重启 App 后重试；若旧路径来自宿主 APK，请同时更新宿主");
            Exception directFailure;
            try {
                Method add = declaredNativePathMethod(owner.getClass());
                add.invoke(owner, Collections.singletonList(directory.getCanonicalPath()));
                Object resolved = find.invoke(owner, shortName);
                if (resolved != null && expected.equals(new File(String.valueOf(resolved)).getCanonicalFile())) return;
                directFailure = new java.io.IOException("addNativePath 未改变 SDK findLibrary：" + resolved);
            } catch (Exception inaccessible) {
                directFailure = inaccessible;
            }
            // Recent Android filters addNativePath from reflection. Reuse elements produced by
            // the public loader constructor instead of depending on that hidden method.
            try {
                HostNativeLibraryPath.install(owner, directory, shortName, expected, find);
            } catch (Exception failure) {
                java.io.IOException unresolved = new java.io.IOException(
                        "SDK findLibrary 无法解析已校验组件库：expected=" + expected
                                + "；addNativePath=" + directFailure + "；native elements=" + failure, failure);
                unresolved.addSuppressed(directFailure);
                throw unresolved;
            }
        }
    }

    private static Method declaredNativePathMethod(Class<?> type) throws NoSuchMethodException {
        for (Class<?> current=type; current!=null; current=current.getSuperclass()) {
            try {
                Method method=current.getDeclaredMethod("addNativePath", Collection.class);
                method.setAccessible(true);
                return method;
            } catch (NoSuchMethodException missing) { /* Android may filter inherited discovery. */ }
        }
        throw new NoSuchMethodException(type.getName()+".addNativePath(java.util.Collection)");
    }

    private static void loadNativeLibrariesForHostLocked(ComponentDescriptor descriptor) {
        if (descriptor == null || !descriptor.manifest().hasNative()) {
            return;
        }
        ComponentUseLease.retainForProcess(rootOf(descriptor));
        requireRestartOnlyIfForeignVersionsMapped(descriptor);
        List<String> names = descriptor.hostLibraryLoadOrder();
        if (names.size() > MAX_LIBS) {
            throw new ComponentException("NATIVE_TOO_MANY_LIBS", descriptor.id(),
                    descriptor.versionDir().getAbsolutePath(),
                    "组件 native 库数量超上限 " + MAX_LIBS + "（实际=" + names.size() + "）");
        }
        for (String name : names) {
            File lib = descriptor.libraryFile(name);
            if (!lib.isFile()) {
                throw new ComponentException("NATIVE_LIBS_MISSING", descriptor.id(), lib.getAbsolutePath(),
                        "组件缺少声明的 native 库：" + name
                                + "（宿主只要清单里写了就会去找；清单写错比缺文件更常见）");
            }
            String absolute = lib.getAbsolutePath();
            if (HOST_LOADED.contains(absolute)) {
                continue;
            }
            try {
                System.load(absolute);
            } catch (Throwable error) {
                throw new ComponentException("NATIVE_HOST_LOAD_FAILED", descriptor.id(), absolute,
                        "宿主 System.load 组件库失败：" + name + " : " + error
                                + "；可试：①重启 App（旧版本库仍映射时 linker 会拒绝）"
                                + "②重新下载组件（文件可能损坏）③确认 native.abi 与本机一致"
                                + "④确认该库的 DT_NEEDED（如 libopencv_*）在宿主进程命名空间里", error);
            }
            HOST_LOADED.add(absolute);
            boolean implicit = ComponentDescriptor.IMPLICIT_DEPENDENCY_LIB.equals(name)
                    && !descriptor.manifest().nativeLibraries.contains(name);
            ComponentLog.i(TAG, "System.load(" + absolute + ") ok id=" + descriptor.id()
                    + (implicit ? " [隐式依赖：清单写不进 libraries，见 ComponentDescriptor.hostLibraryLoadOrder]" : ""));
        }
    }

    // ------------------------------------------------------------------ 诊断 / 缓存

    /**
     * 本进程是否已经为这个 id 建过组件 {@code DexClassLoader}。
     *
     * <p>用途：{@link ComponentOcrBridge} 的主路径是「宿主先 load 库、不建组件 loader」；如果别处已经建过
     * 组件 loader（并且组件类自己 {@code loadLibrary} 过），再宿主 load 会被 linker 拒绝
     * （真机原文 {@code already opened by ClassLoader …}）。这里只提供事实，让桥在日志里点名，不静默。
     */
    public static boolean hasClassLoader(String id) {
        synchronized (LOADERS) {
            for (String key : LOADERS.keySet()) {
                if (key.startsWith(id + "@")) {
                    return true;
                }
            }
            return false;
        }
    }

    /** 本进程已装配过的版本目录（给 {@link ComponentGc} 做豁免：这些目录不许在本次启动被删）。 */
    public static Set<String> loadedVersionDirs() {
        synchronized (LOADERS) {
            return new LinkedHashSet<String>(LOADED_VERSION_DIRS);
        }
    }

    /** 清缓存（仅测试/「模拟重启」用；真实重启就是进程重建）。 */
    public static void clearCache() {
        synchronized (LOADERS) {
            LOADERS.clear();
            LOADED_VERSION_DIRS.clear();
        }
        synchronized (COMPONENTS) {
            COMPONENTS.clear();
        }
        synchronized (HOST_LOADED) {
            HOST_LOADED.clear();
        }
        ComponentLog.i(TAG, "cache cleared");
    }

    /** 一行摘要（日志/面板用）。 */
    public static String summary() {
        List<String> keys;
        synchronized (LOADERS) {
            keys = new ArrayList<String>(LOADERS.keySet());
        }
        return "loaders=" + keys + " nativeLoaded=" + HOST_LOADED.size();
    }

    // ------------------------------------------------------------------ 内部

    private static Class<?> loadEntryClass(ClassLoader loader, ComponentDescriptor descriptor) {
        String className = descriptor.manifest().entryClass;
        try {
            return Class.forName(className, true, loader);
        } catch (ClassNotFoundException error) {
            throw new ComponentException("ENTRY_CLASS_NOT_FOUND", descriptor.id(),
                    descriptor.versionDir().getAbsolutePath(),
                    "组件入口类不存在：" + className + "（loader=" + loaderName(loader)
                            + "，dex=" + descriptor.dexFile().getAbsolutePath()
                            + "）。检查 component.json 的 entry.class 与 dex 是否一致", error);
        } catch (LinkageError error) {
            throw new ComponentException("ENTRY_CLASS_INIT_FAILED", descriptor.id(),
                    descriptor.versionDir().getAbsolutePath(),
                    "组件入口类链接/初始化失败：" + className + " : " + error
                            + "（常见原因：dex 里打了与宿主同名的类，父优先解析到宿主那份）", error);
        } catch (RuntimeException error) {
            throw new ComponentException("ENTRY_CLASS_INIT_FAILED", descriptor.id(),
                    descriptor.versionDir().getAbsolutePath(),
                    "组件入口类加载异常：" + className + " : " + error, error);
        }
    }

    /** 只找清单里写明的那**一个**方法名（不开放任意反射）。优先 4 参 {@code (Context,Context,Object,Object)}。 */
    private static Method findEntryMethod(Class<?> entryClass, ComponentDescriptor descriptor, String methodName) {
        Method exact = null;
        try {
            exact = entryClass.getMethod(methodName, Context.class, Context.class, Object.class, Object.class);
        } catch (NoSuchMethodException ignored) {
            exact = null;
        } catch (SecurityException ignored) {
            exact = null;
        }
        Method chosen = exact;
        if (chosen == null) {
            Method[] methods = entryClass.getMethods();
            for (Method candidate : methods) {
                if (!candidate.getName().equals(methodName)) {
                    continue;
                }
                if (candidate.getParameterTypes().length != 4) {
                    continue;
                }
                chosen = candidate;
                break;
            }
        }
        if (chosen == null) {
            throw new ComponentException("ENTRY_METHOD_NOT_FOUND", descriptor.id(),
                    descriptor.versionDir().getAbsolutePath(),
                    "组件入口缺少 4 参方法：" + entryClass.getName() + "#" + methodName
                            + "(Context host, Context plugin, Object runtime, Object scope)"
                            + "。约定见 component.json 的 entry.method");
        }
        if (!Modifier.isStatic(chosen.getModifiers())) {
            throw new ComponentException("ENTRY_METHOD_NOT_STATIC", descriptor.id(),
                    descriptor.versionDir().getAbsolutePath(),
                    "组件入口方法必须是 static：" + entryClass.getName() + "#" + methodName);
        }
        return chosen;
    }

    private static String entryMethodName(ComponentDescriptor descriptor) {
        String declared = descriptor.manifest().entryMethod;
        if (declared == null || declared.isEmpty()) {
            ComponentLog.w(TAG, "component.json 没有 entry.method，按 v1 生产值回落到 " + DEFAULT_ENTRY_METHOD
                    + "（建议在组件包里显式写上，别让宿主猜）id=" + descriptor.id());
            return DEFAULT_ENTRY_METHOD;
        }
        return declared;
    }

    /** native 相关目录/ABI 校验；返回 librarySearchPath 用的 lib 目录（没有 native 返回 null）。 */
    private static File requireNativeDirs(ComponentDescriptor descriptor) {
        if (!descriptor.manifest().hasNative()) {
            return null;
        }
        String declaredAbi = descriptor.manifest().nativeAbi;
        String deviceAbi = FileComponentLoader.primaryAbi();
        if (declaredAbi != null && !declaredAbi.isEmpty() && !declaredAbi.equals(deviceAbi)) {
            throw new ComponentException("NATIVE_ABI_MISMATCH", descriptor.id(),
                    descriptor.libsDir().getAbsolutePath(),
                    "组件 native.abi=" + declaredAbi + " 与本机首选 ABI=" + deviceAbi
                            + " 不一致；请下载对应 ABI 的组件包（不会静默降级）");
        }
        File libsDir = descriptor.libsDir();
        if (!libsDir.isDirectory()) {
            throw new ComponentException("NATIVE_LIBS_DIR_MISSING", descriptor.id(),
                    libsDir.getAbsolutePath(),
                    "组件声明了 native 库但目录不存在（native.abi="
                            + (declaredAbi == null || declaredAbi.isEmpty() ? "<empty>" : declaredAbi) + "）");
        }
        return libsDir;
    }

    private static File rootOf(ComponentDescriptor descriptor) {
        // <root>/<id>/<version>
        File idDir = descriptor.versionDir().getParentFile();
        return idDir == null ? null : idDir.getParentFile();
    }

    private static String key(ComponentDescriptor descriptor) {
        return descriptor.id() + "@" + descriptor.version();
    }

    private static boolean mkdirs(File dir) {
        return dir.isDirectory() || dir.mkdirs();
    }

    private static String loaderName(ClassLoader loader) {
        if (loader == null) {
            return "bootstrap";
        }
        return loader.getClass().getName() + "@" + Integer.toHexString(System.identityHashCode(loader));
    }
}
