package com.aijspro.poc;

/**
 * 文件形态组件的 PoC 入口（task-148）。
 *
 * <p>宿主（FileComponentLoader）只用两个无参方法证明两件事：
 * <ol>
 *   <li>{@link #ping()} —— 组件 dex 里的类能被 DexClassLoader 加载、能被反射调用；</li>
 *   <li>{@link #nativePing()} —— 组件自己的 .so 能被加载、JNI 符号能被解析。</li>
 * </ol>
 *
 * <p>另外保留**生产装配入口的形状** {@link #loadDefault(Object, Object, Object, Object)}：
 * 真实组件的注册类签名是 {@code loadDefault(Context host, Context plugin, Object runtime, Object scope)}
 * （见现有三个组件的 Registry）。本 PoC 的 loader 不调用它（只记录 component.json 的
 * {@code entry.method}），所以这里用 {@code Object} 占位即可在 JVM 上编译；
 * 生产接线时把参数换成 android.content.Context 那一份即可，**方法名与参数个数不变**。
 *
 * <p>{@link #nativePing()} 故意做成「先试 component 模式（System.loadLibrary，靠 DexClassLoader 的
 * librarySearchPath），失败再试 host 模式（宿主已用绝对路径 System.load 过）」——
 * 两种加载方式的差异是方案里要回答的关键问题，返回值里带 {@code via=} 便于真机看现场。
 */
public final class ComponentEntry {

    private static final String LIB_NAME = "poc";

    /** "" = 还没试过；否则是 component-loadLibrary / host-preloaded / failed。 */
    private static String sNativeState = "";
    private static String sNativeError = "";
    private static String sCachedNativePing;

    private ComponentEntry() { }

    /** 纯 dex 探针：返回 "ok"。 */
    public static String ping() {
        return "ok";
    }

    /** JNI 探针：返回 "native-ok|v=<n>|via=<加载方式>"。 */
    public static String nativePing() {
        ensureNativeLoaded();
        return sCachedNativePing != null ? sCachedNativePing : nativePingImpl();
    }

    /**
     * 生产装配入口的形状占位（PoC 不调用它）。
     *
     * <p>真实签名：{@code public static Object loadDefault(Context host, Context plugin, Object runtime, Object scope)}。
     * 组件只能 DUCK-TYPE 取到的东西（宿主给的对象）就从这个入口进去，方法名/参数个数必须不变。
     */
    public static Object loadDefault(Object host, Object plugin, Object runtime, Object scope) {
        return "poc-loadDefault-shape-only";
    }

    private static synchronized void ensureNativeLoaded() {
        if (!sNativeState.isEmpty()) {
            if ("failed".equals(sNativeState)) {
                throw new IllegalStateException(sNativeError);
            }
            return;
        }
        // 1) component 模式：组件自己的 ClassLoader 通过 librarySearchPath 找 libpoc.so
        try {
            System.loadLibrary(LIB_NAME);
            sNativeState = "component-loadLibrary";
            return;
        } catch (Throwable error) {
            sNativeError = "System.loadLibrary(\"" + LIB_NAME + "\") 失败：" + error;
        }
        // 2) host 模式（生产兜底 + A/B 对照）：宿主可能已经用绝对路径 System.load 过，试一次符号解析
        try {
            sCachedNativePing = nativePingImpl();
            sNativeState = "host-preloaded";
            return;
        } catch (Throwable error) {
            sNativeState = "failed";
            sNativeError = sNativeError + "；符号解析也失败：" + error;
            throw new IllegalStateException(sNativeError);
        }
    }

    private static native String nativePingImpl();
}
