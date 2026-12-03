package com.stardust.autojs.core.image;

import com.stardust.autojs.core.image.ImageApiSpec.Engine;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Node24 引擎的 image 适配器（task-141 / 报告 §3 P0-2-2）。
 *
 * <p>Node24 的口径与另两个引擎不同：脚本面是 assets/node24/prelude.js 里的
 * imageModule（挂成 {@code autojs.image}，<b>单数</b>，且带 *Sync 后缀约定），
 * 多数成员最终落到 org.autojs.source.engine.android.Node24Images 的宿主方法上。
 *
 * <p>所以：{@link #surveyJavaSide()} 反射的是<b>宿主方法</b>名（近似、不是脚本名），
 * 只用来「宿主层有没有这个能力」的粗核对；脚本名对表请用 {@link #expectedNames()}。
 */
public final class ImageApiSpecNode24Adapter {

    public static final Engine ENGINE = Engine.NODE24;

    /** 反射枚举 Node24Images 的 public 方法名（宿主半边，近似）。拿不到返回空集，不抛。 */
    public static Set<String> surveyJavaSide() {
        Set<String> names = new TreeSet<String>();
        try {
            Class<?> images = Class.forName("org.autojs.source.engine.android.Node24Images");
            for (Method method : images.getMethods()) {
                if (method.getDeclaringClass() == Object.class) {
                    continue;
                }
                names.add(method.getName());
            }
        } catch (Throwable ignored) {
            // 同 Rhino：环境不支持时探测不到，不抛。
        }
        return Collections.unmodifiableSet(names);
    }

    /** 脚本面基线（表口径）。 */
    public static Set<String> expectedNames() {
        return ImageApiSpec.implementedNames(ENGINE);
    }

    /** 按表注册（Surface 由 prelude.js 的 imageModule 负责 —— 该文件归 w3，本任务不动）。 */
    public static int install(ImageApiSpecBinder.Surface surface) {
        return ImageApiSpecBinder.installInto(surface, ENGINE);
    }

    /** 该引擎的已知缺口（表口径）：报告 §3 P0-3 的最小集就是这里的一部分。 */
    public static List<String> gaps() {
        return new ArrayList<String>(ImageApiSpec.gaps(ENGINE));
    }
}
