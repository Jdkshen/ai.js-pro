package com.jdkshen.aijspro.build

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 源码级契约钉：缺模板提示必须和当前打包链路一致。
 *
 * 历史：task-116 曾把 missingTemplateMessage 改成 missingTemplateMessage(Context)（内置模板自检文案）；
 * dev-1806（500e999e）起打包改走按需 apk-template 组件，签名有意改回无参，文案改为
 * 「联网重试 / 组件页下载轻量打包模板（apk-template）/ 手动放置 /sdcard/template.apk」。
 * 本测试钉住当前真实契约（不是回退实现）：
 *  - 定义与调用点都是无参签名，不得残留旧 Context 调用；
 *  - 文案必须给出 apk-template 与手动模板路径，且不得要求安装插件。
 */
class MethodSignatureCallSiteTest {
    private fun read(relative: String): String {
        val file = File(relative)
        assertTrue("找不到 " + file.absolutePath, file.isFile)
        return file.readText()
    }

    @Test fun missingTemplateMessageKeepsTheNoArgContractAtEveryCallSite() {
        val source = read("src/main/java/com/jdkshen/aijspro/build/ApkBuilderPluginHelper.java")
        assertTrue(
            "定义必须与当前实现一致：private static String missingTemplateMessage()",
            source.contains("private static String missingTemplateMessage()"),
        )
        // 定义 1 处 + 真实调用 2 处（selectTemplate 异常链、templateSummary 的 nextActions）。
        val noArgReferences = Regex("missingTemplateMessage\\s*\\(\\s*\\)").findAll(source).count()
        assertTrue("定义 + 至少两个无参调用点，实际 $noArgReferences 处", noArgReferences >= 3)
        assertEquals(
            "不得残留传 Context 的旧签名/旧调用（当前实现没有该重载，会导致编译失败）",
            0,
            Regex("missingTemplateMessage\\s*\\([^)\\s]").findAll(source).count(),
        )
    }

    @Test fun missingTemplateMessageOffersSelfSufficientRecoveryAndNeverRequiresAPlugin() {
        val source = read("src/main/java/com/jdkshen/aijspro/build/ApkBuilderPluginHelper.java")
        val match = Regex(
            "private static String missingTemplateMessage\\(\\)\\s*\\{([\\s\\S]*?)\\n    \\}",
        ).find(source)
        assertTrue("找不到 missingTemplateMessage() 的当前实现体", match != null)
        val message = match!!.groupValues[1]
        assertTrue("文案必须指向轻量打包模板组件 apk-template：$message", message.contains("apk-template"))
        assertTrue("文案必须包含组件页名称「轻量打包模板」：$message", message.contains("轻量打包模板"))
        assertTrue("文案必须给出手动模板路径 /sdcard/template.apk：$message", message.contains("/sdcard/template.apk"))
        assertTrue("文案必须保留联网重试路径：$message", message.contains("联网重试"))
        assertFalse("文案不得把插件写成必须/必需：$message", message.contains("必须") || message.contains("必需"))
        assertFalse("缺模板指引不得把用户引导去安装插件：$message", message.contains("插件"))
    }
}
