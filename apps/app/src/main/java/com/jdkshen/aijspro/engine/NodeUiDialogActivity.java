package com.jdkshen.aijspro.engine;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import com.stardust.autojs.engine.node24.NodeDialogSurface;
import com.stardust.autojs.engine.node24.NodeUiBridgeFacade;
import com.stardust.autojs.engine.node24.NodeUiProtocol;
import com.stardust.autojs.execution.ScriptUiDisplay;

import org.json.JSONObject;

/**
 * Transparent dialog Activity in :nodeui (:node24 dialogs call it through Binder).
 *
 * <p>两种结果通道：
 * <ul>
 *   <li>一次性方法（alert/confirm/prompt/select/single/multi/input）：用户操作后通过
 *       {@link NodeUiBridgeService#reportDialogResult(String, String)} 回一个最终 JSON；</li>
 *   <li>buildDialog/showDialog：{@code async:true} 时先回 {@code {shown:true}} 让 Node 侧
 *       Promise 立即 resolve，之后的事件通过 {@link NodeUiBridgeFacade#ACTION_DIALOG_EVENT}
 *       广播回 :node24；{@code setProgress}/{@code dismiss} 则走
 *       {@link NodeUiBridgeFacade#ACTION_DIALOG_CONTROL} 控制广播。</li>
 * </ul>
 */
public class NodeUiDialogActivity extends Activity {

    private static final String TAG = "NodeUiDialog";
    private static final java.util.Set<NodeUiDialogActivity> ACTIVE = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());
    public static void closeAll() {
        for (NodeUiDialogActivity activity : new java.util.ArrayList<>(ACTIVE)) activity.finish();
    }
    public static void closeOwner(String owner) {
        for (NodeUiDialogActivity activity : new java.util.ArrayList<>(ACTIVE)) {
            if (owner.equals(activity.mOwner)) activity.finish();
        }
    }
    private String mOwner = "";
    private NodeDialogSurface mSurface;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ACTIVE.add(this);
        String session = getIntent().getStringExtra(NodeUiProtocol.K_SESSION);
        mSurface = new NodeDialogSurface(this,
                result -> NodeUiBridgeService.reportDialogResult(session == null ? "" : session, result),
                this::finish, (dialog, keyCode, event) -> stopForVolume(event));
        String raw = getIntent().getStringExtra(NodeUiProtocol.K_REQUEST);
        try {
            JSONObject request = new JSONObject(raw == null ? "{}" : raw);
            mOwner = request.optString("owner", "");
            ScriptUiDisplay target = ScriptUiDisplay.read(request);
            if (target != null) target.verify(this);
            mSurface.open(request);
            if (target != null) target.confirm(this, getWindow().getDecorView());
        } catch (Throwable error) {
            Log.w(TAG, "show dialog failed", error);
            mSurface.fail(error);
        }
    }

    @Override protected void onDestroy() {
        ACTIVE.remove(this);
        if (mSurface != null) mSurface.close();
        super.onDestroy();
    }

    @Override public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        return stopForVolume(event) || super.dispatchKeyEvent(event);
    }
    private boolean stopForVolume(android.view.KeyEvent event) {
        if (event.getKeyCode() == android.view.KeyEvent.KEYCODE_VOLUME_UP) {
            if (event.getAction() == android.view.KeyEvent.ACTION_UP && !event.isCanceled()) {
                com.jdkshen.aijspro.external.HostScripts.stopAllScripts(this);
            }
            return true;
        }
        return false;
    }
}
