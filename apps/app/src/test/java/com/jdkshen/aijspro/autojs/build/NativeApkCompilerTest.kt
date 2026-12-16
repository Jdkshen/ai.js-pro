package com.jdkshen.aijspro.autojs.build

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import org.json.JSONObject
import java.util.Properties
import java.util.jar.Attributes
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.jar.Manifest

class NativeApkCompilerTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test fun scriptProjectsDoNotBecomeAndroidSourceBuilds() {
        val project = temporaryFolder.newFolder()
        File(project, "project.json").writeText("{}")
        File(project, "main.js").writeText("console.log('script')")
        assertNull(NativeApkCompiler.detect(project))
        assertNull(NativeApkCompiler.detect(File(project, "main.js")))
    }

    @Test fun detectsPlainAndroidProjectsWithRootAndNestedManifests() {
        val flat = temporaryFolder.newFolder()
        val nested = temporaryFolder.newFolder()
        File(flat, "AndroidManifest.xml").writeText("<manifest />")
        File(nested, "src/main/AndroidManifest.xml").apply {
            parentFile.mkdirs()
            writeText("<manifest />")
        }
        assertEquals(NativeApkCompiler.Route.ANDROID_JAVA, NativeApkCompiler.detect(flat))
        assertEquals(NativeApkCompiler.Route.ANDROID_JAVA, NativeApkCompiler.detect(nested))
    }

    @Test fun gradleLayoutTakesPrecedenceOverManifest() {
        val project = temporaryFolder.newFolder()
        File(project, "AndroidManifest.xml").writeText("<manifest />")
        File(project, "settings.gradle.kts").writeText("rootProject.name = \"native\"")
        assertEquals(NativeApkCompiler.Route.GRADLE, NativeApkCompiler.detect(project))
    }

    @Test fun releaseUsesTheReportedVariantEvenWhenAnOldDebugApkExists() {
        val root = temporaryFolder.newFolder()
        val oldDebug = apk(root, "debug/app-debug.apk")
        val release = apk(root, "release/custom-name.apk")
        val report = outputs("packageRelease", metadata("release", release))
        assertEquals(release.canonicalFile, NativeApkCompiler.selectGradleApk(report, null))
        assertThrows(IOException::class.java) { NativeApkCompiler.selectGradleApk(report, oldDebug) }
        report.writeText("")
        assertThrows(IOException::class.java) { NativeApkCompiler.selectGradleApk(report, null) }
    }

    @Test fun splitAndIncrementalBuildsOnlyAcceptAnExplicitReportedOutput() {
        val root = temporaryFolder.newFolder()
        val arm = apk(root, "free/debug/app-arm64-debug.apk")
        val x86 = apk(root, "free/debug/app-x86-debug.apk")
        val report = outputs("packageFreeDebug", metadata("freeDebug", arm, x86))
        assertThrows(IOException::class.java) { NativeApkCompiler.selectGradleApk(report, null) }
        repeat(2) {
            assertEquals(arm.canonicalFile, NativeApkCompiler.selectGradleApk(report, arm))
        }
    }

    @Test fun differentVariantMetadataAndFilesOutsideItsOutputDirectoryAreRejected() {
        val root = temporaryFolder.newFolder()
        val debug = apk(root, "debug/app-debug.apk")
        val manifest = metadata("debug", debug)
        val report = outputs("packageRelease", manifest)
        assertThrows(IOException::class.java) { NativeApkCompiler.selectGradleApk(report, null) }
        apk(root, "outside.apk")
        manifest.writeText(manifest.readText().replace("app-debug.apk", "../outside.apk"))
        val wrongPath = outputs("packageDebug", manifest)
        assertThrows(IOException::class.java) { NativeApkCompiler.selectGradleApk(wrongPath, null) }
    }

    @Test fun customTaskCanDeclareItsApkDirectly() {
        val file = apk(temporaryFolder.newFolder(), "custom/renamed.apk")
        val report = outputs("exportApk", file)
        assertEquals(file.canonicalFile, NativeApkCompiler.selectGradleApk(report, file))
    }

    private fun apk(root: File, path: String) = File(root, path).apply {
        requireNotNull(parentFile).mkdirs()
        writeText("fixture")
    }

    private fun metadata(variant: String, vararg files: File): File {
        val elements = files.joinToString { """{"outputFile":"${it.name}"}""" }
        return File(files.first().parentFile, "output-metadata.json").apply {
            writeText("""{"artifactType":{"type":"APK"},"variantName":"$variant","elements":[$elements]}""")
        }
    }

    private fun outputs(task: String, file: File) = temporaryFolder.newFile().apply {
        writeText(JSONObject().put("task", task).put("path", file.path).toString() + "\n")
    }

    @Test fun onlyRecognizesAnInstalledDistributionForTheWrapperUrl() {
        val project = temporaryFolder.newFolder()
        val gradleHome = temporaryFolder.newFolder()
        val wrapper = Properties().apply {
            setProperty("distributionUrl", "https://services.gradle.org/distributions/gradle-8.10.2-bin.zip")
        }
        val cached = File(gradleHome, "wrapper/dists/gradle-8.10.2-bin/a04bxjujx95o3nb99gddekhwo")
        File(cached, "gradle-8.10.2/bin/gradle").apply {
            parentFile.mkdirs()
            createNewFile()
        }
        assertFalse(NativeApkCompiler.gradleIsCached(project, gradleHome, wrapper))
        File(cached, "gradle-8.10.2-bin.zip.ok").createNewFile()
        assertTrue(NativeApkCompiler.gradleIsCached(project, gradleHome, wrapper))
    }

    @Test fun recognizesGeneratedGradleWrapperButPreservesCustomShellEntry() {
        val project = temporaryFolder.newFolder()
        val main = "org.gradle.wrapper.GradleWrapperMain"
        val jar = File(project, "gradle/wrapper/gradle-wrapper.jar")
        launcherJar(jar, main)
        val script = File(project, "gradlew")
        script.writeText("exec custom-build \"\$@\"\n")
        assertNull(NativeApkCompiler.gradleJavaEntry(script, jar, null))
        script.writeText("""
            #!/system/bin/sh
            # Gradle start up script for POSIX generated by Gradle.
            DEFAULT_JVM_OPTS='"-Xmx64m" "-Dsome.property=with space"'
            CLASSPATH=${'$'}APP_HOME/gradle/wrapper/gradle-wrapper.jar
            exec ${'$'}JAVACMD -classpath ${'$'}CLASSPATH $main ${'$'}@
        """.trimIndent())
        val entry = requireNotNull(NativeApkCompiler.gradleJavaEntry(script, jar, null))
        assertEquals(listOf("-classpath", jar.path, main), entry.arguments)
        assertEquals(listOf("-Xmx64m", "-Dsome.property=with space"), entry.jvmOptions)
    }

    @Test fun matchesClasspathAndJarLaunchersFromGradleDistributions() {
        val main = "org.gradle.launcher.GradleMain"
        for ((version, executableJar) in listOf("8.9" to false, "9.3.1" to true)) {
            val distribution = temporaryFolder.newFolder()
            val script = File(distribution, "bin/gradle").apply { requireNotNull(parentFile).mkdirs() }
            val jar = File(distribution, "lib/gradle-gradle-cli-main-$version.jar")
            launcherJar(jar, main)
            val command = if (executableJar) "-jar \"\$APP_HOME/lib/${jar.name}\"" else "-classpath \$CLASSPATH $main"
            script.writeText("""
                #!/system/bin/sh
                # Gradle start up script for POSIX generated by Gradle.
                DEFAULT_JVM_OPTS='"-Xmx64m" "-Xms64m"'
                CLASSPATH=${'$'}APP_HOME/lib/${jar.name}
                exec ${'$'}JAVACMD $command
            """.trimIndent())
            val entry = requireNotNull(NativeApkCompiler.gradleJavaEntry(script, null, distribution))
            val expected = if (executableJar) listOf("-jar", jar.path) else listOf("-classpath", jar.path, main)
            assertEquals(expected, entry.arguments)
        }
    }

    @Test fun keepsExplicitJvmOptionsAheadOfAndroidGradleDefaults() {
        val temp = File(temporaryFolder.newFolder(), "app private temp")
        val env = mapOf("GRADLE_OPTS" to "-Dorg.gradle.native=true '-Duser.home=/override with spaces'")
        assertEquals(listOf("-Dorg.gradle.appname=gradle", "-Djava.io.tmpdir=${temp.path}"),
            NativeApkCompiler.gradleJvmDefaults("gradle", temp, "/app/files", env))
        assertEquals(listOf("-Dorg.gradle.native=true", "-Duser.home=/override with spaces"),
            NativeApkCompiler.jvmOptions(env.getValue("GRADLE_OPTS")))
    }

    @Test fun gradleAaptStartsWithOnlyItsResourceLibrariesAndPreservesDaemonArguments() {
        val work = temporaryFolder.newFolder()
        val aapt = File(work, "resource tools/bin/aapt2")
        val library = File(work, "resource tools/lib")
        val launcher = NativeApkCompiler.gradleAaptLauncher(work,
            AndroidBuildToolchains.Executable(aapt, library), "/system/lib64")
        val script = launcher.readText()
        assertTrue(script.contains("export LD_LIBRARY_PATH='${library.path}${File.pathSeparator}/system/lib64'"))
        assertTrue(script.contains("exec '${aapt.path}' \"\$@\""))
        assertEquals(aapt, NativeApkCompiler.gradleAaptLauncher(work, AndroidBuildToolchains.Executable(aapt), null))
    }

    private fun launcherJar(jar: File, main: String) {
        requireNotNull(jar.parentFile).mkdirs()
        val manifest = Manifest().apply {
            mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
            mainAttributes[Attributes.Name.MAIN_CLASS] = main
        }
        JarOutputStream(jar.outputStream(), manifest).use { out ->
            out.putNextEntry(JarEntry(main.replace('.', '/') + ".class"))
            out.closeEntry()
        }
    }
}
