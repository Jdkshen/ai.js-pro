package com.jdkshen.aijspro.engine;

import android.annotation.SuppressLint;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.content.res.Resources;
import android.os.Bundle;
import android.view.View;
import androidx.appcompat.app.AppCompatActivity;
import com.stardust.autojs.core.ui.inflater.ProjectResourceBundle;
import com.stardust.autojs.engine.node24.NodeUiHost;
import com.stardust.autojs.engine.node24.NodeHostedWindow;
import com.stardust.autojs.engine.node24.NodeUiLocalSession;
import com.stardust.autojs.engine.node24.StudioLiveRoot;
import com.stardust.autojs.execution.ViewHostActivityOwner;
import com.stardust.autojs.execution.HostedSpinnerDialog;
import org.autojs.source.engine.android.Node24GeneratedClasses;

/** Activity components reuse the three Node service processes, with no additional runtime. */
public class NodeUiLocalActivity extends AppCompatActivity implements HostedSpinnerDialog.Host, com.stardust.autojs.runtime.api.HostedAlertDialog.Owner {
    @Override public android.widget.FrameLayout alertPlane() { return NodeHostedWindow.alertPlane(this); }
    @Override public void alertChanged() { NodeHostedWindow.alertChanged(this); }
    @Override public boolean showHostedSpinner(android.widget.Spinner spinner) {
        return NodeHostedWindow.showSpinner(this, spinner);
    }

