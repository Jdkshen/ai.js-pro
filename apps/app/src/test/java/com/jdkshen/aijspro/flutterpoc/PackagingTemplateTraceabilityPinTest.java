package com.jdkshen.aijspro.flutterpoc;

import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/** 2026-11-22：打包模板可追溯性钉子（模板 SHA-256 / 字节数 / 选择回退原因必须进作业报告）。 */
public class PackagingTemplateTraceabilityPinTest {

    private static String read(String relative) throws Exception {
        Path path = Paths.get(relative);
        if (!Files.exists(path)) path = Paths.get("apps/app/" + relative);
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }

    @Test
    public void templateHashAndBytesAreRecorded() throws Exception {
        String source = read("src/flutterpoc/java/com/jdkshen/aijspro/flutterpoc/PocPackaging.java");
        assertTrue("指纹必须来自本次选中的模板", source.contains("ApkBuilderPluginHelper.openTemplateSelection(context)"));
        assertTrue("记录选中模板的大小和 SHA-256", source.contains("job.templateMetrics(selection.info.sizeBytes, selection.info.sha256)"));
        assertTrue("打包流须来自同一次选择", source.contains("new ApkBuilder(selection.input,"));
        assertTrue("模板状态须来自同一次选择", source.contains("templateStatus = selection.status;"));
        assertTrue("选择/回退原因必须来自 TemplateStatus.detail", source.contains("job.templateDetail(templateStatus.detail)"));
    }

    @Test
    public void reportSurfacesTemplateFields() throws Exception {
        String source = read("src/flutterpoc/java/com/jdkshen/aijspro/flutterpoc/PocPackaging.java");
        assertTrue("报告 JSON 必须带 templateSha256", source.contains("value.put(\"templateSha256\", templateSha256)"));
        assertTrue("报告 JSON 必须带 templateBytes", source.contains("value.put(\"templateBytes\", templateBytes)"));
        assertTrue("报告 JSON 必须带 templateDetail", source.contains("value.put(\"templateDetail\", templateDetail)"));
    }

    @Test
    public void fileRoundTripKeepsTemplateFields() throws Exception {
        String source = read("src/flutterpoc/java/com/jdkshen/aijspro/flutterpoc/PocPackaging.java");
        assertTrue("走文件轮询时必须能还原 templateSha256/templateBytes/templateDetail",
                source.contains("json.optString(\"templateSha256\", \"\")")
                        && source.contains("json.optLong(\"templateBytes\", -1L)")
                        && source.contains("json.optString(\"templateDetail\", \"\")"));
    }
}
