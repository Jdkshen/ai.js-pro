package com.jdkshen.aijspro.autojs.build

import android.content.Context
import android.os.Build
import com.android.apksig.ApkSigner
import com.jdkshen.aijspro.autojs.build.sign.AutoSigningIdentity
import com.jdkshen.aijspro.autojs.build.sign.KeyStoreApkSigner
import com.jdkshen.aijspro.mcp.McpAndroidTerminal
import com.jdkshen.aijspro.mcp.ToolkitApkVerifier
import com.jdkshen.aijspro.mcp.ToolkitArchiveAlignment
import com.jdkshen.aijspro.mcp.ToolkitComponentsProvider
import com.jdkshen.aijspro.mcp.ToolkitIo
import com.jdkshen.aijspro.mcp.ToolkitResources
import com.stardust.autojs.runtime.tool.AndroidBuildTool
import org.json.JSONObject
import org.w3c.dom.Element
import org.xml.sax.SAXException
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.math.BigInteger
import java.net.URI
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Properties
import java.util.concurrent.TimeUnit
import java.util.function.Consumer
import java.util.jar.JarFile
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory

/** Android source builds. Script packages use the separate runtime-template pipeline. */
object NativeApkCompiler {
    enum class Route { GRADLE, ANDROID_JAVA }

    private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    private const val ECJ_MAIN = "org.eclipse.jdt.internal.compiler.batch.Main"
    private val packagePattern = Regex("[A-Za-z_][A-Za-z_0-9]*(\\.[A-Za-z_][A-Za-z_0-9]*)+")
    private val dexName = Regex("classes(?:[2-9]|[1-9][0-9]+)?\\.dex")

    @JvmStatic
    fun toolchainStatus(context: Context): JSONObject = AndroidBuildToolchains.from(context).status()

    @JvmStatic
    fun configureToolchain(context: Context, patch: JSONObject): JSONObject {
        AndroidBuildToolchains.from(context).update(patch)
        return toolchainStatus(context)
    }

    @JvmStatic
    fun terminalEnvironment(context: Context): Map<String, String> = AndroidBuildToolchains.from(context).terminalEnvironment()

    @JvmStatic
    fun detect(project: File): Route? {
        if (!project.isDirectory) return null
        if (listOf("settings.gradle", "settings.gradle.kts").any { File(project, it).isFile } ||
            (File(project, "gradlew").isFile &&
                listOf("build.gradle", "build.gradle.kts").any { File(project, it).isFile })) {
            return Route.GRADLE
        }
        return if (listOf("src/main/AndroidManifest.xml", "AndroidManifest.xml").any {
                File(project, it).isFile
            }) Route.ANDROID_JAVA else null
    }

    /** Build into job-private intermediates, verify the APK, then publish the finished file. */
    @JvmStatic
    @Throws(IOException::class)
    fun build(context: Context, project: File, workspace: File, output: File, log: Consumer<String>): File {
        require(Build.VERSION.SDK_INT >= 26) { "Android 原生编译需要 Android 8.0 或更高版本" }
        val root = project.canonicalFile
        val destination = output.canonicalFile
        require(output.name.endsWith(".apk", true)) { "编译输出应为 .apk" }
        require(workspace.isDirectory || workspace.mkdirs()) { "无法创建编译工作目录：$workspace" }
        val compiler = McpAndroidTerminal(context)
        val configurations = properties(File(root, "local.properties"))
        val artifact = when (detect(root)) {
            Route.GRADLE -> ToolkitComponentsProvider(context).acquireUse().use {
                buildGradle(compiler, AndroidBuildToolchains.from(context), root, workspace.canonicalFile, configurations, log)
            }
            Route.ANDROID_JAVA -> buildJava(context, compiler, root, workspace.canonicalFile,
                destination, configurations, log)
            null -> throw IOException("未找到 AndroidManifest.xml 或 Gradle Android 工程：$root")
        }
        require(artifact.canonicalFile != destination) { "输出不能覆盖原始构建产物：$destination" }
        log.accept("验证 APK：${artifact.name}")
        val verified = ToolkitApkVerifier.inspect(artifact)
        if (verified.getAsJsonObject("signature")?.get("verified")?.asBoolean != true ||
            verified.getAsJsonObject("checks")?.getAsJsonObject("zip")?.get("status")?.asString != "valid") {
            throw IOException("APK 签名或 ZIP 校验失败：${verified.get("issues")}")
        }
        require(destination.parentFile?.let { it.isDirectory || it.mkdirs() } == true) {
            "无法创建 APK 输出目录：${destination.parentFile}"
        }
        ToolkitIo.atomic(destination) { staged ->
            artifact.inputStream().use { input -> staged.outputStream().use { input.copyTo(it) } }
        }
        return destination
    }

