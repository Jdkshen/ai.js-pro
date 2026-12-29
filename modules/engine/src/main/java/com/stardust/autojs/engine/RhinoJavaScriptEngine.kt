package com.stardust.autojs.engine

import android.util.Log
import android.view.View
import com.stardust.autojs.core.ui.ViewExtras
import com.stardust.autojs.engine.module.AssetAndUrlModuleSourceProvider
import com.stardust.autojs.engine.module.PathAwareRequire
import com.stardust.autojs.engine.module.RhinoModuleScriptProvider
import com.stardust.autojs.engine.module.RhinoStartupModules
import com.stardust.autojs.execution.ExecutionConfig
import com.stardust.autojs.project.ScriptConfig
import com.stardust.autojs.rhino.AijsNativeJavaClass
import com.stardust.autojs.rhino.AndroidClassLoader
import com.stardust.autojs.rhino.PreferIntJavaObject
import com.stardust.autojs.rhino.ReflectiveMethodObject
import com.stardust.autojs.rhino.RhinoAndroidHelper
import com.stardust.autojs.rhino.TopLevelScope
import com.stardust.autojs.rhino.debug.Dim
import com.stardust.autojs.overlay.OverlayRegistry
import com.stardust.autojs.runtime.ScriptRuntime
import com.stardust.autojs.script.CompiledJavaScriptSource
import com.stardust.autojs.script.JavaScriptSource
import com.stardust.automator.UiObjectCollection
import com.stardust.pio.UncheckedIOException
import org.mozilla.javascript.*
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.Reader
import java.io.StringReader
import java.net.URI
import java.util.*
import java.util.concurrent.ConcurrentHashMap

/**
 * Created by Stardust on 2017/4/2.
 */

open class RhinoJavaScriptEngine(private val mAndroidContext: android.content.Context) : JavaScriptEngine() {

    private val stopSignal = RhinoStopSignal()
    fun isStopRequested(): Boolean = stopSignal.isRequested

    val context: Context
    private val mScriptable: TopLevelScope
    @Volatile lateinit var thread: Thread
        private set

    fun getThreadOrNull(): Thread? = if (::thread.isInitialized) thread else null

    private val initScript: Script
        get() {
            return sInitScript ?: {
                try {
                    val reader = InputStreamReader(mAndroidContext.assets.open("init.js"))
                    val script = context.compileReader(reader, SOURCE_NAME_INIT, 1, null)
                    sInitScript = script
                    script
                } catch (e: IOException) {
                    throw UncheckedIOException(e)
                }
            }()
        }

    val scriptable: Scriptable
        get() = mScriptable

    init {
        this.context = enterContext()
        mScriptable = createScope(this.context)
    }

    override fun put(name: String, value: Any?) {
        ScriptableObject.putProperty(mScriptable, name, Context.javaToJS(value, mScriptable))
    }

    override fun setRuntime(runtime: ScriptRuntime) {
        super.setRuntime(runtime)
        runtime.topLevelScope = mScriptable
    }

    public override fun doExecution(source: JavaScriptSource): Any? {
        // 打包加密等级 ≥ 2 的产物是编译好的 class（没有源码），这里换成加载类再执行。
        if (source is CompiledJavaScriptSource) {
            // 编译型（受保护产物）入口同样要刷新 require 根：它没有文本源码，但
            // EncryptedScripts.toSource(file) 会把原始路径带进来（`.4` 的加密产物实测）。
            applyRequireRootFor(source)
            if ((source.executionMode and JavaScriptSource.EXECUTION_MODE_ACTIVITY_HOST) != 0) {
                runUiResourcePrelude()
            }
            return executeCompiledScript(source)
        }
        try {
            val text = source.nonNullScriptReader.use { it.readText() }
            val uiMode = (source.executionMode and JavaScriptSource.EXECUTION_MODE_UI) != 0
            val debugUi = uiMode && getTag(Dim.TAG) != null
            val prelude = if (uiMode && !debugUi) UI_RESOURCE_PRELUDE + "\n" else ""
            val script = RhinoSourceCompiler.compile(context, mAndroidContext, text, source.toString(), prelude).script
            applyRequireRootFor(source)
            if (debugUi) runUiResourcePrelude()
            return runScript(script)
        } catch (e: IOException) {
            throw UncheckedIOException(e)
        }

    }

