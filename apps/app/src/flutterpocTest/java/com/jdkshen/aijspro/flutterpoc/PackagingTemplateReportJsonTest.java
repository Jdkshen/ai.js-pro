package com.jdkshen.aijspro.flutterpoc;

import org.json.JSONObject;
import org.junit.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * 2026-11-22：打包模板可追溯性「运行时」钉子（不只是源码字符串）。
 *
 * <p>PocPackaging.Job 是私有内部类、构造器包私有，测试通过反射实例化，
 * 调 templateMetrics/templateDetail 后断言 json() 真的带出 templateSha256/templateBytes/templateDetail，
 * 并验证 Job.from(json) 文件轮询路径能还原（json/from 必须对称）。
 */
public class PackagingTemplateReportJsonTest {

    private static Class<?> jobClass() throws Exception {
        Class<?> packaging = Class.forName("com.jdkshen.aijspro.flutterpoc.PocPackaging");
        for (Class<?> inner : packaging.getDeclaredClasses()) {
            if (inner.getSimpleName().equals("Job")) return inner;
        }
        throw new AssertionError("PocPackaging.Job 不存在");
    }

    private static Object newJob() throws Exception {
        Constructor<?> ctor = jobClass().getDeclaredConstructor(String.class, String.class);
        ctor.setAccessible(true);
        return ctor.newInstance("runtime-pin-job", "/tmp/pin-project");
    }

    private static Object call(Object job, String name, Class<?>[] types, Object... args) throws Exception {
        Method method = jobClass().getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method.invoke(job, args);
    }

    private static JSONObject jsonOf(Object job) throws Exception {
        Method json = jobClass().getDeclaredMethod("json");
        json.setAccessible(true);
        return (JSONObject) json.invoke(job);
    }

    @Test
    public void jsonCarriesTemplateTraceabilityFields() throws Exception {
        Object job = newJob();
        call(job, "templateSource", new Class<?>[] { String.class }, "assets/template.apk");
        call(job, "templateDetail", new Class<?>[] { String.class }, "内置瘦身模板：assets/template.apk");
        call(job, "templateMetrics", new Class<?>[] { long.class, String.class }, 16253143L, "deadbeefcafe");

        JSONObject json = jsonOf(job);
        assertEquals("模板 SHA-256 必须进报告", "deadbeefcafe", json.optString("templateSha256"));
        assertEquals("模板字节数必须进报告", 16253143L, json.optLong("templateBytes", -999L));
        assertEquals("选择/回退原因必须进报告", "内置瘦身模板：assets/template.apk", json.optString("templateDetail"));
        assertEquals("模板来源必须进报告", "assets/template.apk", json.optString("templateSource"));
    }

    @Test
    public void componentPathDoesNotLookLikeAnEmbeddedTemplate() throws Exception {
        Object job = newJob();
        call(job, "templateSource", new Class<?>[] { String.class },
                "/data/user/0/com.jdkshen.aijspro/files/components/apk-template/1.0.0/assets/template.apk");
        assertEquals("打包模板组件（复用宿主运行库）", jsonOf(job).optString("templateLabel"));
    }

    @Test
    public void fileRoundTripKeepsTemplateFields() throws Exception {
        Object job = newJob();
        call(job, "templateSource", new Class<?>[] { String.class }, "components/apkbuilder/template.apk");
        call(job, "templateDetail", new Class<?>[] { String.class }, "组件模板（1.0.11）");
        call(job, "templateMetrics", new Class<?>[] { long.class, String.class }, 78000000L, "cafebabe1234");
        JSONObject json = jsonOf(job);

        Method from = jobClass().getDeclaredMethod("from", JSONObject.class);
        from.setAccessible(true);
        Object restored = from.invoke(null, json);
        assertNotNull("Job.from 必须能还原作业", restored);

        java.lang.reflect.Field sha = jobClass().getDeclaredField("templateSha256");
        sha.setAccessible(true);
        java.lang.reflect.Field bytes = jobClass().getDeclaredField("templateBytes");
        bytes.setAccessible(true);
        java.lang.reflect.Field detail = jobClass().getDeclaredField("templateDetail");
        detail.setAccessible(true);
        assertEquals("文件轮询路径必须还原 templateSha256", "cafebabe1234", sha.get(restored));
        assertEquals("文件轮询路径必须还原 templateBytes", 78000000L, bytes.get(restored));
        assertEquals("文件轮询路径必须还原 templateDetail", "组件模板（1.0.11）", detail.get(restored));
    }
}