    private fun buildJava(
        context: Context,
        terminal: McpAndroidTerminal,
        root: File,
        work: File,
        output: File,
        config: Properties,
        log: Consumer<String>,
    ): File {
        val layout = javaLayout(root)
        val components = ToolkitComponentsProvider(context)
        components.acquireUse().use {
            val toolchains = AndroidBuildToolchains.from(context)
            val tools = toolchains.resourceTools(root, config)
            val aapt = tools.aapt ?: throw IOException("缺少可执行的 AAPT2，请在共享工具链安装或更新 APK 资源组件")
            val androidJar = tools.androidJar ?: throw IOException("缺少 android.jar，请在共享工具链安装 APK 资源组件或指定 Android SDK")
            val java = resolveJavaCommand(work, toolchains, toolchains.javaTools(root, config))

            val generated = File(work, "generated").apply { require(mkdirs() || isDirectory) }
            val classes = File(work, "classes").apply { require(mkdirs() || isDirectory) }
            val dex = File(work, "dex").apply { require(mkdirs() || isDirectory) }
            val libs = File(root, "libs").listFiles { file ->
                file.isFile && file.name.endsWith(".jar", ignoreCase = true)
            }.orEmpty().sortedBy { it.name }
            val sourceFiles = layout.java.walkTopDown().onEnter { file ->
                !Files.isSymbolicLink(file.toPath()) &&
                    file.name !in setOf("build", ".gradle", ".git")
            }.filter { file ->
                file.isFile && file.extension == "java" && !Files.isSymbolicLink(file.toPath())
            }.sortedBy { it.path }.toList()
            require(sourceFiles.isNotEmpty()) { "未找到 Java 源码：${layout.java}" }
            val env = aapt.libraryDir?.let { mapOf("LD_LIBRARY_PATH" to it.path) }.orEmpty()
            val compiledRes = File(work, "compiled-res.zip")
            if (layout.res.isDirectory) {
                run(terminal, work, "AAPT2 编译资源", listOf(
                    aapt.file.path, "compile", "--dir", layout.res.path, "-o", compiledRes.path,
                ), env, log, 120)
            }
            val resourceApk = File(work, "resources.apk")
            val link = mutableListOf(aapt.file.path, "link", "-o", resourceApk.path,
                "--manifest", layout.manifest.path, "-I", androidJar.path, "--java", generated.path,
                "--min-sdk-version", layout.minApi.toString(), "--target-sdk-version", layout.targetApi.toString())
            if (layout.assets.isDirectory) link += listOf("-A", layout.assets.path)
            if (compiledRes.isFile) link += compiledRes.path
            run(terminal, work, "AAPT2 链接与生成 R.java", link, env, log, 120)

            val javacArgs = mutableListOf("-encoding", "UTF-8", "-source", "8", "-target", "8",
                "-bootclasspath", androidJar.path, "-proc:none", "-d", classes.path)
            if (libs.isNotEmpty()) javacArgs += listOf("-classpath", libs.joinToString(File.pathSeparator) { it.path })
            javacArgs += sourceFiles.map { it.path }
            javacArgs += generated.walkTopDown().filter { it.isFile && it.extension == "java" }.map { it.path }
            val argFile = File(work, "javac.rsp")
            argFile.writeText(javacArgs.joinToString("\n", postfix = "\n", transform = ::javaArgument), Charsets.UTF_8)
            run(terminal, work, "Java 编译", java.argv + "@${argFile.path}", java.env, log, 180)

            val classesJar = File(work, "classes.jar")
            zipClasses(classes, classesJar)
            run(terminal, work, "D8 生成 DEX", listOf(
                "/system/bin/app_process", "/system/bin", AndroidBuildTool::class.java.name, "d8",
                "--min-api", layout.minApi.toString(), "--lib", androidJar.path,
                "--output", dex.path, classesJar.path,
            ) + libs.map { it.path }, mapOf("CLASSPATH" to context.applicationInfo.sourceDir), log, 180)

            val unsigned = File(work, "unsigned.apk")
            mergeDex(resourceApk, dex, unsigned)
            log.accept("ZIP 对齐与签名")
            ToolkitArchiveAlignment.align(unsigned, forceStored = true)
            val keySigner = AutoSigningIdentity.signer(output.parentFile, layout.packageName)
                as? KeyStoreApkSigner ?: throw IOException("无法取得本机 APK 签名身份")
            val key = keySigner.signingKey
            val signer = ApkSigner.SignerConfig.Builder(keySigner.label.ifBlank { "aijspro" },
                key.privateKey, key.certificateChain.toList()).build()
            val signed = File(work, "signed.apk")
            ApkSigner.Builder(listOf(signer))
                .setInputApk(unsigned).setOutputApk(signed)
                .setMinSdkVersion(layout.minApi)
                .setV1SigningEnabled(true).setV2SigningEnabled(true).setV3SigningEnabled(true)
                .setAlignmentPreserved(true).setLibraryPageAlignmentBytes(16384)
                .build().sign()
            return signed
        }
    }

