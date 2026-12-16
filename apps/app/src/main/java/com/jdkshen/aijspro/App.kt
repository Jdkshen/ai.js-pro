package com.jdkshen.aijspro

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.net.Uri
import androidx.multidex.MultiDexApplication
import android.view.View
import android.widget.ImageView
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.bumptech.glide.Glide
import com.bumptech.glide.request.target.SimpleTarget
import com.bumptech.glide.request.transition.Transition
import com.evernote.android.job.JobRequest
import com.flurry.android.FlurryAgent
import com.squareup.leakcanary.LeakCanary
import com.jdkshen.aijspro.external.HostScripts
import com.stardust.app.GlobalAppContext
import com.stardust.autojs.ScriptEngineService
import com.stardust.autojs.core.ui.inflater.ImageLoader
import com.stardust.autojs.core.ui.inflater.util.Drawables
import com.stardust.autojs.core.opencv.OpenCVHelper
import com.stardust.autojs.execution.ScriptProcessIdentity
import com.stardust.theme.ThemeColor
import com.tencent.bugly.Bugly
import com.tencent.bugly.crashreport.CrashReport
import com.jdkshen.aijspro.autojs.AutoJs
import com.jdkshen.aijspro.autojs.key.GlobalKeyObserver
import com.jdkshen.aijspro.external.receiver.DynamicBroadcastReceivers
import com.jdkshen.aijspro.model.sample.BundledSampleSync
import com.jdkshen.aijspro.theme.ThemeColorManagerCompat
import com.jdkshen.aijspro.timing.TimedTaskManager
import com.jdkshen.aijspro.timing.TimedTaskScheduler
import com.jdkshen.aijspro.tool.CrashHandler
import com.jdkshen.aijspro.ui.error.ErrorReportActivity
import java.lang.ref.WeakReference
import java.util.*

/**
 * Created by Stardust on 2017/1/27.
 */

