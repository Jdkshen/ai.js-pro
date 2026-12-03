package com.stardust.autojs.components;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * 组件入口调用：从组件自己的 ClassLoader 里加载入口类，反射调它的<b>无参 static String</b> 方法。
 *
 * <p>task-148（PoC）：只用 {@code java.lang.reflect}（不碰 Android API），因此可以在 JVM 上用普通
 * {@code URLClassLoader} 把整套「加载类 → 找方法 → 调 ping」跑通（见 tools/fixtures/file-component/README.md）。
 *
 * <p>约定（对组件作者可见，写进方案文档）：
 * <ul>
 *   <li>入口方法必须是 {@code public static String xxx()}（无参、非抽象）。</li>
 *   <li>失败必须<b>点名</b>：{@code code} 说明是哪一步（找不到类 / 找不到方法 / 非 static /
 *       调用抛异常 / 返回 null），异常 message 里带类名+方法名+原始原因，不静默、不吞异常。</li>
 * </ul>
 *
 * <p>为什么不用「反射扫一遍所有方法」：组件是不可信输入，只允许调用清单里<b>写明</b>的那两个方法；
 * 不提供任意方法调用入口（那等于把宿主反射能力借给组件）。
 */
public final class ComponentEntryProbe {

    public static final String CODE_CLASS_NOT_FOUND = "ENTRY_CLASS_NOT_FOUND";
    public static final String CODE_CLASS_INIT_FAILED = "ENTRY_CLASS_INIT_FAILED";
    public static final String CODE_METHOD_NOT_FOUND = "ENTRY_METHOD_NOT_FOUND";
    public static final String CODE_METHOD_NOT_STATIC = "ENTRY_METHOD_NOT_STATIC";
    public static final String CODE_METHOD_HAS_PARAMETERS = "ENTRY_METHOD_HAS_PARAMETERS";
    public static final String CODE_METHOD_BAD_RETURN = "ENTRY_METHOD_BAD_RETURN";
    public static final String CODE_INVOCATION_FAILED = "ENTRY_INVOCATION_FAILED";
    public static final String CODE_NULL_RETURN = "ENTRY_NULL_RETURN";

    /** 入口调用失败：{@link #code} 点名步骤，{@link #className}/{@link #methodName} 点名目标。 */
    public static final class ProbeException extends IllegalStateException {
        public final String code;
        public final String className;
        public final String methodName;

        public ProbeException(String code, String className, String methodName, String message, Throwable cause) {
            super(message, cause);
            this.code = code;
            this.className = className;
            this.methodName = methodName;
        }

        public ProbeException(String code, String className, String methodName, String message) {
            this(code, className, methodName, message, null);
        }
    }

    private ComponentEntryProbe() { }