    private data class JavaLayout(
        val manifest: File, val java: File, val res: File, val assets: File,
        val packageName: String, val minApi: Int, val targetApi: Int,
    )

    private fun javaLayout(root: File): JavaLayout {
        val main = File(root, "src/main")
        val directory = if (File(main, "AndroidManifest.xml").isFile) main else root
        val manifest = File(directory, "AndroidManifest.xml")
        val java = if (directory == main) File(main, "java") else
            File(root, "src/java").takeIf(File::isDirectory) ?: File(root, "src")
        require(java.isDirectory) { "未找到 Java 源码目录：$java" }
        require(!File(directory, "kotlin").exists() && !File(directory, "cpp").exists() &&
            !File(directory, "jniLibs").exists()) { "Kotlin、C/C++ 或 JNI 库工程请使用 Android Gradle 工程编译" }
        val manifestText = manifest.readText(Charsets.UTF_8)
        ToolkitResources.safeXml(manifestText)
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }
        val parser = factory.newDocumentBuilder().apply {
            setEntityResolver { _, _ -> throw SAXException("Manifest 不允许外部实体") }
        }
        val document = manifestText.byteInputStream(Charsets.UTF_8).use { parser.parse(it) }
        val element = document.documentElement
        val packageName = element.getAttribute("package")
        require(element.tagName == "manifest" && packagePattern.matches(packageName)) {
            "AndroidManifest.xml 必须包含有效的 package"
        }
        val sdk = element.getElementsByTagName("uses-sdk").item(0) as? Element
        fun api(name: String, fallback: Int): Int {
            val value = sdk?.getAttributeNS(ANDROID_NS, name).orEmpty()
            if (value.isEmpty()) return fallback
            return value.toIntOrNull()?.takeIf { it > 0 } ?: throw IOException("Manifest 中的 $name 必须是数字")
        }
        val min = api("minSdkVersion", 26)
        val target = api("targetSdkVersion", maxOf(28, min))
        require(target >= min) { "targetSdkVersion 不能低于 minSdkVersion" }
        return JavaLayout(manifest, java.canonicalFile, File(directory, "res"), File(directory, "assets"),
            packageName, min, target)
    }

    private data class JavaCommand(val argv: List<String>, val env: Map<String, String> = emptyMap())

    private fun resolveJavaCommand(work: File, toolchains: AndroidBuildToolchains,
                                   java: AndroidBuildToolchains.JavaTools): JavaCommand {
        val compiler = java.compiler ?: throw IOException(if (java.mode == "ecj")
            "配置的 ECJ 工具无法读取或缺少 classes.dex，请核对 aijs.ecj.dex.path"
        else "缺少 Java 源码编译器，请在共享工具链安装或更新 APK 资源组件，或选用手机可运行的 JDK")
        if (java.mode == "ecj") {
            // ART rejects writable external DEX. Seal the app-private copy before populating it.
            val staged = File.createTempFile("ecj-", ".dex.jar", work)
            staged.outputStream().use { output ->
                require(staged.setReadOnly()) { "无法将 ECJ 工具副本设置为只读：$staged" }
                compiler.inputStream().use { it.copyTo(output) }
            }
            return JavaCommand(listOf("/system/bin/app_process", "/system/bin", ECJ_MAIN),
                mapOf("CLASSPATH" to staged.path))
        }
        val env = mutableMapOf<String, String>()
        java.jdk?.let { jdk ->
            env["JAVA_HOME"] = jdk.path
            libraryPath(toolchains.jdkLibraryPaths(jdk), System.getenv("LD_LIBRARY_PATH"))?.let { env["LD_LIBRARY_PATH"] = it }
        }
        return JavaCommand(listOf(compiler.path), env)
    }

    private fun buildGradle(terminal: McpAndroidTerminal, toolchains: AndroidBuildToolchains, root: File,
                            work: File, config: Properties, log: Consumer<String>): File {
        val jdk = toolchains.gradleJdk(root, config)
            ?: throw IOException("缺少手机可运行的 JDK，请在共享工具链设置 JDK 目录")
        val sdk = toolchains.sdkHome(root, config)
            ?: throw IOException("缺少 Android SDK 平台，请在共享工具链设置包含 platforms/android-*/android.jar 的 SDK 目录")
        require(toolchains.hasSdkBuildTools(sdk)) { "Android SDK 缺少 build-tools：$sdk" }
        val wrapper = File(root, "gradlew")
        val wrapperProperties = File(root, "gradle/wrapper/gradle-wrapper.properties")
        val wrapperJar = File(root, "gradle/wrapper/gradle-wrapper.jar")
        val usesWrapper = wrapper.exists() || wrapperProperties.exists() || wrapperJar.exists()
        if (usesWrapper) require(wrapper.isFile && wrapperProperties.isFile && wrapperJar.isFile) {
            "Gradle 工程缺少完整的 gradlew 包装器"
        }
        val wrapperSettings = properties(wrapperProperties)
        val gradleHomes = toolchains.gradleUserHomes(root, config)
        val cached = if (usesWrapper) gradleHomes.firstOrNull { gradleIsCached(root, it, wrapperSettings) } else null
        val sharedDistribution = toolchains.gradleHome()
        val wrapperExecutable = if (cached != null) wrapper else null
        val directDistribution = if (wrapperExecutable == null) sharedDistribution?.takeIf {
            !usesWrapper || toolchains.matchesWrapper(it, wrapperSettings)
        } else null
        val launcher = wrapperExecutable ?: directDistribution?.let { File(it, "bin/gradle") }
            ?: throw IOException(if (usesWrapper) "共享工具链缺少与项目对应的 Gradle Wrapper 发行版，请准备该版本缓存"
                else "共享工具链缺少 Gradle 发行版，请设置 Gradle 目录")
        val gradleUserHome = cached ?: gradleHomes.first()
        require(gradleUserHome.isDirectory || gradleUserHome.mkdirs() || gradleUserHome.isDirectory) {
            "无法创建 Gradle 用户目录：$gradleUserHome"
        }
        val task = config.getProperty("aijs.gradle.task", "assembleDebug").trim()
        require(Regex(":?(?:[A-Za-z_0-9.-]+:)*[A-Za-z_0-9-]+").matches(task)) { "Gradle 编译任务名称无效" }
        val env = toolchains.environmentFor(jdk, sdk, directDistribution, gradleUserHome).toMutableMap()
        val temp = File(work, "gradle-tmp").apply { require(isDirectory || mkdirs()) { "无法创建 Gradle 临时目录：$this" } }
        env["TMPDIR"] = temp.path
        val direct = if (config.getProperty("aijs.gradle.useShellLauncher").equals("true", ignoreCase = true)) null
            else gradleJavaEntry(launcher, wrapperJar.takeIf { wrapperExecutable != null }, directDistribution)
        val inherited = System.getenv()
        val defaultProperties = gradleJvmDefaults(launcher.name, temp, terminal.environment.getValue("HOME"), inherited)
        val launch = if (direct != null) {
            listOf(File(jdk, "bin/java").path) + direct.jvmOptions + defaultProperties +
                jvmOptions(inherited["JAVA_OPTS"]) + jvmOptions(inherited["GRADLE_OPTS"]) + direct.arguments
        } else listOf("/system/bin/sh", launcher.path)
        if (defaultProperties.isNotEmpty()) {
            val childOptions = defaultProperties.joinToString(" ") { "\"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\"" }
            env["JAVA_TOOL_OPTIONS"] = listOf(childOptions, inherited["JAVA_TOOL_OPTIONS"].orEmpty())
                .filter(String::isNotBlank).joinToString(" ")
        }
        val argv = (launch + listOf(task, "--no-daemon", "--console=plain")).toMutableList()
        val aaptProperty = "android.aapt2FromMavenOverride"
        val aaptOverride = properties(File(root, "gradle.properties")).getProperty(aaptProperty)
            ?: properties(File(gradleUserHome, "gradle.properties")).getProperty(aaptProperty)
            ?: System.getenv("ORG_GRADLE_PROJECT_$aaptProperty")
        val nativeLibraries = toolchains.jdkLibraryPaths(jdk).toMutableList()
        if (aaptOverride.isNullOrBlank()) {
            val selected = toolchains.gradleAapt(sdk) ?: throw IOException("Gradle 缺少手机可运行的 AAPT2，请安装 APK 资源组件")
            val aaptLauncher = if (toolchains.canExecutePrivate) gradleAaptLauncher(work, selected, inherited["LD_LIBRARY_PATH"])
                else selected.file.also { selected.libraryDir?.path?.let { nativeLibraries += it } }
            argv += "-P$aaptProperty=${aaptLauncher.path}"
        }
        libraryPath(nativeLibraries, inherited["LD_LIBRARY_PATH"])?.let { env["LD_LIBRARY_PATH"] = it }
        if (config.getProperty("aijs.gradle.offline").equals("true", ignoreCase = true)) argv += "--offline"
        val explicit = config.getProperty("aijs.gradle.apk")?.trim()?.takeIf(String::isNotEmpty)
            ?.let { configuredFile(root, it) }
        val report = File.createTempFile("apk-outputs-", ".jsonl", work)
        val observer = File(work, "apk-outputs.init.gradle").apply { writeText(gradleOutputObserver) }
        env["AIJS_APK_OUTPUT_REPORT"] = report.path
        env["AIJS_APK_TASK"] = task
        // A task execution listener must run on every invocation, including incremental builds.
        argv += listOf("--init-script", observer.path, "-Dorg.gradle.configuration-cache=false")
        run(terminal, root, "Gradle $task", argv, env, log, 900)
        return selectGradleApk(report, explicit)
    }

    // Use the actual task graph. A directory scan can return stale APKs from a different
    // module or variant, and comparing timestamps rejects valid UP-TO-DATE builds.
    internal val gradleOutputObserver = """
        if (gradle.parent == null) {
            def report = new File(System.getenv("AIJS_APK_OUTPUT_REPORT"))
            def target = System.getenv("AIJS_APK_TASK")
            def separator = target.lastIndexOf(':')
            def requested = target.substring(separator + 1)
            def module = separator < 0 ? null : target.substring(0, separator)
            if (module != null && !module.startsWith(':')) module = ':' + module
            gradle.taskGraph.afterTask { task, state ->
                if (state.failure || state.noSource ||
                    (state.skipped && !state.upToDate && state.skipMessage != "FROM-CACHE")) return
                if (!task.name.startsWith("package") && task.name != requested) return
                if (module != null && task.project.path != module) return
                if (requested.startsWith("assemble") && task.name.startsWith("package")) {
                    def variant = requested.substring("assemble".length())
                    def packaged = task.name.substring("package".length())
                    if (!packaged.startsWith(variant) && !packaged.endsWith(variant)) return
                }
                task.outputs.files.files.each { output ->
                    if (output.isDirectory()) output = new File(output, "output-metadata.json")
                    if (output.isFile() && (output.name == "output-metadata.json" || output.name.endsWith(".apk"))) {
                        def entry = [task: task.name, path: output.absolutePath]
                        synchronized (report) {
                            report.append(groovy.json.JsonOutput.toJson(entry) + '\n', 'UTF-8')
                        }
                    }
                }
            }
        }
    """.trimIndent()

    internal fun selectGradleApk(report: File, explicit: File?): File {
        val candidates = linkedSetOf<File>()
        fun add(file: File) {
            if (file.isFile && file.extension.equals("apk", true) && !Files.isSymbolicLink(file.toPath())) {
                candidates.add(file.canonicalFile)
            }
        }
        report.forEachLine { line ->
            val row = JSONObject(line)
            val output = File(row.getString("path"))
            if (output.name != "output-metadata.json") {
                add(output)
                return@forEachLine
            }
            if (!output.isFile || Files.isSymbolicLink(output.toPath())) return@forEachLine
            val metadata = JSONObject(output.readText())
            if (metadata.optJSONObject("artifactType")?.optString("type") != "APK") return@forEachLine
            val variant = metadata.getString("variantName")
            if (!row.getString("task").equals("package$variant", ignoreCase = true)) return@forEachLine
            val directory = requireNotNull(output.parentFile).canonicalFile
            val files = metadata.getJSONArray("elements")
            for (i in 0 until files.length()) {
                val apk = File(directory, files.getJSONObject(i).getString("outputFile"))
                if (apk.canonicalFile.toPath().startsWith(directory.toPath())) add(apk)
            }
        }
        if (explicit != null) {
            return candidates.firstOrNull { it == explicit.canonicalFile }
                ?: throw IOException("配置的 APK 不在本次 Gradle 任务的输出中，请检查 aijs.gradle.task 和 aijs.gradle.apk：$explicit")
        }
        return candidates.singleOrNull() ?: throw IOException(
            "本次 Gradle 任务有 ${candidates.size} 个 APK 输出，请检查任务并在 local.properties 设置 aijs.gradle.apk")
    }

    private fun libraryPath(prefix: List<String>, inherited: String?): String? =
        (prefix + inherited.orEmpty().split(File.pathSeparator)).filter(String::isNotBlank).distinct()
            .takeIf { it.isNotEmpty() }?.joinToString(File.pathSeparator)

    internal fun gradleAaptLauncher(work: File, aapt: AndroidBuildToolchains.Executable, inherited: String?): File {
        val libraries = aapt.libraryDir ?: return aapt.file
        val ldPath = requireNotNull(libraryPath(listOf(libraries.path), inherited))
        val directory = File(work, "gradle-aapt2")
        require(directory.isDirectory || directory.mkdirs()) { "无法创建 Gradle AAPT2 启动目录：$directory" }
        return File(directory, "aapt2").apply {
            writeText("#!/system/bin/sh\nexport LD_LIBRARY_PATH=${McpAndroidTerminal.quote(ldPath)}\n" +
                "exec ${McpAndroidTerminal.quote(aapt.file.path)} \"\$@\"\n", Charsets.UTF_8)
            require(setExecutable(true, true) || canExecute()) { "无法设置 Gradle AAPT2 启动权限：$this" }
        }
    }

    internal data class GradleJavaEntry(val arguments: List<String>, val jvmOptions: List<String>)

    internal fun gradleJavaEntry(script: File, wrapperJar: File?, distribution: File?): GradleJavaEntry? {
        if (script.length() > 128 * 1024) return null
        val content = script.readText(Charsets.UTF_8)
        if (!content.contains("Gradle start up script for")) return null
        val defaults = Regex("(?m)^DEFAULT_JVM_OPTS=([^\\r\\n]*)").find(content)?.groupValues?.get(1)
        val jvm = if (defaults != null && '$' !in defaults) jvmOptions(jvmOptions(defaults).singleOrNull()).toMutableList()
            else mutableListOf("-Xmx64m", "-Xms64m")
        if (wrapperJar != null) {
            val wrapperMain = "org.gradle.wrapper.GradleWrapperMain"
            if (wrapperMain !in content || "gradle-wrapper.jar" !in content ||
                !containsGradleClass(wrapperJar, wrapperMain)) return null
            return GradleJavaEntry(listOf("-classpath", wrapperJar.path, wrapperMain), jvm)
        }
        if (distribution == null) return null
        val main = "org.gradle.launcher.GradleMain"
        val jarName = Regex("gradle-(?:gradle-cli-main|launcher)-[A-Za-z0-9.\\-]+\\.jar")
        val launcher = File(distribution, "lib").listFiles().orEmpty()
            .filter { it.isFile && jarName.matches(it.name) && it.name in content }.sortedBy { it.name }
            .firstOrNull { containsGradleClass(it, main) } ?: return null
        val version = launcher.name.removePrefix("gradle-gradle-cli-main-").removePrefix("gradle-launcher-").removeSuffix(".jar")
        val agent = File(distribution, "lib/agents/gradle-instrumentation-agent-$version.jar")
        if (agent.isFile && agent.name in content && jvm.none { it.startsWith("-javaagent:") }) jvm += "-javaagent:${agent.path}"
        val manifestMain = JarFile(launcher).use { it.manifest?.mainAttributes?.getValue("Main-Class") }
        val args = if ("-jar" in content && manifestMain == main) listOf("-jar", launcher.path)
            else listOf("-classpath", launcher.path, main)
        return GradleJavaEntry(args, jvm)
    }

    private fun containsGradleClass(jar: File, mainClass: String): Boolean = runCatching {
        JarFile(jar).use { it.getEntry(mainClass.replace('.', '/') + ".class") != null }
    }.getOrDefault(false)

    internal fun gradleJvmDefaults(name: String, temp: File, home: String, env: Map<String, String>): List<String> {
        val overrides = listOf("JAVA_OPTS", "GRADLE_OPTS", "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS")
            .flatMap { jvmOptions(env[it]) }
        return mapOf("org.gradle.appname" to name, "org.gradle.native" to "false", "java.io.tmpdir" to temp.path,
            "user.home" to home).filterKeys { key -> overrides.none { it == "-D$key" || it.startsWith("-D$key=") } }
            .map { (key, value) -> "-D$key=$value" }
    }

    internal fun jvmOptions(text: String?): List<String> {
        if (text.isNullOrBlank()) return emptyList()
        val tokens = ArrayList<String>()
        val token = StringBuilder()
        var quote: Char? = null
        var escaped = false
        var started = false
        for (character in text) {
            when {
                escaped -> { token.append(character); escaped = false }
                character == '\\' && quote != '\'' -> { started = true; escaped = true }
                quote != null -> if (character == quote) quote = null else token.append(character)
                character == '\'' || character == '"' -> { started = true; quote = character }
                character.isWhitespace() -> if (started) { tokens.add(token.toString()); token.setLength(0); started = false }
                else -> { started = true; token.append(character) }
            }
        }
        require(quote == null && !escaped) { "Gradle JVM 参数包含未闭合的引号或转义" }
        if (started) tokens.add(token.toString())
        return tokens
    }

    internal fun gradleIsCached(root: File, userHome: File, wrapper: Properties): Boolean {
        val url = wrapper.getProperty("distributionUrl") ?: return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val resolved = if (uri.scheme == null) File(root, "gradle/wrapper").toURI().resolve(uri) else uri
        val filename = resolved.path?.substringAfterLast('/')?.takeIf { it.endsWith(".zip") } ?: return false
        val md5 = MessageDigest.getInstance("MD5").digest(resolved.toASCIIString().toByteArray(Charsets.UTF_8))
        val hash = BigInteger(1, md5).toString(36)
        fun location(base: String, path: String): File {
            val parent = if (wrapper.getProperty(base, "GRADLE_USER_HOME") == "PROJECT") root else userHome
            val folder = File(parent, wrapper.getProperty(path, "wrapper/dists"))
            return File(File(folder, filename.removeSuffix(".zip")), hash)
        }
        val fetched = location("zipStoreBase", "zipStorePath")
        val unpacked = location("distributionBase", "distributionPath")
        return File(fetched, "$filename.ok").isFile &&
            unpacked.listFiles().orEmpty().any { File(it, "bin/gradle").isFile }
    }

    private fun properties(file: File): Properties = Properties().apply {
        if (file.isFile) file.inputStream().use { load(it) }
    }

    private fun configuredFile(root: File, path: String): File {
        val file = File(path)
        return (if (file.isAbsolute) file else File(root, path)).canonicalFile
    }

    private fun javaArgument(value: String): String {
        require(!value.contains('\r') && !value.contains('\n')) { "编译路径不能包含换行符" }
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
    }

    private fun zipClasses(classes: File, output: File) {
        val files = classes.walkTopDown().filter { it.isFile && it.extension == "class" }.toList()
        require(files.isNotEmpty()) { "Java 编译未生成任何 class 文件" }
        ZipOutputStream(output.outputStream().buffered()).use { zip ->
            for (file in files) {
                zip.putNextEntry(ZipEntry(file.relativeTo(classes).invariantSeparatorsPath))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    private fun mergeDex(resources: File, directory: File, output: File) {
        val dex = directory.listFiles { file -> file.isFile && dexName.matches(file.name) }.orEmpty()
        require(dex.any { it.name == "classes.dex" }) { "D8 未生成 classes.dex" }
        ZipFile(resources).use { base ->
            ZipOutputStream(output.outputStream().buffered()).use { zip ->
                for (source in base.entries().asSequence()) {
                    zip.putNextEntry(ZipEntry(source.name))
                    if (!source.isDirectory) base.getInputStream(source).use { it.copyTo(zip) }
                    zip.closeEntry()
                }
                for (file in dex.sortedBy { it.name }) {
                    zip.putNextEntry(ZipEntry(file.name))
                    file.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        }
    }

    private fun run(terminal: McpAndroidTerminal, directory: File, label: String, argv: List<String>,
                    env: Map<String, String>, log: Consumer<String>, timeoutSeconds: Long) {
        log.accept(label)
        val command = argv.joinToString(" ") { McpAndroidTerminal.quote(it) }
        val running = terminal.launch(command, directory, env)
        val process = running.process
        val tail = StringBuilder()
        val output = Thread({
            try {
                process.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val buffer = CharArray(2048)
                    while (true) {
                        val count = reader.read(buffer)
                        if (count < 0) break
                        val chunk = String(buffer, 0, count)
                        tail.append(chunk)
                        if (tail.length > 8192) tail.delete(0, tail.length - 8192)
                        log.accept(chunk)
                    }
                }
            } catch (_: IOException) {
                // Process cancellation closes the pipe.
            }
        }, "native-compile-output").apply { isDaemon = true; start() }
        try {
            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) throw IOException("$label 超时")
            output.join(2000)
            if (output.isAlive) throw IOException("$label 的输出流未结束")
            if (process.exitValue() != 0) throw IOException("$label 失败（退出码 ${process.exitValue()}）：$tail")
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("$label 已停止").apply { initCause(error) }
        } finally {
            running.terminate()
        }
    }
}
