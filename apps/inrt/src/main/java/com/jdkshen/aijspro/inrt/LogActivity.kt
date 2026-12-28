package com.jdkshen.aijspro.inrt

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Typeface
import android.util.SparseIntArray
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import android.view.Menu
import android.view.MenuItem
import android.view.View

import com.jdkshen.aijspro.inrt.autojs.AutoJs
import com.jdkshen.aijspro.inrt.launch.GlobalProjectLauncher
import com.stardust.autojs.core.console.ConsoleView
import com.stardust.autojs.core.console.ConsoleImpl

class LogActivity : AppCompatActivity() {

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.keyCode == android.view.KeyEvent.KEYCODE_VOLUME_UP) {
            if (event.action == android.view.KeyEvent.ACTION_UP && !event.isCanceled) {
                com.stardust.autojs.ScriptEngineService.stopAllByVolumeUp()
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setupView()
        reportLaunchFailure()
        if (intent.getBooleanExtra(EXTRA_LAUNCH_SCRIPT, false)) {
            try {
                if (InrtScriptHostBridge.initialize(this)
                        && InrtScriptHostBridge.postOnScriptThread(Runnable {
                            android.util.Log.e("CINRT-PROBE", "LogActivity.kt about to call GlobalProjectLauncher.launch")
                            GlobalProjectLauncher.launch(this)
                        })) {
                    android.util.Log.i(TAG, "C-INRT: log activity launch posted on script thread")
                    return
                }
                android.util.Log.w(TAG, "C-INRT: fallback: log activity direct launch")
                android.util.Log.e("CINRT-PROBE", "LogActivity.kt about to call GlobalProjectLauncher.launch")
                GlobalProjectLauncher.launch(this)
            } catch (e: Throwable) {
                // 同 SplashActivity：密钥/签名问题抛的是 Error，不能让它直接闪退。
                val cause = e.cause ?: e
                android.util.Log.e(TAG, "LAUNCH_FAILED " + cause, cause)
                AutoJs.instance?.globalConsole?.printAllStackTrace(cause)
            }
        }
    }

    /** 启动阶段就失败时（脚本解密不了 / 签名对不上），把原因写在日志里让用户看得到。 */
    private fun reportLaunchFailure() {
        val message = intent.getStringExtra(EXTRA_ERROR_MESSAGE) ?: return
        val console = AutoJs.instance?.globalConsole
        console?.error(message)
        console?.printAllStackTrace(IllegalStateException(message))
    }

    private fun setupView() {
        setContentView(R.layout.activity_main)
        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        val consoleView = findViewById<ConsoleView>(R.id.console)
        styleLog(consoleView)
        consoleView.setConsole(AutoJs.instance.globalConsole as ConsoleImpl)
        consoleView.findViewById<View>(R.id.input_container).visibility = View.GONE
    }

    // Keep this styling local to the standalone log page. Script-created
    // consoles retain their own fonts, spacing and level colors.
    private fun styleLog(console: ConsoleView) {
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val colors = SparseIntArray(6)
        for (level in android.util.Log.VERBOSE..android.util.Log.ASSERT) {
            colors.append(level, RuntimeLogPalette.ink(level, night))
        }
        console.setBackgroundColor(RuntimeLogPalette.surface(night))
        console.setLevelColors(colors)
        val rows = console.contentView as? RecyclerView ?: return
        val gap = (resources.displayMetrics.density * 3 + 0.5f).toInt()
        rows.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(view: View) {
                val text = view as? TextView ?: return
                text.typeface = Typeface.SANS_SERIF
                text.fontFeatureSettings = "tnum"
                text.textSize = 14f
                text.setLineSpacing(0f, 1.16f)
                text.setPadding(0, gap, 0, gap)
            }

            override fun onChildViewDetachedFromWindow(view: View) = Unit
        })
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        startActivity(Intent(this, SettingsActivity::class.java))
        return true
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        return true
    }

    companion object {

        private const val TAG = "LogActivity"

        val EXTRA_LAUNCH_SCRIPT = "launch_script"
        val EXTRA_ERROR_MESSAGE = "error_message"
    }
}