    /** Keep the UI bootstrap out of the entry's source coordinates and step sequence. */
    private fun runUiResourcePrelude() {
        val debugger = context.debugger
        val debuggerData = context.debuggerContextData
        context.setDebugger(null, null)
        try {
            context.compileString(UI_RESOURCE_PRELUDE, "<ui-resources>", 1, null)
                .exec(context, mScriptable)
        } finally {
            context.setDebugger(debugger, debuggerData)
        }
    }

    /**
     * 入口脚本 = 顶层裸脚本（没有 CommonJS 的 module 包装），jvm-npm 只能用 `Require.root` 解析相对路径；
     * 而那个值在加载 jvm-npm 时就固定成当时的 `files.cwd()`。打包版里 cwd 常与脚本目录不同 →
     * `require("./脚本.js")` 直接报 "Can't resolve relative module ID … outside of a module"（`.4` 实测）。
     * 这里每次执行前按**脚本自身目录**刷新（拿不到路径时退回引擎 cwd，与旧行为一致）。
     */
    private fun applyRequireRootFor(source: JavaScriptSource) {
        val dir = when (source) {
            is com.stardust.autojs.script.JavaScriptFileSource -> source.file?.parentFile?.absolutePath
            // 编译型（受保护产物）入口没有文本源码，但 EncryptedScripts.toSource(file) 带上了原始路径。
            is com.stardust.autojs.script.StringScriptSource ->
                source.scriptPath?.let { java.io.File(it).parentFile?.absolutePath }
            is com.stardust.autojs.script.CompiledJavaScriptSource ->
                source.scriptPath?.let { java.io.File(it).parentFile?.absolutePath }
            else -> null
        } ?: cwd()
        if (dir.isNullOrEmpty()) return
        // 第二道网：原生 require 的相对 ID 兜底（只有 jvm-npm 解析不到时才会走到）。
        installedRequire?.setBaseDir(dir)

        val setter = ScriptableObject.getProperty(mScriptable, "__ajsSetRequireRoot")
        if (setter is org.mozilla.javascript.Function) {   // kotlin.Function 会遮蔽 mozilla 的
            try {
                setter.call(context, mScriptable, mScriptable, arrayOf<Any>(dir))
            } catch (e: Exception) {
                Log.w(LOG_TAG, "applyRequireRootFor failed: $dir", e)
            }
        }
    }

    /**
     * continuation 只决定脚本入口用哪套 API 执行：Rhino 在解释器模式下天然支持挂起/恢复，
     * 不需要 project.json 里配置 features —— 否则普通脚本里 continuation.await 会报
     * "Cannot capture continuation from JavaScript code not called directly by executeScriptWithContinuations"。
     */
    private fun runScript(script: Script): Any? {
        val result = try {
            context.executeScriptWithContinuations(script, mScriptable)
        } catch (e: IllegalArgumentException) {
            if (e.message?.startsWith("Script argument was not a script") == true) {
                script.exec(context, mScriptable)
            } else {
                throw e
            }
        }
        context.processMicrotasks()
        return result
    }

    /**
     * 每个引擎一个类加载器：同名类在不同引擎间互不影响（类加载器彼此隔离），
     * 缓存目录按引擎实例区分，避免其中一个加载器清目录时把别人的 dex 删了。
     */
    private val compiledClassLoader: AndroidClassLoader by lazy {
        val dir = File(mAndroidContext.cacheDir,
                "compiled-scripts-" + Integer.toHexString(System.identityHashCode(this)))
        AndroidClassLoader(javaClass.classLoader, dir)
    }

    private fun executeCompiledScript(source: CompiledJavaScriptSource): Any? {
        try {
            val clazz = compiledClassLoader.defineClass(source.className, source.classBytes)
            val script = clazz.newInstance() as Script
            return runScript(script)
        } catch (e: Exception) {
            throw IllegalStateException("编译脚本加载失败：" + source.className, e)
        }
    }

    fun hasFeature(feature: String): Boolean {
        // continuation 恒为 true：Rhino 解释器模式天然支持挂起/恢复，脚本入口统一走
        // executeScriptWithContinuations（见 runScript），普通脚本也能用 continuation.await。
        if (ScriptConfig.FEATURE_CONTINUATION == feature) {
            return true
        }
        val config = getTag(ExecutionConfig.tag) as ExecutionConfig?
        return config != null && config.scriptConfig.hasFeature(feature)
    }