    private Resources projectResources;
    private Resources.Theme projectThemeValues;
    private ClassLoader runtimeClasses;
    private String token;
    // One active resource table per Node process. Posted destruction of an old
    // child must not clear a replacement's <include> resources. Main thread only.
    private static Object resourceOwner;
    private final Object resourceKey = new Object();
    public static final class Slot1 extends NodeUiLocalActivity {}
    public static final class Slot2 extends NodeUiLocalActivity {}
    public static final class Slot3 extends NodeUiLocalActivity {}
    @Override public Object getSystemService(String name) {
        Context isolated = ViewHostActivityOwner.autofillContextFor(this, name);
        return isolated == null ? super.getSystemService(name) : isolated.getSystemService(name);
    }
    @Override public Resources getResources() {
        return projectResources != null ? projectResources : super.getResources();
    }
    @Override public AssetManager getAssets() {
        return projectResources != null ? projectResources.getAssets() : super.getAssets();
    }
    @Override public Resources.Theme getTheme() {
        return projectThemeValues != null ? projectThemeValues : super.getTheme();
    }
    @Override public ClassLoader getClassLoader() {
        return runtimeClasses != null ? runtimeClasses : super.getClassLoader();
    }
    @Override protected void onCreate(Bundle state) {
        token = getIntent().getStringExtra("token");
        String directory = getIntent().getStringExtra("projectDir");
        com.stardust.autojs.core.ui.inflater.ScriptResourceContext scriptContext =
                com.stardust.autojs.core.ui.inflater.ScriptResourceContext.find(getIntent().getStringExtra("javaClassOwner"));
        String inlineLayout = getIntent().getStringExtra("layoutXml");
        boolean hostOnly = getIntent().getBooleanExtra("hostResourcesOnly", false)
                && inlineLayout != null && !inlineLayout.trim().isEmpty();
        // A recovery screen can use only host widgets while a stale project table is being rebuilt.
        // Compiled layouts still take the normal strict resource validation path.
        ProjectResourceBundle bundle = hostOnly ? null : ProjectResourceBundle.load(
                scriptContext == null ? getApplicationContext() : scriptContext, new java.io.File(directory));
        // B→C 联动：inline inflater 也要能展开 <include>，把本会话工程资源表注入 NodeUiHost。
        resourceOwner = resourceKey;
        NodeUiHost.setSessionResources(bundle == null ? null : bundle.getResources());
        if (bundle != null && bundle.isCompiled()) projectResources = bundle.getCompiled().getResources();
        runtimeClasses = Node24GeneratedClasses.loader(getIntent().getStringExtra("javaClassOwner"), super.getClassLoader());
        int projectTheme = bundle != null && bundle.isCompiled() ? bundle.idOf("style", "MainTheme") : 0;
        if (projectResources != null) {
            // Activity.attach may already have created a Theme with the old AssetManager.
            // A theme for the merged table must be created by that table, not reused.
            projectThemeValues = projectResources.newTheme();
            int base = projectResources.getIdentifier("Theme.Material3.DayNight.NoActionBar", "style", getPackageName());
            if (base != 0) projectThemeValues.applyStyle(base, true);
            if (projectTheme != 0) projectThemeValues.applyStyle(projectTheme, true);
        }
        if (projectTheme != 0) setTheme(projectTheme);
        else if (projectResources == null && getParent() instanceof ViewHostActivityOwner) {
            // LocalActivityManager can leave the application theme on the child.
            // Match the slot's manifest so Material dialogs inherit a real
            // AppCompat dialog theme, even with no project resource table.
            setTheme(com.stardust.autojs.R.style.ScriptTheme_Translucent);
        }
        super.onCreate(state);
        try {
            // 必须在任何 WebView 创建前设置本进程独立的数据目录后缀。
            com.stardust.autojs.engine.node24.NodeWebView.prepareProcess(getApplicationContext());
            String xml = getIntent().getStringExtra("layoutXml");
            View root;
            if (xml != null && !xml.trim().isEmpty()) {
                root = NodeUiHost.inflateInlineLayout(this, xml, runtimeClasses);
            } else {
                int layoutId = getIntent().getIntExtra("layoutId", 0);
                if (bundle == null || !bundle.isCompiled()) {
                    throw new IllegalStateException("原生 Java UI 需要 build/project-res.apk；先用 tools/build-project-res.ps1 编译工程资源");
                }
                root = getLayoutInflater().inflate(layoutId, null);
            }
            // 编译布局的 <webview> 仍是 JsWebView；换成 NodeWebView，页面才能使用 $autojs 与
            // jsBridge 的真实回调（inline 布局已在 NodeUiHost 里换过，这里幂等）。
            root = com.stardust.autojs.engine.node24.NodeWebView.replaceJsWebViews(root);
            setContentView(root);
            org.json.JSONObject ids;
            if (xml != null && !xml.trim().isEmpty()) {
                // inline 没有 project-res.apk 的 R 表；从 XML 的 id="name" 建 binding。
                ids = NodeUiHost.buildInlineViews(root, xml);
            } else {
                ids = new org.json.JSONObject(bundle.getRJson()).optJSONObject("id");
                if (ids == null) ids = NodeUiHost.buildViewsForScale(root, bundle);
            }
            if (!NodeUiLocalSession.attach(this, token, root, ids)) finish();
        } catch (Throwable failure) {
            android.util.Log.e("NodeUiLocalActivity", "inflate failed", failure);
            NodeUiLocalSession.failed(token, failure);
            finish();
        }
    }
    @Override public boolean isFinishing() {
        return super.isFinishing() || ViewHostActivityOwner.isClosing(this);
    }
    @Override public <T extends View> T findViewById(int id) {
        T result = super.findViewById(id);
        if (result != null) return result;
        View hosted = NodeHostedWindow.hostedRoot(this);
        return hosted == null ? null : hosted.findViewById(id);
    }
    @Override public void setContentView(View root) {
        super.setContentView(root);
        NodeHostedWindow.contentChanged(this, root);
        // The first content is registered only after the launch token is accepted.
        // Direct activity.setContentView() from Java callbacks bypasses the JS session setter.
        if (NodeUiLocalSession.getActivity() == this) {
            StudioLiveRoot.activity(this, root, "node", getIntent().getStringExtra("projectDir"));
        }
    }
    /** 返回键：脚本覆盖 onBackPressed 时只派发事件，由脚本决定关闭；否则直接关闭。 */
    @Override public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        if (event.getKeyCode() == android.view.KeyEvent.KEYCODE_VOLUME_UP) {
            if (event.getAction() == android.view.KeyEvent.ACTION_UP && !event.isCanceled()) {
                relayVolumeUpStop();
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    /** The Activity runs in a Node process; the owning script is in another process. */
    private void relayVolumeUpStop() {
        String[][] receivers = {
                {"com.jdkshen.aijspro.external.StopAllScriptsReceiver",
                        "com.jdkshen.aijspro.STOP_ALL_SCRIPT_PROCESSES"},
                {"com.jdkshen.aijspro.inrt.autojs.InrtVolumeUpStopReceiver",
                        "com.jdkshen.aijspro.inrt.action.STOP_ALL_SCRIPTS"}
        };
        for (String[] receiver : receivers) {
            ComponentName component = new ComponentName(getPackageName(), receiver[0]);
            try {
                getPackageManager().getReceiverInfo(component, 0);
                sendBroadcast(new Intent(receiver[1]).setComponent(component)
                        .putExtra("reason", "window_volume_up"));
                return;
            } catch (PackageManager.NameNotFoundException ignored) {
                // This host does not contain this receiver; try the other one.
            } catch (RuntimeException error) {
                android.util.Log.w("NodeUiLocalActivity", "stop relay failed: " + receiver[0], error);
            }
        }
        com.stardust.autojs.ScriptEngineService.stopAllByVolumeUp();
    }

    @SuppressLint("MissingSuperCall")
    @Override public void onBackPressed() {
        if (NodeUiLocalSession.onBackPressed(this)) finish();
    }
    @Override public boolean onCreateOptionsMenu(android.view.Menu menu) {
        return NodeUiLocalSession.createOptionsMenu(menu) || super.onCreateOptionsMenu(menu);
    }
    @Override public boolean onOptionsItemSelected(android.view.MenuItem item) {
        return NodeUiLocalSession.optionsItemSelected(item) || super.onOptionsItemSelected(item);
    }
    @Override protected void onDestroy() {
        if (resourceOwner == resourceKey) {
            resourceOwner = null;
            NodeUiHost.setSessionResources(null);
        }
        NodeUiLocalSession.destroyed(this);
        super.onDestroy();
    }
}
