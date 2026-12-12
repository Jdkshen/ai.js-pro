package com.jdkshen.aijspro.autojs.build

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class AndroidBuildToolchainsTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    @Test fun componentSuppliesPlainJavaWithoutProjectConfiguration() {
        val parent = temporaryFolder.newFolder()
        val root = File(parent, "shared")
        val component = File(parent, "apk-resources-v2")
        val ecj = writeDexJar(component, "ecj.dex.jar")
        val aapt = executable(component, "bin/aapt2")
        val jar = file(component, "android.jar")
        val tools = AndroidBuildToolchains(root, File(parent, "old-cache"), component, "v2")

        val status = tools.status()
        assertEquals("v2", status.getJSONObject("apkResources").getString("version"))
        val java = status.getJSONObject("java")
        assertTrue(java.getBoolean("ready"))
        assertFalse(java.getBoolean("verified"))
        assertEquals("ecj", java.getString("compiler"))
        assertEquals(ecj.path, java.getString("compilerPath"))
        assertEquals(aapt.path, java.getString("aapt2Path"))
        assertEquals(jar.path, java.getString("androidJarPath"))
        assertFalse(status.getJSONObject("gradle").getBoolean("ready"))
        assertFalse(root.exists())
    }

    @Test fun sharedSettingsPersistAndExplicitProjectPathsStillWin() {
        val parent = temporaryFolder.newFolder()
        val root = File(parent, "shared")
        val legacy = File(parent, "old-cache")
        fun tools() = AndroidBuildToolchains(root, legacy, null)
        val jdk = File(parent, "jdk-shared")
        executable(jdk, "bin/java")
        val javac = executable(jdk, "bin/javac")
        val sdk = File(parent, "sdk-shared")
        file(sdk, "platforms/android-35/android.jar")
        executable(sdk, "build-tools/35.0.0/aapt2")
        val distribution = File(parent, "gradle-8.10.2")
        file(distribution, "bin/gradle")
        val userHome = File(parent, "gradle-cache")
        tools().update(JSONObject().put("jdkHome", jdk.path).put("sdkHome", sdk.path)
            .put("gradleHome", distribution.path).put("gradleUserHome", userHome.path))

        val persisted = tools()
        assertTrue(persisted.status().getJSONObject("gradle").getBoolean("ready"))
        val terminal = persisted.terminalEnvironment()
        assertEquals(jdk.canonicalPath, terminal["JAVA_HOME"])
        assertEquals(sdk.canonicalPath, terminal["ANDROID_HOME"])
        assertEquals(sdk.canonicalPath, terminal["ANDROID_SDK_ROOT"])
        assertEquals(distribution.canonicalPath, terminal["GRADLE_HOME"])
        assertEquals(userHome.canonicalPath, terminal["GRADLE_USER_HOME"])
        assertTrue(terminal.getValue("AIJS_ANDROID_TOOLCHAIN_PATH").contains(File(jdk, "bin").canonicalPath))
        assertFalse(terminal.containsKey("PATH"))
        assertEquals(javac.canonicalPath, persisted.javaTools(root, Properties()).compiler?.path)

        val project = File(parent, "project")
        val ecj = writeDexJar(project, "project-compiler.jar")
        val projectSdk = File(project, "sdk")
        val projectJar = file(projectSdk, "platforms/android-36/android.jar")
        val projectAapt = executable(projectSdk, "build-tools/36.0.0/aapt2")
        val overrides = Properties().apply {
            setProperty("aijs.ecj.dex.path", "project-compiler.jar")
            setProperty("sdk.dir", "sdk")
            setProperty("aijs.gradle.userHome", "gradle-cache")
        }
        assertEquals(ecj.canonicalFile, persisted.javaTools(project, overrides).compiler)
        assertEquals(projectJar.canonicalFile, persisted.resourceTools(project, overrides).androidJar)
        assertEquals(projectAapt.canonicalFile, persisted.resourceTools(project, overrides).aapt?.file)
        assertEquals(listOf(File(project, "gradle-cache").canonicalFile), persisted.gradleUserHomes(project, overrides))
        overrides.setProperty("aijs.ecj.dex.path", "missing-compiler.jar")
        assertNull(persisted.javaTools(project, overrides).compiler)

        persisted.update(JSONObject().put("jdkHome", ""))
        assertNull(tools().terminalEnvironment()["JAVA_HOME"])
        assertEquals(sdk.canonicalPath, tools().terminalEnvironment()["ANDROID_HOME"])
    }

    @Test fun detectsLegacyWrapperCacheAndAvoidsSubstitutingForPinnedDistributions() {
        val parent = temporaryFolder.newFolder()
        val root = File(parent, "shared")
        val legacy = File(parent, "old-cache")
        val legacyInstall = File(legacy, "wrapper/dists/gradle-8.10.2-bin/installed")
        file(legacyInstall, "gradle-8.10.2-bin.zip.ok")
        file(legacyInstall, "gradle-8.10.2/bin/gradle")
        val gradle = File(root, "gradle")
        file(gradle, "bin/gradle")
        file(gradle, "lib/gradle-launcher-8.10.2.jar")
        val tools = AndroidBuildToolchains(root, legacy, null)
        val diagnostics = tools.status().getJSONObject("gradle")
        assertTrue(diagnostics.getBoolean("wrapperCachePresent"))
        assertEquals(legacy.path, diagnostics.getString("gradleUserHome"))
        val wrapper = Properties().apply {
            setProperty("distributionUrl", "https://services.gradle.org/distributions/gradle-8.10.2-bin.zip")
        }
        assertTrue(tools.matchesWrapper(gradle, wrapper))
        wrapper.setProperty("distributionSha256Sum", "pinned")
        assertFalse(tools.matchesWrapper(gradle, wrapper))
        wrapper.remove("distributionSha256Sum")
        wrapper.setProperty("distributionUrl", "https://services.gradle.org/distributions/gradle-8.10.3-bin.zip")
        assertFalse(tools.matchesWrapper(gradle, wrapper))
    }

    @Test fun treatsPrivateNativeExecutablesAsUnavailableWhenPlatformDisallowsThem() {
        val parent = temporaryFolder.newFolder()
        val resources = File(parent, "component")
        writeDexJar(resources, "ecj.dex.jar")
        executable(resources, "bin/aapt2")
        file(resources, "android.jar")
        val root = File(parent, "shared")
        val tools = AndroidBuildToolchains(root, File(parent, "old-cache"), resources,
            canExecutePrivate = false, privateData = parent.canonicalFile)
        val java = tools.status().getJSONObject("java")
        assertFalse(java.getBoolean("ready"))
        assertEquals("aapt2", java.getJSONArray("missing").getString(0))
        assertEquals("ecj", java.getString("compiler"))
    }

    @Test fun malformedSettingsCanBeReplacedWithoutBlockingToolchainDiscovery() {
        val parent = temporaryFolder.newFolder()
        val root = File(parent, "shared")
        val component = File(parent, "resources")
        writeDexJar(component, "ecj.dex.jar")
        executable(component, "bin/aapt2")
        file(component, "android.jar")
        file(root, "settings.properties").writeText("jdkHome=\\u-invalid")
        fun tools() = AndroidBuildToolchains(root, File(parent, "old-cache"), component)

        assertTrue(tools().status().getString("settingsError").isNotEmpty())
        assertTrue(tools().status().getJSONObject("java").getBoolean("ready"))
        tools().update(JSONObject().put("jdkHome", ""))
        assertEquals("", tools().status().getString("settingsError"))
    }

    @Test fun detectsManagedHomesAndKeepsSharedAndProjectOverrides() {
        val parent = temporaryFolder.newFolder()
        val root = File(parent, "shared")
        val jdkComponent = File(parent, "jdk-component-v1")
        val sdkComponent = File(parent, "sdk-component-v1")
        val gradleComponent = File(parent, "gradle-component-v1")
        val managedJdk = File(jdkComponent, "jdk17")
        executable(managedJdk, "bin/java")
        executable(managedJdk, "bin/javac")
        executable(managedJdk, "bin/jlink")
        executable(managedJdk, "bin/jmod")
        executable(managedJdk, "lib/jspawnhelper")
        file(managedJdk, "lib/jrt-fs.jar")
        file(managedJdk, "lib/modules")
        file(managedJdk, "lib/deps/libexample.so")
        val managedSdk = File(sdkComponent, "sdk")
        file(managedSdk, "platforms/android-35/android.jar")
        executable(managedSdk, "build-tools/35.0.0/aapt2")
        val managedGradle = File(gradleComponent, "gradle-8.9")
        file(managedGradle, "bin/gradle")
        file(managedGradle, "lib/gradle-gradle-cli-main-8.9.jar")
        val active = mapOf(
            AndroidBuildToolchains.JDK_COMPONENT to AndroidBuildToolchains.Component(jdkComponent, "17.0.21"),
            AndroidBuildToolchains.SDK_COMPONENT to AndroidBuildToolchains.Component(sdkComponent, "35"),
            AndroidBuildToolchains.GRADLE_COMPONENT to AndroidBuildToolchains.Component(gradleComponent, "8.9"),
        )
        fun tools() = AndroidBuildToolchains(root, File(parent, "old-cache"), null, managedComponents = active)
        val tools = tools()
        val components = tools.status().getJSONObject("components")
        assertEquals("17.0.21", components.getJSONObject("android-jdk").getString("version"))
        assertEquals(managedSdk.path, components.getJSONObject("android-sdk").getString("home"))
        assertTrue(components.getJSONObject("android-gradle").getBoolean("ready"))
        assertTrue(tools.status().getJSONObject("gradle").getBoolean("ready"))
        assertEquals(managedJdk.path, tools.terminalEnvironment()["JAVA_HOME"])
        assertTrue(tools.terminalEnvironment().getValue("AIJS_ANDROID_JDK_LIB_PATH").contains(File(managedJdk, "lib/deps").path))
        assertFalse(tools.terminalEnvironment().containsKey("LD_LIBRARY_PATH"))

        val manual = File(parent, "manual-jdk")
        executable(manual, "bin/java")
        executable(manual, "bin/javac")
        tools.update(JSONObject().put("jdkHome", manual.path))
        assertEquals(manual.canonicalPath, tools().terminalEnvironment()["JAVA_HOME"])
        val project = File(parent, "project")
        val override = File(project, "jdk")
        executable(override, "bin/java")
        executable(override, "bin/javac")
        val externalProject = Properties().apply { setProperty("java.home", "jdk") }
        assertEquals(override.canonicalFile, tools().gradleJdk(project, externalProject))
    }

    @Test fun managedJdkNeedsExecutableJlinkAndSpawnHelperToBeGradleReady() {
        val parent = temporaryFolder.newFolder()
        val jdk = File(parent, "component")
        executable(jdk, "bin/java")
        executable(jdk, "bin/javac")
        val state = mapOf(AndroidBuildToolchains.JDK_COMPONENT to AndroidBuildToolchains.Component(jdk, "17"))
        val tools = AndroidBuildToolchains(File(parent, "shared"), File(parent, "cache"), null, managedComponents = state)
        val status = tools.status().getJSONObject("components").getJSONObject("android-jdk")
        assertTrue(status.getBoolean("installed"))
        assertFalse(status.getBoolean("ready"))
        assertNull(tools.terminalEnvironment()["JAVA_HOME"])
    }

    @Test fun checksPinnedWrappersAgainstTheActiveGradleDistributionMetadata() {
        val parent = temporaryFolder.newFolder()
        val component = File(parent, "component")
        val gradle = File(component, "gradle-8.9")
        file(gradle, "bin/gradle")
        file(gradle, "lib/gradle-gradle-cli-main-8.9.jar")
        val hash = "a".repeat(64)
        file(gradle, "aijs-distribution.properties").writeText("""
            distributionUrl=https://services.gradle.org/distributions/gradle-8.9-bin.zip
            distributionSha256Sum=$hash
        """.trimIndent())
        val active = mapOf(AndroidBuildToolchains.GRADLE_COMPONENT to AndroidBuildToolchains.Component(component, "8.9"))
        val tools = AndroidBuildToolchains(File(parent, "shared"), File(parent, "cache"), null, managedComponents = active)
        val wrapper = Properties().apply {
            setProperty("distributionUrl", "https://downloads.gradle.org/distributions/gradle-8.9-bin.zip")
            setProperty("distributionSha256Sum", hash)
        }
        assertTrue(tools.matchesWrapper(gradle, wrapper))
        wrapper.setProperty("distributionSha256Sum", "b".repeat(64))
        assertFalse(tools.matchesWrapper(gradle, wrapper))
        wrapper.setProperty("distributionSha256Sum", hash)
        wrapper.setProperty("distributionUrl", "https://downloads.gradle.org/distributions/gradle-8.9-all.zip")
        assertFalse(tools.matchesWrapper(gradle, wrapper))
    }

    private fun file(root: File, path: String): File = File(root, path).apply {
        requireNotNull(parentFile).mkdirs()
        writeText("fixture")
    }

    private fun executable(root: File, path: String): File = file(root, path).apply { setExecutable(true) }

    private fun writeDexJar(root: File, path: String): File = File(root, path).apply {
        requireNotNull(parentFile).mkdirs()
        ZipOutputStream(outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("classes.dex"))
            zip.write("dex\n035\u0000".toByteArray())
            zip.closeEntry()
        }
    }
}
