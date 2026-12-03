package com.jdkshen.apkbuilder.plugin;

import java.io.File;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/** Read the host's public component Context contract without linking its implementation. */
final class FileComponentPaths {
    private FileComponentPaths() { }

    static File componentDir(Object context) {
        if (context == null) throw new IllegalArgumentException("打包组件 Context 不能为空");
        try {
            context.getClass().getMethod("getComponentDir");
        } catch (NoSuchMethodException legacyContext) {
            return null;
        }
        Object value = required(context, "getComponentDir");
        if (!(value instanceof File) || !((File) value).isDirectory()) {
            throw new IllegalStateException("打包组件目录不存在：" + value);
        }
        return (File) value;
    }

    static File assetsDir(Object context, File componentDir) {
        if (componentDir == null) return null;
        Object value = required(context, "getComponentAssetsDir");
        if (!(value instanceof File) || !((File) value).isDirectory()) {
            throw new IllegalStateException("打包组件 assets 目录不存在：" + value);
        }
        try {
            File root = componentDir.getCanonicalFile();
            File assets = ((File) value).getCanonicalFile();
            if (!root.equals(assets.getParentFile())) {
                throw new IllegalStateException("打包组件 assets 不在当前版本目录内：" + assets);
            }
            return assets;
        } catch (java.io.IOException error) {
            throw new IllegalStateException("无法解析打包组件资产目录", error);
        }
    }

    static String manifestJson(Object context) {
        Object value = required(context, "getComponentManifestJson");
        if (!(value instanceof String) || ((String) value).isEmpty()) {
            throw new IllegalStateException("打包组件没有版本清单");
        }
        return (String) value;
    }

    private static Object required(Object context, String name) {
        Object value = optional(context, name);
        if (value == null) throw new IllegalStateException("文件组件 Context 缺少 " + name);
        return value;
    }

    private static Object optional(Object context, String name) {
        final Method method;
        try {
            method = context.getClass().getMethod(name);
        } catch (NoSuchMethodException legacyContext) {
            return null;
        }
        try {
            return method.invoke(context);
        } catch (IllegalAccessException error) {
            throw new IllegalStateException("无法读取文件组件 Context." + name, error);
        } catch (InvocationTargetException error) {
            Throwable cause = error.getCause();
            if (cause instanceof RuntimeException) throw (RuntimeException) cause;
            throw new IllegalStateException("文件组件 Context." + name + " 失败", cause);
        }
    }
}