class App : MultiDexApplication() {
    lateinit var dynamicBroadcastReceivers: DynamicBroadcastReceivers
        private set
    private var liteRuntimeProcess = false

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        val processName = currentProcessName()
        // The guest provider starts before Application.onCreate. Keep its process independent
        // of the host's Shizuku bridge, WebView, script engines and UI startup.
        if (processName == "${base.packageName}:lite") {
            liteRuntimeProcess = true
            instance = WeakReference(this)
            return
        }
        // Shizuku 的 UserService（:vd）本身就是 shell 身份的服务进程，再跑一遍客户端初始化没必要，
        // 而且它在那个进程里可能抛异常 —— 一旦从 attachBaseContext 逃出去，makeApplication 失败，
        // Shizuku 会直接 System.exit(1)，服务永远回连不上（真机表现：客户端 8 秒后 VD_BIND_TIMEOUT）。
        val isVdProcess = processName != null && processName.endsWith(":vd")
        if (!isVdProcess) {
            // Shizuku delivers its binder only to the provider's process. Enable the SDK's
            // multi-process bridge before any provider/onCreate work; each process then
            // lazily fetches the binder on demand (never synchronously here).
            com.stardust.autojs.runtime.api.ShizukuClient.attach(base)
        }
        // Android 9+ forbids sharing a WebView data directory across processes.
        // Configure before providers/onCreate can initialize WebView, including
        // QuickJS :script and Node :node24. Keep the main process's existing data.
        try {
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                // 进程名读取失败时使用包名兜底，避免 attachBaseContext 中断。
                val process = processName ?: base.packageName
                if (process != base.packageName) {
                    android.webkit.WebView.setDataDirectorySuffix(process.replace(':', '_'))
                }
            }
        } catch (t: Throwable) {
            android.util.Log.w("App", "attachBaseContext webview suffix failed: " + t)
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (liteRuntimeProcess) return
        GlobalAppContext.set(this)
        // :vd 是 Shizuku 起的虚拟屏服务进程：只需要 GlobalAppContext（VdHost.serviceArgs 用），
        // 引擎/Flutter/日志/图片库一律不初始化，避免把 shell 进程拖重或抛异常。
        val processName = currentProcessName()
        if (processName?.endsWith(":vd") == true) {
            instance = WeakReference(this)
            android.util.Log.i("App", ":vd 进程：跳过主进程初始化")
            return
        }
        com.stardust.autojs.core.pref.ScriptSettings.install(
            com.jdkshen.aijspro.autojs.api.SettingsModule(), packaged = false
        )
        com.stardust.autojs.components.ComponentAutoProvisioner.setCatalogUrlResolver { host ->
            com.jdkshen.aijspro.network.UpdateSourceSettings.fileCatalogUrl(host)
        }
        // 预热虚拟屏服务：Shizuku 首次冷启动要 >45 秒（fork shell 进程 + 加载 113MB APK 的 dex），
        // 提前在 App 启动后拉起，用户点 pip/vdstart 时只剩 12ms 级。失败无害。
        // §4.17.3：只在主进程预热（:script / :tools 里 Shizuku binder 投递不到，绑不上 UserService）
        if (processName == packageName) {
            runCatching { com.jdkshen.aijspro.vd.VdHost.prewarm() }
            // §4.20.3：首次 attach 原来靠「3 次 × 3s 硬重试」，用户会看到 6~9 秒黑屏。
            // 正确做法是监听 Shizuku binder 到达就立刻预热（binder 来得比固定轮询早）。
            runCatching {
                rikka.shizuku.Shizuku.addBinderReceivedListener {
                    android.util.Log.i("App", "Shizuku binder received -> prewarm vd")
                    runCatching { com.jdkshen.aijspro.vd.VdHost.prewarm() }
                }
                rikka.shizuku.Shizuku.addBinderDeadListener {
                    android.util.Log.w("App", "Shizuku binder dead -> vd service cache dropped")
                    runCatching { com.jdkshen.aijspro.vd.VdHost.onBinderDead() }
                }
            }
        }
        // APK parsers run on demand in their own process, without engines, UI or schedulers.
        // task-43：手势派发计数器目录（dev_gesture_probe 读它把「派发次数」与框架回调表条目数对起来）。
        com.stardust.automator.GestureDispatchProbe.init(java.io.File(filesDir, "gesture-probe"))
        if (com.stardust.autojs.execution.ScriptProcessIdentity.suffix(this) == ":tools") return
        com.stardust.autojs.core.floaty.RuntimeFloatyService.installRouting()
        if (com.stardust.autojs.execution.ScriptProcessIdentity.suffix(this) != ":script") {
            com.jdkshen.aijspro.ui.floating.layoutinspector.InspectorCaptureService.installRemote(this)
        }
        instance = WeakReference(this)
        // The inspector renders offline snapshots only: keep engines, OpenCV and main-process
        // crash activities out of this process, so a renderer failure cannot take the host down.
        if (com.jdkshen.aijspro.ui.floating.layoutinspector.InspectorProcessBridge.isRendererProcess(this)) {
            ThemeColorManagerCompat.init(this, ThemeColor(resources.getColor(R.color.colorPrimary), resources.getColor(R.color.colorPrimaryDark), resources.getColor(R.color.colorAccent)))
            return
        }
        setUpStaticsTool()
        setUpDebugEnvironment()
        init()
        com.stardust.autojs.components.ComponentRegistry.gcOnStartupAsync(this)
        // Every Node pool service gets an Application too. Only the main process restores
        // scripts, starts MCP/PC connections, schedules tasks and restores the launcher bubble.
        if (!com.jdkshen.aijspro.external.HostProcess.isMain(this)) return
        // MCP 自动启停：跟随前台服务状态自动起停内置的 MCP HTTP 服务。
        // miuix 源集已随 flavor 退役成为唯一界面线，这里直接引用，不再走反射探测。
        registerActivityLifecycleCallbacks(com.jdkshen.aijspro.mcp.McpAutoLifecycle(this))
        // 「Pro 扩展调试服务器」开关持久化：上次开着的话，回到前台自动拉起（以前每次重启 App 都要手动重点一次）。
        registerActivityLifecycleCallbacks(com.jdkshen.aijspro.pluginclient.DevPluginAutoStart(this))
        // 「外部 Intent 跑脚本」断点续跑：进程被系统杀掉后服务会把进程拉起来，
        // 但脚本不会自己跑（面板窗口消失）——这里补上自动重拉，见 ExternalRunResume。
        com.jdkshen.aijspro.external.ExternalRunResume.resumeIfNeeded(this)
    }

    private fun currentProcessName(): String? =
        runCatching { ScriptProcessIdentity.name().takeIf { it.isNotEmpty() } }.getOrNull()

    private fun setUpStaticsTool() {
        if (BuildConfig.DEBUG)
            return
        FlurryAgent.Builder()
                .withLogEnabled(BuildConfig.DEBUG)
                .build(this, "D42MH48ZN4PJC5TKNYZD")
    }

    private fun setUpDebugEnvironment() {
        Bugly.isDev = false
        val crashHandler = CrashHandler(ErrorReportActivity::class.java)

        val strategy = CrashReport.UserStrategy(applicationContext)
        strategy.setCrashHandleCallback(crashHandler)

        CrashReport.initCrashReport(applicationContext, BUGLY_APP_ID, false, strategy)

        crashHandler.setBuglyHandler(Thread.getDefaultUncaughtExceptionHandler())
        Thread.setDefaultUncaughtExceptionHandler(crashHandler)
        if (LeakCanary.isInAnalyzerProcess(this)) {
            // This process is dedicated to LeakCanary for heap analysis.
            // You should not init your app in this process.
            return
        }
        //LeakCanary.install(this);

    }

    private fun init() {
        ThemeColorManagerCompat.init(this, ThemeColor(resources.getColor(R.color.colorPrimary), resources.getColor(R.color.colorPrimaryDark), resources.getColor(R.color.colorAccent)))
        AutoJs.initInstance(this)
        if (com.jdkshen.aijspro.external.HostProcess.isMain(this) && HostScripts.isAvailable()) {
            AutoJs.getInstance().scriptEngineService.setExecutionTransport { task ->
                HostScripts.execute(this, task.source, task.listener, task.config)
            }
        }
        // 音量上键在脚本窗口（ScriptExecuteActivity / QuickJS overlay）聚焦时的停止入口：
        // 宿主层停 :script/:native 的任务；主进程引擎的 stopAll 由 ScriptEngineService 补。
        // 不依赖无障碍/root 的全局按键监听（HyperOS 上无障碍设置可能被系统重置）。
        ScriptEngineService.setVolumeUpStopAllHook { HostScripts.stopAllScripts(this) }
        OpenCVHelper.initIfNeeded(applicationContext) {
            AutoJs.getInstance().globalConsole.info(OpenCVHelper.getVersionInfo())
        }
        // Views in script/Node processes still need the shared asynchronous image loader.
        // Only the main-process lifecycle work below is skipped in child processes.
        setupDrawableImageLoader()
        if (com.stardust.autojs.execution.ScriptProcessIdentity.suffix(this) == ":script") {
            GlobalKeyObserver.init()
        }
        // Phase0 隔离脚本进程（:native）：只需要引擎本身。定时任务调度、动态广播、
        // 示例同步、无障碍监控这些都是主进程职责，在隔离进程里再跑一遍会重复触发。
        if (!com.jdkshen.aijspro.external.HostProcess.isMain(this)) {
            return
        }
        // task-111：冷启动先清理孤儿 floaty（含 :script 残留），再恢复悬浮菜单；顺序保证清理不误杀 circular menu。
        cleanupOrphanFloatiesBeforeRestore()
        // task-54：记住并恢复「悬浮窗显示意图 / 无障碍曾开启」状态。
        // 悬浮窗：权限还在就自动显示；权限被覆盖安装清掉时，Shizuku 已授权则 appops 自动恢复。
        // 无障碍：Shizuku 已授权时后台自动恢复，否则给非阻塞提示（不伪造绕过系统权限）。
        com.jdkshen.aijspro.tool.StartupPermissionRestore.restoreOnStartup(this)
        TimedTaskScheduler.init(this)
        initDynamicBroadcastReceivers()
        // 升级后把内置示例对齐到新版本：示例目录是懒拷贝，内容被改过的示例
        // 不会自己刷新（旧版本已修好的示例在手机上升级后仍然是旧的）。
        BundledSampleSync.syncIfNeeded(this)
    }

    /** task-111：反射调用 flutterPoc 源集的 FloatyOrphanCleanup（普通构建没有该类，静默跳过）。 */
    private fun cleanupOrphanFloatiesBeforeRestore() {
        try {
            val cls = Class.forName("com.jdkshen.aijspro.flutterpoc.FloatyOrphanCleanup")
            val method = cls.getDeclaredMethod("cleanup", String::class.java)
            method.isAccessible = true
            method.invoke(null, "app-cold-start-before-restore")
        } catch (_: Throwable) {
            // 非 flutterPoc 构建或类被裁剪：忽略
        }
    }

    @SuppressLint("CheckResult")
    private fun initDynamicBroadcastReceivers() {
        dynamicBroadcastReceivers = DynamicBroadcastReceivers(this)
        val localActions = ArrayList<String>()
        val actions = ArrayList<String>()
        TimedTaskManager.getInstance().allIntentTasks
                .filter { task -> task.action != null }
                .doOnComplete {
                    if (localActions.isNotEmpty()) {
                        dynamicBroadcastReceivers.register(localActions, true)
                    }
                    if (actions.isNotEmpty()) {
                        dynamicBroadcastReceivers.register(actions, false)
                    }
                    LocalBroadcastManager.getInstance(applicationContext).sendBroadcast(Intent(
                            DynamicBroadcastReceivers.ACTION_STARTUP
                    ))
                }
                .subscribe({
                    if (it.isLocal) {
                        localActions.add(it.action)
                    } else {
                        actions.add(it.action)
                    }
                }, { it.printStackTrace() })


    }

    private fun setupDrawableImageLoader() {
        Drawables.setDefaultImageLoader(object : ImageLoader {
            override fun loadInto(imageView: ImageView, uri: Uri) {
                Glide.with(imageView)
                        .load(uri)
                        .into(imageView)
            }

            override fun loadIntoBackground(view: View, uri: Uri) {
                Glide.with(view)
                        .load(uri)
                        .into(object : SimpleTarget<Drawable>() {
                            override fun onResourceReady(resource: Drawable, transition: Transition<in Drawable>?) {
                                view.background = resource
                            }
                        })
            }

            override fun load(view: View, uri: Uri): Drawable {
                throw UnsupportedOperationException()
            }

            override fun load(view: View, uri: Uri, drawableCallback: ImageLoader.DrawableCallback) {
                Glide.with(view)
                        .load(uri)
                        .into(object : SimpleTarget<Drawable>() {
                            override fun onResourceReady(resource: Drawable, transition: Transition<in Drawable>?) {
                                drawableCallback.onLoaded(resource)
                            }
                        })
            }

            override fun load(view: View, uri: Uri, bitmapCallback: ImageLoader.BitmapCallback) {
                Glide.with(view)
                        .asBitmap()
                        .load(uri)
                        .into(object : SimpleTarget<Bitmap>() {
                            override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) {
                                bitmapCallback.onLoaded(resource)
                            }
                        })
            }
        })
    }

    companion object {

        private val TAG = "App"
        private val BUGLY_APP_ID = "19b3607b53"

        private lateinit var instance: WeakReference<App>

        val app: App
            get() = instance.get()!!
    }


}