    /**
     * 交给 Rhino 之前对源码做一次改写。
     *
     * 降级模板字符串及旧 Rhino 缺少的对象简写／方法简写，保留 E4X 布局脚本的运行能力。
     */
    @Throws(IOException::class)
    protected fun preprocess(script: Reader): Reader {
        val text = script.readText()
        return StringReader(RhinoSyntaxPreprocessor.apply(text))
    }

    override fun forceStop() {
        executionLifecycle().requestStop()
        executionLifecycle().cancelling()
        val target = getThreadOrNull()
        Log.d(LOG_TAG, "forceStop: cancel Thread: $target")
        stopSignal.request(target, android.os.Looper.getMainLooper().thread)
    }


    @Synchronized
    override fun destroy() {
        super.destroy()
        OverlayRegistry.closeByOwner(id, "rhino_destroy")
        Log.d(LOG_TAG, "on destroy")
        sContextEngineMap.remove(context)
        Context.exit()
    }

    override fun init() {
        thread = Thread.currentThread()
        runtime?.setEngineId(id)
        if (getTag(Dim.TAG) != null && getTag("activity") != null) {
            com.stardust.autojs.rhino.RhinoJavaCallbacks.associateUiDebugEngine(mScriptable, this)
        }
        ScriptableObject.putProperty(mScriptable, "__engine__", this)
        val startup = initRequireBuilder(context, mScriptable)
        try {
            context.executeScriptWithContinuations(initScript, mScriptable)
        } catch (e: IllegalArgumentException) {
            if ("Script argument was not a script or was not created by interpreted mode " == e.message) {
                initScript.exec(context, mScriptable)
            } else {
                throw e
            }
        } finally {
            startup.finishStartup()
        }
    }

    private fun initRequireBuilder(context: Context, scope: Scriptable): RhinoStartupModules {
        val provider = RhinoModuleScriptProvider(
                AssetAndUrlModuleSourceProvider(mAndroidContext, MODULES_PATH,
                        listOf<URI>(File("/").toURI())), mAndroidContext)
        // 留住实例：作用域不是 ModuleScope 时 Rhino 原生 require 不解析相对 ID，
        // 需要我们在每次执行前把「脚本自身目录」写进去（`.4` 报错的最后一层兜底）。
        val startup = RhinoStartupModules(provider, mAndroidContext.assets)
        installedRequire = PathAwareRequire(context, scope, startup)
                .also { it.install(scope) }
        return startup
    }

    /** initRequireBuilder 安装的原生 require；用于刷新相对 ID 的 baseDir。 */
    private var installedRequire: PathAwareRequire? = null

    protected fun createScope(context: Context): TopLevelScope {
        val topLevelScope = TopLevelScope()
        topLevelScope.initStandardObjects(context, false)
        return topLevelScope
    }

    // 说明：dev-1377 曾把 Packages/java/org/com/... 换成自定义的 AijsJavaPackage（为 `.class` 与任意类静态方法），
    // 结果 Rhino 在**任何**脚本上都报 `Can't find top level scope for ClassCache.get` —— ClassCache 需要 Rhino
    // 自己的 top-level package。该改动已回退（K40 dev-1377 实测复现）。需要 `.class` 时用
    // `java.lang.Class.forName("全限定名")`；静态方法直接用 Rhino 原生的 `Packages.<类>.<方法>`。

    fun enterContext(): Context {
        val context = RhinoAndroidHelper(mAndroidContext).enterContext()
        setupContext(context)
        sContextEngineMap[context] = this
        return context
    }

    protected fun setupContext(context: Context) {
        context.optimizationLevel = -1
        context.languageVersion = Context.VERSION_ES6
        context.locale = Locale.getDefault()
        context.wrapFactory = WrapFactory()
    }

