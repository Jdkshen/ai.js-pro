package com.stardust.autojs.core.image;

import com.stardust.autojs.core.image.ImageApiSpec.Engine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * QuickJS 引擎的 images 适配器（task-141 / 报告 §3 P0-2-2）。
 *
 * <p>QuickJS 的 images 是 cpp/quickjs_jni.cpp 内嵌 JS 里的一个对象
 * （const images = {…} 38 键 + 22 个赋值 + opencv 属性 = 61 个，与报告 §2.3 实测 61 一致），
 * 最后 global.images = Object.freeze(images)。它<b>不在 Java 视野里</b>，
 * 所以这个适配器的 survey 只能给出<b>源码枚举基线</b>（{@link #expectedNames()}）；
 * 运行期真实探测需要引擎在场（设备），由 {@code ImageApiSpecConsistency#check} 吃外面传进来的名字集合。
 */
public final class ImageApiSpecQuickJsAdapter {

    public static final Engine ENGINE = Engine.QUICKJS;

    /** 源码枚举基线：表里登记的、QuickJS 现在真实有的名字（不是「应该有」）。 */
    public static Set<String> expectedNames() {
        return ImageApiSpec.implementedNames(ENGINE);
    }

    /** 按表注册（Surface 由 C++ 侧的注册段实现 —— 该文件归 w1/w3，本任务不动）。 */
    public static int install(ImageApiSpecBinder.Surface surface) {
        return ImageApiSpecBinder.installInto(surface, ENGINE);
    }

    /** 该引擎的已知缺口（表口径）：报告 §2.3 的「只有 QuickJS」反向部分 + 待接线项。 */
    public static List<String> gaps() {
        return new ArrayList<String>(ImageApiSpec.gaps(ENGINE));
    }

    /** 表要求 QuickJS 有的名字（注册清单；quickjs_jni.cpp 的 images 段应与此一致）。 */
    public static List<String> registrationChecklist() {
        return Collections.unmodifiableList(new ArrayList<String>(ImageApiSpec.requiredNames(ENGINE)));
    }
}
