package com.jdkshen.aijspro.ui.project

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Guards the Flutter packaging path and the bounds of the host template cache. */
class PackagingTemplateRouteTest {
    private val repo = generateSequence(File(".").canonicalFile) { it.parentFile }
        .first { File(it, "flutter-ui/lib/project_page.dart").isFile }
    private val app = "apps/app/src"

    private fun read(relative: String): String {
        val file = File(repo, relative)
        assertTrue("找不到 " + file.absolutePath, file.isFile)
        return file.readText()
    }

    private fun packagingWorker(): String =
        read("$app/flutterpoc/java/com/jdkshen/aijspro/flutterpoc/PocPackaging.java")
            .substringAfter("private static void runBuild(")
            .substringBefore("    private static ")

    @Test fun flutterBuildReadsTheSelectedTemplateWithoutAnApkInstallPrompt() {
        val worker = packagingWorker()
        assertTrue(worker.contains("ApkBuilderPluginHelper.templateStatus(context)"))
        assertTrue(worker.contains("ApkBuilderPluginHelper.openTemplateApk(context)"))
        assertFalse(worker.contains("installPackagingPlugin"))
        assertFalse(worker.contains("PluginDownloads"))
    }

    @Test fun missingTemplateStopsBuildWithRecoveryGuidance() {
        val worker = packagingWorker()
        val unavailable = worker.indexOf("if (!templateStatus.available)")
        val readingProject = worker.indexOf("ProjectConfig.fromProjectDir")
        assertTrue("模板检查应先于打包配置解析", unavailable >= 0 && readingProject > unavailable)
        val failure = worker.substring(unavailable, readingProject)
        assertTrue(failure.contains("throw new IOException"))
        assertTrue(failure.contains("templateStatus.detail"))
        assertTrue(failure.contains("组件页下载打包组件"))
    }

    @Test fun flutterShowsTheFailureAndCanRefreshBuildStatus() {
        val source = read("flutter-ui/lib/project_page.dart")
        assertTrue(source.contains("if (status == 'failed')"))
        assertTrue(source.contains("current['error']?.toString()"))
        assertTrue(source.contains("onPressed: statusBusy || submitting ? null : pollStatus"))
        assertTrue(source.contains("刷新打包状态"))
    }

    @Test fun cacheClearingDoesNotTouchTheManualOverride() {
        val helper = read("$app/main/java/com/jdkshen/aijspro/build/ApkBuilderPluginHelper.java")
        assertTrue(helper.contains("public static int clearCachedTemplates(Context context)"))
        val body = helper.substringAfter("public static int clearCachedTemplates(Context context)")
            .substringBefore("private static int deleteTreeCounting")
        assertTrue(body.contains("cachedTemplateFile(context)"))
        assertTrue(body.contains("deleteTreeCounting(dir)"))
        assertFalse(body.contains("manualTemplateFile"))
    }
}