    private inner class WrapFactory : org.mozilla.javascript.WrapFactory() {

        init {
            // 与 Pro 的 RhinoJavaScriptEngine.WrapFactory 对齐（Pro 构造函数第一行即
            // setJavaPrimitiveWrap(false)）。默认 true 时，「返回类型声明为 Object」的反射结果
            // （如 java.lang.reflect.Method.invoke）会把 Boolean/Integer 包成 Java 对象，
            // JS 里 if (javaBoolean) 恒为 true：ImGui 项目 _invoke 走反射 → ImGui.Button
            // 每帧返回 true（无触摸幽灵按下）→ 每帧 events.emit("exit") / 窗口立刻关闭。
            setJavaPrimitiveWrap(false)
        }

        override fun wrap(cx: Context, scope: Scriptable, obj: Any?, staticType: Class<*>?): Any? {
            return when {
                obj is Class<*> -> AijsNativeJavaClass(scope, obj)
                obj is String -> runtime.bridges.toString(obj.toString())
                staticType == UiObjectCollection::class.java -> runtime.bridges.asArray(obj)
                else -> super.wrap(cx, scope, obj, staticType)
            }
        }

        override fun wrapJavaClass(cx: Context, scope: Scriptable, clazz: Class<*>): Scriptable =
            AijsNativeJavaClass(scope, clazz)

        override fun wrapAsJavaObject(cx: Context?, scope: Scriptable, javaObject: Any?, staticType: Class<*>?): Scriptable? {
            //Log.d(LOG_TAG, "wrapAsJavaObject: java = " + javaObject + ", result = " + result + ", scope = " + scope);
            return when {
                // Method.invoke(Object,Object...) 的桥接形参会把 JS 5 变成 Double；
                // 用目标 Method 的真实形参类型收窄（三引擎共用 JavaReflectiveInvocation）。
                javaObject is Class<*> -> AijsNativeJavaClass(scope, javaObject)
                javaObject is java.lang.reflect.Method ->
                    ReflectiveMethodObject(scope, javaObject, staticType)
                javaObject is View -> ViewExtras.getNativeView(scope, javaObject, staticType, runtime)
                // Paint 这类同时有 int/long 重载的类：让 JS 的数字参数优先走 int 版本
                PreferIntJavaObject.supports(javaObject) ->
                    PreferIntJavaObject(scope, javaObject as Any, staticType)
                ScriptJavaObject.supports(javaObject) ->
                    ScriptJavaObject(scope, javaObject as Any, staticType, runtime.javaResources)
                else -> super.wrapAsJavaObject(cx, scope, javaObject, staticType)
            }
        }

        override fun wrapNewObject(cx: Context, scope: Scriptable, javaObject: Any): Scriptable {
            runtime.javaResources.constructed(javaObject)
            return super.wrapNewObject(cx, scope, javaObject)
        }

    }

    companion object {

        val SOURCE_NAME_INIT = "<init>"

        private const val UI_RESOURCE_PRELUDE = """
            "ui";
            try {
                if (typeof ui !== "undefined") {
                    try { if (typeof ui.useAndroidResources === "function") ui.useAndroidResources(); } catch (e) {}
                    if (ui.R && ui.R.drawable) {
                        if (ui.R.drawable.ic_home_black_48dp === undefined) ui.R.drawable.ic_home_black_48dp = android.R.drawable.ic_menu_compass;
                        if (ui.R.drawable.ic_dashboard_black_48dp === undefined) ui.R.drawable.ic_dashboard_black_48dp = android.R.drawable.ic_menu_view;
                        if (ui.R.drawable.ic_settings_applications_black_48dp === undefined) ui.R.drawable.ic_settings_applications_black_48dp = android.R.drawable.ic_menu_manage;
                        if (ui.R.drawable.ic_done_all_black_48dp === undefined) ui.R.drawable.ic_done_all_black_48dp = android.R.drawable.ic_menu_add;
                        if (ui.R.drawable.ic_cancel_black_48dp === undefined) ui.R.drawable.ic_cancel_black_48dp = android.R.drawable.ic_menu_close_clear_cancel;
                        if (ui.R.string && ui.R.string.openDrawerContentDesc === undefined) ui.R.string.openDrawerContentDesc = 0;
                    }
                }
            } catch (e) {}
        """

        private val LOG_TAG = "RhinoJavaScriptEngine"

        private val MODULES_PATH = "modules"
        private var sInitScript: Script? = null
        private val sContextEngineMap = ConcurrentHashMap<Context, RhinoJavaScriptEngine>()


        fun getEngineOfContext(context: Context): RhinoJavaScriptEngine? {
            return sContextEngineMap[context]
        }
    }


}
