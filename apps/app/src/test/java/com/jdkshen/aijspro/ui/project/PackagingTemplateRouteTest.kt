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
        val nativeBranch = worker.indexOf("runNativeBuild(context,")
        val selection = worker.indexOf("ApkBuilderPluginHelper.openTemplateSelection(context)")
        assertTrue(nativeBranch >= 0 && selection > nativeBranch)
        assertTrue(worker.contains("new ApkBuilder(selection.input,"))
        assertFalse(worker.contains("installPackagingPlugin"))
        assertFalse(worker.contains("PluginDownloads"))
    }

    @Test fun onlyExplicitBuildsCanStartDownloads() {
        val helper = read("$app/main/java/com/jdkshen/aijspro/build/ApkBuilderPluginHelper.java")
        assertTrue(helper.contains("selectTemplate(context, forceBundled, true)"))
        assertTrue(helper.contains("OnDemandAssets.require(context,"))
        assertTrue(helper.contains("OnDemandAssets.available(context,"))
        assertTrue(helper.contains("组件页下载"))
        val summary = helper.substringAfter("public static JSONObject templateSummary(").substringBefore("public static InputStream")
        assertTrue(summary.contains("selectTemplate(context, forceBundled, false)"))
        assertFalse(summary.contains("openTemplateSelection("))
    }

    @Test fun scriptAndFlutterFillSlimTemplateInTheSameWorkspaceOnce() {
        val prepare = read("$app/main/java/com/jdkshen/aijspro/autojs/build/ApkBuilder.java")
            .substringAfter("public ApkBuilder prepare()").substringBefore("return this;")
        val extraction = prepare.indexOf("mApkPackager.unzip()")
        val completion = prepare.indexOf("ensureTemplateLibs(")
        assertTrue(extraction >= 0 && completion > extraction)
        assertFalse(packagingWorker().contains("ensureTemplateLibs("))
    }

    @Test fun flutterShowsTheFailureAndCanRefreshBuildStatus() {
        val source = read("flutter-ui/lib/project_page.dart")
        assertTrue(source.contains("if (status == 'failed')"))
        assertTrue(source.contains("current['error']?.toString()"))
        val refresh = source.substringBefore("label: const Text('刷新编译状态')").substringAfterLast("onPressed:")
        assertTrue(refresh.contains("submitting ? null"))
        assertTrue(refresh.contains("if (statusBusy) return;"))
        assertTrue(refresh.contains("pollStatus();"))
        assertTrue(source.contains("刷新编译状态"))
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
