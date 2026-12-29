package com.stardust.autojs.script;

import com.stardust.autojs.engine.EngineSyntaxHint;
import com.stardust.autojs.engine.RhinoSourceCompiler;

import org.mozilla.javascript.Context;
import org.mozilla.javascript.ContextFactory;
import org.mozilla.javascript.GeneratedClassLoader;
import org.mozilla.javascript.RhinoException;

import java.io.IOException;
import java.util.Map;

/**
 * 把脚本源码编译成 Rhino {@code Script} 实现类的字节码（打包加密等级 ≥ 2 用）。
 *
 * <p>编译产物是标准 Java {@code .class}：里面没有脚本源码文本（{@code setGeneratingSource(false)}
 * 关掉了调试用的源码编码），打包时塞进产物、运行时再交给 {@code AndroidClassLoader}
 * （dx → DexClassLoader）加载执行，逆向者拿到产物读不到原始脚本。
 *
 * <p>实现走 Rhino 自己的编译链（{@code Context.compileString} + 优化等级 ≥ 0），
 * 因为优化器 {@code org.mozilla.javascript.optimizer.Optimizer} 是包内私有、外部无法调用；
 * 想让 Rhino 把生成的类交给我们，就用调用方提供的 {@link ContextFactory} 注入一个
 * 「记录字节 + 正常加载」的 {@link GeneratedClassLoader}（Android 侧见
 * {@code RecordingClassLoader}）。
 *
 * <p>约束：编译端与运行端必须是同一份 Rhino（本仓库由 {@code modules/rhino-language/libs}
 * 统一提供），否则生成的字节码可能无法连接。
 */
public final class ScriptCompiler {

    /** 最高优化等级：与 Rhino 官方 {@code jsc -O} 的上限一致。 */
    public static final int OPTIMIZATION_LEVEL = 9;

    /**
     * 一次编译的产物：入口类名 + 类字节。
     *
     * <p>类名由 Rhino 自己取（由脚本名派生，形如 {@code org.mozilla.javascript.gen.main_js}），
     * 所以必须把它一并带回去：运行时要用这个名字把类加载起来。
     */
    public static final class CompiledClass {
        public final String className;
        public final byte[] bytes;

        CompiledClass(String className, byte[] bytes) {
            this.className = className;
            this.bytes = bytes;
        }
    }

    private ScriptCompiler() {
    }

    /** Rhino successfully parsed the script but its bytecode exceeded a class-file limit. */
    public static final class ClassLimitException extends IOException {
        private ClassLimitException(String name) {
            super("Rhino 入口超出单个类或方法的编译限制：" + name
                    + "。可将脚本加密等级选为「加密」后重新编译。");
        }
    }

    /** Activity entries need their original source at runtime. Validate without loading a class. */
    public static void checkSyntax(android.content.Context androidContext, String source, String scriptName)
            throws IOException {
        compileScript(androidContext, source, scriptName, new ContextFactory(), -1);
    }

    /** 把一个 {@link GeneratedClassLoader} 包装成供编译使用的工厂。 */
    public static ContextFactory factoryFor(final GeneratedClassLoader loader) {
        return new ContextFactory() {
            @Override
            protected GeneratedClassLoader createClassLoader(ClassLoader parent) {
                return loader;
            }
        };
    }

    /**
     * 编译脚本，返回入口类的名字与字节。
     *
     * @param source     脚本源码
     * @param scriptName 堆栈里显示的脚本名（如 {@code main.js}），Rhino 会用它派生类名
     * @param factory    编译用的工厂，其 {@link GeneratedClassLoader} 需要把 defineClass
     *                   收到的字节写进 {@code sink}
     * @param sink       由调用方的类加载器填充：类名 → 类字节
     */
    public static CompiledClass compile(String source, String scriptName,
            ContextFactory factory, Map<String, byte[]> sink) throws IOException {
        return compile(null, source, scriptName, factory, sink);
    }

    /** Compiles a standalone APK entry, with modern syntax lowering available on Android. */
    public static CompiledClass compile(android.content.Context androidContext, String source,
            String scriptName, ContextFactory factory, Map<String, byte[]> sink) throws IOException {
        if (!sink.isEmpty()) throw new IOException("Rhino 编译缓存必须为空：" + scriptName);
        RhinoSourceCompiler.Result result = compileScript(androidContext, source, scriptName,
                factory, OPTIMIZATION_LEVEL);
        if (sink.isEmpty()) {
            // Rhino 1.7.15.1 retries ClassFileFormatException with its interpreter. Only
            // interpreted scripts expose InterpreterData through this public API.
            if (Context.getDebuggableView(result.script) != null) throw new ClassLimitException(scriptName);
            throw new IOException("Rhino 类加载器未记录入口字节码：" + scriptName);
        }
        String entryName = result.script.getClass().getName();
        byte[] entryBytes = sink.get(entryName);
        if (entryBytes == null || entryBytes.length == 0) {
            throw new IOException("Rhino 编译产物缺少入口类：" + scriptName);
        }
        return new CompiledClass(entryName, entryBytes);
    }

    private static RhinoSourceCompiler.Result compileScript(android.content.Context androidContext, String source,
            String scriptName, ContextFactory factory, int level) throws IOException {
        // enterContext() would otherwise borrow and change the executing script's thread-bound context.
        if (Context.getCurrentContext() != null) {
            throw new IOException("Rhino 编译需要独立工作线程：" + scriptName);
        }
        Context context = factory.enterContext();
        try {
            context.setLanguageVersion(Context.VERSION_ES6);
            context.setOptimizationLevel(level);
            if (context.getFactory() != factory || context.getOptimizationLevel() != level) {
                throw new IOException("Rhino 编译环境不可用：" + scriptName);
            }
            context.setGeneratingSource(false);
            return RhinoSourceCompiler.compile(context, androidContext, source, scriptName, "");
        } catch (RhinoException e) {
            // 打包页会撞上和「运行」同一类语法错误（典型是反引号模板字符串），
            // 提示保持一致，不要在这里又变回一句干巴巴的 illegal character。
            throw EngineSyntaxHint.decorate(e, source);
        } finally {
            Context.exit();
        }
    }
}
