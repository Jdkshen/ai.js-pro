package com.stardust.autojs.core.image;

import com.stardust.autojs.core.image.ImageApiSpec.Engine;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Rhino 引擎的 images 适配器（task-141 / 报告 §3 P0-2-2「三引擎各约 20 行」）。
 *
 * <p>Rhino 的特殊之处：它的 images 面由 <b>两半</b>组成 ——
 * com.stardust.autojs.runtime.api.Images 的 Java 方法（Java bean 直接可见，
 * 所以 img.width 与 img.getWidth() 天然并存）+
 * assets/modules/__images__.js 里手写的 JS 成员。前者能反射枚举，后者不能（JS 不在 Java 视野里）。
 */
public final class ImageApiSpecRhinoAdapter {

    public static final Engine ENGINE = Engine.RHINO;

    /** 反射枚举 Images 的 public 方法名（Java 半边）。拿不到就返回空集，不抛。 */
    public static Set<String> surveyJavaSide() {
        Set<String> names = new TreeSet<String>();
        try {
            Class<?> images = Class.forName("com.stardust.autojs.runtime.api.Images");
            for (Method method : images.getMethods()) {
                String name = method.getName();
                if (method.getDeclaringClass() == Object.class || name.startsWith("lambda$")) {
                    continue;
                }
                names.add(name);
            }
        } catch (Throwable ignored) {
            // 非 Android/精简 JVM 环境（或类被裁掉）时探测不到 —— 交给 ImageApiSpecConsistency 报 surfaceUnknown。
        }
        return Collections.unmodifiableSet(names);
    }

    /** 按表注册（真正的注册动作由 Rhino 桥的 Surface 实现完成）。 */
    public static int install(ImageApiSpecBinder.Surface surface) {
        return ImageApiSpecBinder.installInto(surface, ENGINE);
    }

    /** 该引擎的已知缺口（表口径）。 */
    public static List<String> gaps() {
        return new ArrayList<String>(ImageApiSpec.gaps(ENGINE));
    }
}
