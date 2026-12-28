package com.jdkshen.aijspro.mcp;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/** 脚本打包按需下载轻量模板，兼容旧资源键和两种界面语言。 */
public class PackagingPluginGuidancePinTest {

    private static String read(String relative) throws Exception {
        Path path = Paths.get(relative);
        if (!Files.exists(path)) path = Paths.get("apps/app/" + relative);
        return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
    }

    @Test
    public void noGuidanceToInstallAPackagingPlugin() throws Exception {
        String[] files = {"src/main/res/values/strings.xml", "src/main/res/values-en/strings.xml"};
        String[] forbidden = {
                "安装打包插件", "下载并安装", "是否立即下载",
                "Download and install the packaging plugin",
                "apkbuilder plugin", "APK 打包插件", "APK packaging plugin",
        };
        for (String file : files) {
            String text = read(file);
            for (String bad : forbidden) {
                assertFalse(file + " 不应再出现：" + bad, text.contains(bad));
            }
        }
    }

    @Test
    public void keysStillExistSoCodeCompiles() throws Exception {
        String zh = read("src/main/res/values/strings.xml");
        String en = read("src/main/res/values-en/strings.xml");
        for (String key : new String[]{"text_packaging_plugin_missing", "text_packaging_plugin_missing_detail",
                "text_install_packaging_plugin", "text_packaging_plugin_download_failed",
                "no_apk_builder_plugin", "text_apk_builder_plugin_unavailable"}) {
            assertTrue("中文缺键：" + key, zh.contains("name=\"" + key + "\""));
        }
        for (String key : new String[]{"text_packaging_plugin_missing", "text_packaging_plugin_missing_detail",
                "text_install_packaging_plugin", "text_packaging_plugin_download_failed"}) {
            assertTrue("英文缺键：" + key, en.contains("name=\"" + key + "\""));
        }
    }

    @Test
    public void bothLocalesExplainOnDemandTemplateAndOfflineReuse() throws Exception {
        for (String folder : new String[]{"values", "values-en"}) {
            String xml = read("src/main/res/" + folder + "/strings.xml");
            boolean chinese = folder.equals("values");
            String detail = stringValue(xml, "text_packaging_plugin_missing_detail");
            assertTrue(detail.contains("apk-template"));
            assertTrue(detail.contains(chinese ? "下载" : "download"));
            assertTrue(detail.contains(chinese ? "离线" : "offline"));
            for (String text : new String[]{detail, stringValue(xml, "text_packaging_plugin_download_failed")}) {
                assertTrue(text.contains(chinese ? "组件" : "Components"));
                assertFalse(text.contains("assets/template.apk"));
                assertFalse(text.contains("/sdcard/template.apk"));
                assertFalse(text.contains("files/apk-builder/"));
            }
        }
    }

    private static String stringValue(String xml, String name) {
        String prefix = "<string name=\"" + name + "\">";
        int start = xml.indexOf(prefix);
        assertTrue("找不到资源 " + name, start >= 0);
        return xml.substring(start + prefix.length(), xml.indexOf("</string>", start));
    }
}
