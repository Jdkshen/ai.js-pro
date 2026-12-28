package com.jdkshen.aijspro.flutterpoc;

import org.json.JSONArray;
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

    @Test public void signatureMismatchFailsBeforePublishing() throws Exception {
        PocPackaging.checkCertificate("AB:CD", "abcd");
        PocPackaging.checkCertificate(null, "abcd");
        try {
            PocPackaging.checkCertificate("AB:CD", "abce");
            org.junit.Assert.fail("different signing identity accepted");
        } catch (java.io.IOException expected) {
            assertTrue(expected.getMessage().contains("签名证书"));
        }
    }

    @Test public void jobPreservesStandaloneEngineAndArtifactIdentity() throws Exception {
        JSONObject source = jsonOf(newJob()).put("templateVersion", "1.0.4")
                .put("runtimeVersion", "1.0.2").put("entryEngine", "nodejs")
                .put("buildRequestId", "engine.123")
                .put("hostVersionName", "dev-1807").put("certificateSha256", "00ab")
                .put("packagingReport", new JSONObject().put("entryEngine", "nodejs")
                        .put("custom", new JSONObject().put("count", 7)));
        Object restored = call(null, "from", new Class<?>[]{JSONObject.class}, source);
        JSONObject saved = jsonOf(restored);
        for (String key : new String[]{"templateVersion", "runtimeVersion", "entryEngine",
                "hostVersionName", "certificateSha256", "buildRequestId"}) {
            assertEquals(key, source.getString(key), saved.getString(key));
        }
        assertEquals(7, saved.getJSONObject("packagingReport").getJSONObject("custom").getInt("count"));
    }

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

    @Test public void overflowingLogKeepsStartTailAndFailureAfterReload() throws Exception {
        Object job = newJob();
        Class<?>[] text = {String.class};
        for (int i = 0; i < 80; i++) call(job, "event", text, "line-" + i);
        JSONObject full = jsonOf(job);
        assertEquals(80, full.getJSONArray("events").length());
        assertEquals(0, full.getInt("omittedEvents"));
        for (int i = 80; i < 300; i++) call(job, "event", text, "line-" + i);
        call(job, "failure", text, "Gradle 错误");
        call(job, "event", text, "late process output");
        call(job, "stage", text, "clean");
        JSONObject failed = jsonOf(job);
        assertEquals("failed", failed.getString("status"));
        assertEquals("error", failed.getString("stage"));
        assertEquals("Gradle 错误", failed.getString("error"));
        assertEquals(222, failed.getInt("omittedEvents"));
        JSONArray log = failed.getJSONArray("events");
        assertEquals(80, log.length());
        assertEquals("line-3", log.getString(3));
        assertEquals("… 中间省略 222 条构建日志 …", log.getString(4));
        assertEquals("line-226", log.getString(5));
        assertEquals("line-299", log.getString(78));
        assertEquals("构建失败：Gradle 错误", log.getString(79));
        assertEquals("line-4", full.getJSONArray("events").getString(4));
        JSONObject saved = jsonOf(call(null, "from", new Class<?>[]{JSONObject.class}, failed));
        assertEquals(log.toString(), saved.getJSONArray("events").toString());
        assertEquals(222, saved.getInt("omittedEvents"));
    }

    @Test public void legacyFullLogCanFinishAndCannotBeOverwritten() throws Exception {
        JSONArray old = new JSONArray();
        for (int i = 0; i < 80; i++) old.put("old-" + i);
        JSONObject source = new JSONObject().put("id", "job").put("projectPath", "/project")
                .put("events", old);
        Object job = call(null, "from", new Class<?>[]{JSONObject.class}, source);
        call(job, "success", new Class<?>[]{java.io.File.class, String.class, int.class,
                        int.class, String.class, JSONArray.class},
                new java.io.File("sample.apk"), "abcdef", 1, 0, "app.sample", new JSONArray());
        call(job, "failure", new Class<?>[]{String.class}, "late failure");
        JSONObject result = jsonOf(job);
        assertEquals("success", result.getString("status"));
        assertEquals("", result.getString("stage"));
        assertEquals(2, result.getInt("omittedEvents"));
        assertEquals("构建完成：sample.apk", result.getJSONArray("events").getString(79));
    }

    @Test public void logMasksAssignmentsAndBoundsIndividualMessages() throws Exception {
        Object job = newJob();
        Class<?>[] text = {String.class};
        call(job, "event", text, "storePassword=\"a b\" path=sample.apk");
        call(job, "event", text, "Authorization: Bearer actual-token");
        call(job, "event", text, "begin" + new String(new char[18000]).replace('\0', 'x') + "end");
        call(job, "failure", text, "sign failed: api_key=private-value");
        JSONObject result = jsonOf(job);
        JSONArray log = result.getJSONArray("events");
        assertEquals("storePassword=*** path=sample.apk", log.getString(0));
        assertEquals("Authorization: Bearer ***", log.getString(1));
        assertTrue(log.getString(2).length() <= 16384);
        assertTrue(log.getString(2).startsWith("begin"));
        assertTrue(log.getString(2).endsWith("end"));
        assertEquals("sign failed: api_key=***", result.getString("error"));
        assertEquals("构建失败：sign failed: api_key=***", log.getString(3));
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
