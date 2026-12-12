package com.jdkshen.aijspro.autojs.build

import android.content.Context
import android.os.Build
import com.jdkshen.aijspro.mcp.ToolkitComponentsProvider
import com.jdkshen.aijspro.mcp.ToolkitIo
import com.stardust.autojs.runtime.tool.ToolchainRuntime
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.util.Properties
import java.util.zip.ZipFile

/** Resolves the same on-device toolchain for the settings page and build jobs. */
internal class AndroidBuildToolchains(
    val root: File,
    private val legacyGradleHome: File,
    private val resources: File?,
    private val resourceVersion: String = "",
    val canExecutePrivate: Boolean = true,
    private val privateData: File = root,
    private val sdkInt: Int = 26,
    private val environment: Map<String, String> = emptyMap(),
    private val managedComponents: Map<String, Component> = emptyMap(),
) {
    internal data class Component(val directory: File?, val version: String = "", val error: String = "")
    internal data class Executable(val file: File, val libraryDir: File? = null)
    internal data class JavaTools(val mode: String, val compiler: File?, val jdk: File? = null)
    internal data class ResourceTools(val aapt: Executable?, val androidJar: File?)

    private val settingsFile = File(root, "settings.properties")
    private val distributionVersion = Regex("gradle-([A-Za-z0-9.\\-]+)-(?:bin|all)\\.zip")
    private val launcherVersion = Regex("gradle-(?:launcher|gradle-cli-main)-([A-Za-z0-9.\\-]+)\\.jar")

    private val loadedSettings = runCatching {
        ToolkitIo.withFileLocks(listOf(settingsFile)) { readProperties(settingsFile) }
    }.onFailure { if (it is InterruptedException) throw it }
    private val settings = loadedSettings.getOrDefault(Properties())

    fun update(patch: JSONObject) {
        val changes = keys.mapNotNull { key ->
            if (!patch.has(key)) return@mapNotNull null
            val supplied = patch.get(key)
            require(supplied is String) { "$key 必须是目录路径字符串" }
            val path = supplied.trim()
            require(path.length <= 4096 && path.none { it.isISOControl() }) { "$key 的目录路径无效" }
            val directory = path.takeIf(String::isNotEmpty)?.let(::File)
            require(directory == null || directory.isAbsolute) { "$key 需要绝对目录路径" }
            require(directory == null || !directory.exists() || directory.isDirectory) { "$key 指向的路径不是目录" }
            key to directory?.canonicalPath
        }
        if (changes.isEmpty()) return
        ToolkitIo.withFileLocks(listOf(settingsFile)) {
            require(root.isDirectory || root.mkdirs() || root.isDirectory) { "无法创建共享工具链目录：$root" }
            val current = runCatching { readProperties(settingsFile) }.getOrDefault(Properties())
            changes.forEach { (key, value) -> if (value == null) current.remove(key) else current.setProperty(key, value) }
            ToolkitIo.atomic(settingsFile) { staged -> staged.outputStream().use { current.store(it, null) } }
        }
    }

    fun status(): JSONObject {
        val project = Properties()
        val java = javaTools(root, project)
        val resource = resourceTools(root, project)
        val jdk = gradleJdk(root, project)
        val sdk = sdkHome(root, project)
        val gradle = gradleHome()
        val caches = gradleUserHomes(root, project)
        val cachedHome = caches.firstOrNull(::hasWrapperCache)
        val shared = JSONObject()
        keys.forEach { shared.put(it, settings.getProperty(it).orEmpty()) }
        val components = JSONObject()
        managedIds.forEach { id ->
            val component = managedComponents[id]
            val home = installedHome(id)
            components.put(id, JSONObject().put("installed", component?.directory != null)
                .put("version", component?.version.orEmpty()).put("directory", component?.directory?.path.orEmpty())
                .put("home", home?.path.orEmpty()).put("ready", home != null && managedReady(id, home))
                .put("error", component?.error.orEmpty()))
        }
        val missingJava = buildList {
            if (sdkInt < 26) add("android26")
            if (java.compiler == null) add("javaCompiler")
            if (resource.aapt == null) add("aapt2")
            if (resource.androidJar == null) add("androidJar")
        }
        val missingGradle = buildList {
            if (sdkInt < 26) add("android26")
            if (jdk == null) add("jdk")
            if (sdk == null) add("sdk") else if (!hasSdkBuildTools(sdk)) add("sdkBuildTools")
            if (sdk != null && gradleAapt(sdk) == null) add("aapt2")
            if (gradle == null && cachedHome == null) add("gradleDistribution")
        }
        return JSONObject().put("schemaVersion", 1).put("root", root.path)
            .put("configuration", shared).put("verified", false)
            .put("settingsError", loadedSettings.exceptionOrNull()?.message.orEmpty())
            .put("apkResources", JSONObject().put("installed", resources != null).put("version", resourceVersion))
            .put("components", components)
            .put("java", JSONObject().put("ready", missingJava.isEmpty()).put("verified", false)
                .put("compiler", java.mode).put("compilerPath", java.compiler?.path.orEmpty())
                .put("aapt2Path", resource.aapt?.file?.path.orEmpty())
                .put("androidJarPath", resource.androidJar?.path.orEmpty()).put("missing", JSONArray(missingJava)))
            .put("gradle", JSONObject().put("ready", missingGradle.isEmpty()).put("verified", false)
                .put("jdkHome", jdk?.path.orEmpty()).put("sdkHome", sdk?.path.orEmpty())
                .put("gradleHome", gradle?.path.orEmpty()).put("gradleUserHome", (cachedHome ?: caches.first()).path)
                .put("wrapperCachePresent", cachedHome != null).put("checksWrapperPerProject", true)
                .put("missing", JSONArray(missingGradle)))
    }

    fun terminalEnvironment(): Map<String, String> {
        val config = Properties()
        val jdk = gradleJdk(root, config)
        val sdk = sdkHome(root, config)
        val gradle = gradleHome()
        val caches = gradleUserHomes(root, config)
        return environmentFor(jdk, sdk, gradle, caches.firstOrNull(::hasWrapperCache) ?: caches.first())
    }

    fun environmentFor(jdk: File?, sdk: File?, gradle: File?, gradleUserHome: File): Map<String, String> = buildMap {
        jdk?.let {
            put("JAVA_HOME", it.path)
            val libraries = jdkLibraryPaths(it)
            if (libraries.isNotEmpty()) put("AIJS_ANDROID_JDK_LIB_PATH", libraries.joinToString(File.pathSeparator))
        }
        sdk?.let { put("ANDROID_HOME", it.path); put("ANDROID_SDK_ROOT", it.path) }
        gradle?.let { put("GRADLE_HOME", it.path) }
        put("GRADLE_USER_HOME", gradleUserHome.path)
        val bins = listOfNotNull(jdk?.let { File(it, "bin") }, gradle?.let { File(it, "bin") })
        if (bins.isNotEmpty()) put("AIJS_ANDROID_TOOLCHAIN_PATH", bins.joinToString(File.pathSeparator) { it.path })
    }

    fun jdkLibraryPaths(jdk: File): List<String> = listOf("lib/deps", "lib/server", "lib")
        .map { File(jdk, it) }.filter(File::isDirectory).map { it.path }

    fun javaTools(project: File, config: Properties): JavaTools {
        val explicitEcj = propertyPath(project, config, "aijs.ecj.dex.path")
        if (explicitEcj != null) return JavaTools("ecj", explicitEcj.takeIf(::hasDex))
        val configuredJdk = projectJdk(project, config) ?: settingPath("jdkHome")
        val explicitJavac = configuredJdk?.let { executable(it, "bin/javac") }
        if (explicitJavac != null) return JavaTools("javac", explicitJavac, configuredJdk)
        val ecj = listOfNotNull(resources?.let { File(it, "ecj.dex.jar") }, File(root, "ecj.dex.jar"))
            .firstOrNull(::hasDex)
        if (ecj != null) return JavaTools("ecj", ecj)
        val jdk = configuredJdk ?: jdkHomes().firstOrNull { executable(it, "bin/javac") != null }
        val javac = jdk?.let { executable(it, "bin/javac") } ?: if (configuredJdk == null) onPath("javac") else null
        return JavaTools(if (javac == null) "" else "javac", javac, jdk)
    }

    fun resourceTools(project: File, config: Properties): ResourceTools {
        val sdk = sdkHome(project, config)
        val projectSdk = propertyPath(project, config, "sdk.dir")
        val preferred = sdkAapt(projectSdk)
        val bundled = componentAapt()
        val androidJar = androidJar(sdk) ?: resources?.let { File(it, "android.jar").takeIf(::readableFile) }
        return ResourceTools(preferred ?: bundled ?: sdkAapt(sdk), androidJar)
    }

    fun gradleJdk(project: File, config: Properties): File? {
        val explicit = projectJdk(project, config)
        if (explicit != null) return explicit.takeIf(::hasJdk)
        return jdkHomes().firstOrNull(::hasJdk)
    }

    fun sdkHome(project: File, config: Properties): File? = locations(
        propertyPath(project, config, "sdk.dir"), "sdkHome", "sdk", SDK_COMPONENT, "ANDROID_HOME", "ANDROID_SDK_ROOT",
    ).firstOrNull { androidJar(it) != null }

    fun hasSdkBuildTools(sdk: File): Boolean = File(sdk, "build-tools").listFiles().orEmpty()
        .any { it.isDirectory && (readableFile(File(it, "source.properties")) || readableFile(File(it, "aapt2"))) }

    fun gradleAapt(sdk: File): Executable? = sdkAapt(sdk) ?: componentAapt()

    fun gradleHome(): File? = locations(null, "gradleHome", "gradle", GRADLE_COMPONENT, "GRADLE_HOME")
        .plus(pathHome("gradle", "gradleHome")).filterNotNull()
        .firstOrNull { readableFile(File(it, "bin/gradle")) }

    fun gradleUserHomes(project: File, config: Properties): List<File> {
        val explicit = propertyPath(project, config, "aijs.gradle.userHome") ?: settingPath("gradleUserHome")
        if (explicit != null) return listOf(explicit)
        return (environmentPaths("GRADLE_USER_HOME") + listOf(File(root, "gradle-user-home"), legacyGradleHome)).distinct()
    }

    fun matchesWrapper(gradleHome: File, wrapper: Properties): Boolean {
        val uri = runCatching { URI(wrapper.getProperty("distributionUrl").orEmpty()) }.getOrNull() ?: return false
        if (uri.scheme != "https" || uri.host !in setOf("services.gradle.org", "downloads.gradle.org")) return false
        val archive = uri.path.substringAfterLast('/')
        val version = distributionVersion.matchEntire(archive)?.groupValues?.get(1) ?: return false
        val pinned = wrapper.getProperty("distributionSha256Sum").orEmpty()
        if (pinned.isNotBlank()) {
            val active = installedHome(GRADLE_COMPONENT) ?: return false
            if (gradleHome.canonicalFile != active.canonicalFile || !pinned.matches(Regex("[0-9a-fA-F]{64}"))) return false
            val official = runCatching { readProperties(File(active, "aijs-distribution.properties")) }.getOrNull() ?: return false
            val officialUrl = runCatching { URI(official.getProperty("distributionUrl").orEmpty()) }.getOrNull() ?: return false
            if (officialUrl.scheme != "https" || officialUrl.host !in setOf("services.gradle.org", "downloads.gradle.org") ||
                officialUrl.path.substringAfterLast('/') != archive ||
                !pinned.equals(official.getProperty("distributionSha256Sum"), ignoreCase = true)) return false
        }
        return File(gradleHome, "lib").listFiles().orEmpty().any { file ->
            readableFile(file) && launcherVersion.matchEntire(file.name)?.groupValues?.get(1) == version
        }
    }

    private fun projectJdk(project: File, config: Properties): File? = propertyPath(project, config, "java.home")
        ?: propertyPath(project, readProperties(File(project, "gradle.properties")), "org.gradle.java.home")

    private fun jdkHomes(): List<File> = locations(null, "jdkHome", "jdk", JDK_COMPONENT, "JAVA_HOME")
        .plus(pathHome("java", "jdkHome")).filterNotNull().distinct()

    private fun locations(explicit: File?, key: String, directory: String, component: String,
                          vararg envKeys: String): List<File> {
        val configured = explicit ?: settingPath(key)
        if (configured != null) return listOf(configured)
        val managed = installedHome(component)?.takeIf { managedReady(component, it) }
        return (listOfNotNull(managed, File(root, directory)) + environmentPaths(*envKeys)).distinct()
    }

    private fun settingPath(key: String): File? = settings.getProperty(key)?.takeIf(String::isNotBlank)?.let(::File)

    private fun pathHome(command: String, key: String): File? =
        if (settingPath(key) == null) onPath(command)?.parentFile?.parentFile else null

    private fun installedHome(component: String): File? {
        val active = managedComponents[component]?.directory ?: return null
        val conventional = component.removePrefix("android-")
        val layout = when (component) {
            JDK_COMPONENT -> Regex("(?:jdk|java-|openjdk).+")
            SDK_COMPONENT -> Regex("(?:android-sdk|sdk-).*")
            GRADLE_COMPONENT -> Regex("gradle-.+")
            else -> return null
        }
        fun matches(directory: File): Boolean = when (component) {
            JDK_COMPONENT -> readableFile(File(directory, "bin/java")) && readableFile(File(directory, "bin/javac"))
            SDK_COMPONENT -> androidJar(directory) != null
            GRADLE_COMPONENT -> readableFile(File(directory, "bin/gradle"))
            else -> false
        }
        return listOf(active, File(active, conventional)).firstOrNull(::matches)
            ?: active.listFiles().orEmpty().filter { it.isDirectory && layout.matches(it.name) && matches(it) }.singleOrNull()
    }

    private fun managedReady(component: String, home: File): Boolean = when (component) {
        JDK_COMPONENT -> hasJdk(home) && executable(home, "bin/jlink") != null && executable(home, "bin/jmod") != null &&
            executable(home, "lib/jspawnhelper") != null && readableFile(File(home, "lib/jrt-fs.jar")) &&
            readableFile(File(home, "lib/modules"))
        SDK_COMPONENT -> hasSdkBuildTools(home)
        GRADLE_COMPONENT -> File(home, "lib").listFiles().orEmpty().any { readableFile(it) && launcherVersion.matches(it.name) }
        else -> false
    }

    private fun environmentPaths(vararg keys: String): List<File> = keys.mapNotNull { key ->
        environment[key]?.takeIf(String::isNotBlank)?.let(::File)?.takeIf(File::isAbsolute)
    }

    private fun onPath(command: String): File? = environment["PATH"].orEmpty().split(File.pathSeparator)
        .asSequence().filter(String::isNotBlank).map(::File).filter(File::isAbsolute)
        .mapNotNull { executable(it, command) }.firstOrNull()

    private fun hasJdk(directory: File) = executable(directory, "bin/java") != null &&
        executable(directory, "bin/javac") != null

    private fun executable(directory: File, name: String): File? = File(directory, name).takeIf { file ->
        readableFile(file) && file.canExecute() && (canExecutePrivate || !file.canonicalFile.toPath().startsWith(privateData.toPath()))
    }

    private fun androidJar(sdk: File?): File? = sdk?.let { directory ->
        File(directory, "platforms").listFiles().orEmpty()
            .sortedByDescending { it.name.removePrefix("android-").toIntOrNull() ?: 0 }
            .map { File(it, "android.jar") }.firstOrNull(::readableFile)
    }

    private fun sdkAapt(sdk: File?): Executable? = sdk?.let { directory ->
        File(directory, "build-tools").listFiles().orEmpty()
            .sortedWith(compareByDescending<File> { it.name.substringBefore('.').toIntOrNull() ?: -1 }.thenByDescending { it.name })
            .firstNotNullOfOrNull { version ->
                executable(version, "aapt2")?.let { Executable(it, File(version, "lib").takeIf(File::isDirectory)) }
            }
    }

    private fun componentAapt(): Executable? = resources?.let { directory ->
        executable(directory, "bin/aapt2")?.let { Executable(it, File(directory, "lib").takeIf(File::isDirectory)) }
    }

    private fun hasWrapperCache(home: File): Boolean = File(home, "wrapper/dists").listFiles().orEmpty().any { release ->
        release.listFiles().orEmpty().any { install ->
            readableFile(File(install, "${release.name}.zip.ok")) &&
                install.listFiles().orEmpty().any { readableFile(File(it, "bin/gradle")) }
        }
    }

    private fun hasDex(file: File): Boolean = readableFile(file) && runCatching {
        ZipFile(file).use { archive -> archive.getEntry("classes.dex")?.isDirectory == false }
    }.getOrDefault(false)

    companion object {
        internal const val JDK_COMPONENT = "android-jdk"
        internal const val SDK_COMPONENT = "android-sdk"
        internal const val GRADLE_COMPONENT = "android-gradle"
        private val managedIds = listOf(JDK_COMPONENT, SDK_COMPONENT, GRADLE_COMPONENT)
        private val keys = listOf("jdkHome", "sdkHome", "gradleHome", "gradleUserHome")

        fun from(context: Context): AndroidBuildToolchains {
            val sdkInt = Build.VERSION.SDK_INT
            val components = ToolkitComponentsProvider(context)
            fun snapshot(id: String): Component {
                if (sdkInt < 26) return Component(null)
                return runCatching {
                    val status = components.store(id).status()
                    Component(status.optString("directory").takeIf(String::isNotBlank)?.let(::File), status.optString("version"))
                }.getOrElse { Component(null, error = it.message.orEmpty()) }
            }
            val resources = snapshot("apk-resources")
            val privateData = context.applicationInfo.dataDir?.let(::File)?.canonicalFile ?: context.filesDir.canonicalFile
            return AndroidBuildToolchains(File(ToolchainRuntime.root(context), "android"),
                File(context.filesDir, ".gradle"), resources.directory, resources.version,
                ToolchainRuntime.canExecuteDownloaded(context), privateData, sdkInt, System.getenv(),
                managedIds.associateWith(::snapshot))
        }

        private fun readableFile(file: File) = file.isFile && file.canRead()

        private fun readProperties(file: File): Properties = Properties().apply {
            if (file.isFile) file.inputStream().use { load(it) }
        }

        private fun propertyPath(project: File, properties: Properties, key: String): File? =
            properties.getProperty(key)?.takeIf(String::isNotBlank)?.let { path ->
                File(path).let { if (it.isAbsolute) it else File(project, path) }.canonicalFile
            }
    }
}