    /**
     * 调 {@code className.methodName()} 并返回其 String 结果。
     *
     * @param loader     组件自己的 ClassLoader（{@code DexClassLoader}）；为 null 时用系统 ClassLoader
     * @param className  入口类全名（来自 component.json 的 entry.class）
     * @param methodName 入口方法名（来自 component.json 的 entry.ping / entry.nativePing）
     */
    public static String invokeStaticString(ClassLoader loader, String className, String methodName) {
        ClassLoader actualLoader = loader != null ? loader : ComponentEntryProbe.class.getClassLoader();
        Class<?> entryClass;
        try {
            entryClass = Class.forName(className, true, actualLoader);
        } catch (ClassNotFoundException error) {
            throw new ProbeException(CODE_CLASS_NOT_FOUND, className, methodName,
                    "组件入口类不存在：" + className + "（loader=" + loaderName(actualLoader)
                            + "）。检查 component.json 的 entry.class 与包内 dex 是否一致。", error);
        } catch (LinkageError error) {
            throw new ProbeException(CODE_CLASS_INIT_FAILED, className, methodName,
                    "组件入口类链接/初始化失败：" + className + " : " + error, error);
        } catch (RuntimeException error) {
            throw new ProbeException(CODE_CLASS_INIT_FAILED, className, methodName,
                    "组件入口类加载异常：" + className + " : " + error, error);
        }

        Method method;
        try {
            method = entryClass.getMethod(methodName);
        } catch (NoSuchMethodException error) {
            // 同名方法可能只是「参数个数不对」（例如生产入口 loadDefault 是 4 参）——点出来，别只说「不存在」。
            Method named = findMethodByName(entryClass, methodName);
            if (named != null) {
                throw new ProbeException(CODE_METHOD_HAS_PARAMETERS, className, methodName,
                        "组件入口方法参数个数不符：" + className + "#" + methodName + "() 期待 "
                                + named.getParameterTypes().length + " 个参数；探活约定是无参 public static String "
                                + methodName + "()（生产装配入口用无参以外的方法请走 entry.method + ComponentRuntime）",
                        error);
            }
            throw new ProbeException(CODE_METHOD_NOT_FOUND, className, methodName,
                    "组件入口缺少方法：" + className + "#" + methodName
                            + "()。约定是 public static String " + methodName + "()。", error);
        } catch (SecurityException error) {
            throw new ProbeException(CODE_METHOD_NOT_FOUND, className, methodName,
                    "组件入口方法不可见：" + className + "#" + methodName + "() : " + error, error);
        }
        if (!Modifier.isStatic(method.getModifiers())) {
            throw new ProbeException(CODE_METHOD_NOT_STATIC, className, methodName,
                    "组件入口方法必须是 static：" + className + "#" + methodName + "()");
        }
        if (method.getParameterTypes().length != 0) {
            throw new ProbeException(CODE_METHOD_HAS_PARAMETERS, className, methodName,
                    "组件入口方法必须无参：" + className + "#" + methodName + "() 期待 "
                            + method.getParameterTypes().length + " 个参数");
        }
        Class<?> returnType = method.getReturnType();
        if (!String.class.equals(returnType) && !Object.class.equals(returnType)) {
            throw new ProbeException(CODE_METHOD_BAD_RETURN, className, methodName,
                    "组件入口方法必须返回 String（或 Object）：" + className + "#" + methodName
                            + "() 返回 " + returnType.getName());
        }
        Object result;
        try {
            result = method.invoke(null);
        } catch (InvocationTargetException error) {
            Throwable cause = error.getCause() != null ? error.getCause() : error;
            throw new ProbeException(CODE_INVOCATION_FAILED, className, methodName,
                    "组件入口方法抛异常：" + className + "#" + methodName + "() : " + cause, cause);
        } catch (IllegalAccessException error) {
            throw new ProbeException(CODE_INVOCATION_FAILED, className, methodName,
                    "组件入口方法不可调用：" + className + "#" + methodName + "() : " + error, error);
        } catch (Throwable error) {
            throw new ProbeException(CODE_INVOCATION_FAILED, className, methodName,
                    "组件入口方法调用失败：" + className + "#" + methodName + "() : " + error, error);
        }
        if (result == null) {
            throw new ProbeException(CODE_NULL_RETURN, className, methodName,
                    "组件入口方法返回 null：" + className + "#" + methodName + "()");
        }
        return String.valueOf(result);
    }

    /** 按名字找任意参数个数的方法（诊断用：区分「没有」与「参数不对」）。 */
    private static Method findMethodByName(Class<?> owner, String methodName) {
        try {
            for (Method candidate : owner.getMethods()) {
                if (candidate.getName().equals(methodName)) {
                    return candidate;
                }
            }
        } catch (Throwable ignored) {
            // 只做诊断，扫描失败仍按 NOT_FOUND 报
        }
        return null;
    }

    static String loaderName(ClassLoader loader) {
        if (loader == null) {
            return "bootstrap";
        }
        String name = loader.getClass().getName();
        return name + "@" + Integer.toHexString(System.identityHashCode(loader));
    }
}
