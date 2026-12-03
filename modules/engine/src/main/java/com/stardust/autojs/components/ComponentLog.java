package com.stardust.autojs.components;

/**
 * 文件形态组件的日志闸门（纯 Java，不 import android.\*）。
 *
 * <p>为什么要这一层：本包里 {@code ComponentStore/ComponentInstaller/ComponentGc/ComponentMaps/...}
 * 刻意保持「无 Android 依赖」（这样清单解析、解压、版本选择、清理判定能在 JVM 上跑用例），
 * 但又必须满足本仓库的硬要求——<b>失败在真机 logcat 里必须看得见</b>
 * （AGENTS.md 记过 printStackTrace 只进 stdout、设备上看不到，已统一改 Log.w）。
 * 做法：纯类只调本类；Android 侧（{@link ComponentRegistry}/{@link ComponentRuntime}/
 * {@link ComponentOcrBridge}）在静态初始化里把 {@link Sink} 换成 android.util.Log ⇒
 * 生产路径走 logcat，纯 JVM 用例走 stdout，两边前缀都是 {@code C-COMP}（与 PoC 的 logcat 前缀一致）。
 */
public final class ComponentLog {

    /** 日志出口；Android 侧替换成 android.util.Log，纯 JVM 保持默认。 */
    public interface Sink {
        void log(String level, String tag, String message, Throwable error);
    }

    /** 与 PoC / 既有 C-PKG / C-NODE24 同风格的前缀。 */
    public static final String PREFIX = "C-COMP";

    private static volatile Sink sSink = new DefaultSink();

    private ComponentLog() { }

    public static void setSink(Sink sink) {
        sSink = sink == null ? new DefaultSink() : sink;
    }

    public static Sink sink() {
        return sSink;
    }

    public static void i(String tag, String message) {
        sSink.log("I", tag, message, null);
    }

    public static void w(String tag, String message) {
        sSink.log("W", tag, message, null);
    }

    public static void w(String tag, String message, Throwable error) {
        sSink.log("W", tag, message, error);
    }

    public static void e(String tag, String message, Throwable error) {
        sSink.log("E", tag, message, error);
    }

    /** 默认出口：stdout（带 C-COMP 前缀）；只在纯 JVM 场景生效。 */
    private static final class DefaultSink implements Sink {
        @Override
        public void log(String level, String tag, String message, Throwable error) {
            StringBuilder text = new StringBuilder(96);
            text.append(level).append(' ').append(PREFIX).append(' ').append(tag).append(": ").append(message);
            if (error != null) {
                text.append(" | ").append(error);
            }
            System.out.println(text.toString());
        }
    }
}
