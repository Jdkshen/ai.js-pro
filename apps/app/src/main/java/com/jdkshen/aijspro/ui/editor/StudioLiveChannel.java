package com.jdkshen.aijspro.ui.editor;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.Process;
import android.os.SystemClock;

import com.stardust.autojs.engine.node24.StudioLiveEndpoint;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;

/** Discovery is explicit; subsequent frames go directly to the chosen window's process. */
public final class StudioLiveChannel {
    private StudioLiveChannel() {}
    private static final Map<Integer,Messenger> peers=new ConcurrentHashMap<>();
    private static final HandlerThread thread=new HandlerThread("studio-live-replies");
    static { thread.start(); }

    static void register(int pid, Messenger server) {
        if (pid <= 0 || !server.getBinder().isBinderAlive()) return;
        Messenger previous = peers.put(pid, server);
        if (server.equals(previous)) return;
        try {
            server.getBinder().linkToDeath(() -> peers.remove(pid, server), 0);
        } catch (android.os.RemoteException gone) {
            peers.remove(pid, server);
        }
    }

    static JSONObject targets(Context context) throws Exception {
        checkWorker();
        CountDownLatch collected = new CountDownLatch(1);
        Handler handler = new Handler(thread.getLooper(), m -> {
            if (m.sendingUid == Process.myUid() && m.replyTo != null) register(m.arg1, m.replyTo);
            return true;
        });
        context.sendBroadcast(new Intent(context.getPackageName()+StudioLiveEndpoint.ACTION)
                .setPackage(context.getPackageName()).putExtra("inbox", new Messenger(handler)));
        // Broadcast is a recovery path after a main-process restart. Late replies stay usable.
        handler.postDelayed(collected::countDown, 450);
        collected.await(1, TimeUnit.SECONDS);
        Map<Integer,Messenger> servers = new HashMap<>(peers);
        Map<Integer,Bundle> responses = new ConcurrentHashMap<>();
        CountDownLatch ready = new CountDownLatch(servers.size());
        JSONArray list = new JSONArray(), warnings = new JSONArray();
        // Give all processes one shared deadline, even if an idle script process is frozen.
        for (Map.Entry<Integer,Messenger> item : servers.entrySet()) {
            int pid = item.getKey();
            try {
                dispatch(item.getValue(), obj("action","targets"), m -> {
                    if (m.sendingUid == Process.myUid() && responses.putIfAbsent(pid,m.getData()) == null)
                        ready.countDown();
                    return true;
                });
            } catch (android.os.RemoteException dead) {
                peers.remove(pid,item.getValue());
                ready.countDown();
            }
        }
        ready.await(1800,TimeUnit.MILLISECONDS);
        int skipped = 0, responding = 0;
        for (int pid : servers.keySet()) {
            Bundle reply = responses.get(pid);
            if (reply == null) {
                warnings.put("运行进程 " + pid + " 已退出或未及时响应");
                continue;
            }
            try {
                JSONObject current = decode(reply);
                JSONArray items = current.getJSONArray("targets");
                skipped += current.optInt("skippedWindowCount");
                for (int i=0;i<items.length();i++) list.put(items.getJSONObject(i));
                responding++;
            } catch (Exception e) { warnings.put(e.getMessage()); }
        }
        String status = list.length() > 0 ? "READY" : skipped > 0 ? "WINDOW_NOT_READY" :
                warnings.length() > 0 ? "UNAVAILABLE" : servers.isEmpty() ? "NO_ENDPOINT" : "NO_WINDOW";
        return obj("targets",list,"warnings",warnings,"discoveryStatus",status,
                "registeredProcessCount",servers.size(),"respondingProcessCount",responding,
                "skippedWindowCount",skipped);
    }

    /**
     * discoveryStatus 的用户说明。手机工作室对话框与 MCP runtimeRules 共用这一份，避免两边文案漂移。
     * 独立静态嵌套类：MCP 的纯 JVM 单测读文案时不会触发 StudioLiveChannel 的 HandlerThread 静态初始化。
     */
    public static final class DiscoveryReason {
        private DiscoveryReason() {}

        /** status 取自 targets() 的 discoveryStatus：READY / NO_ENDPOINT / NO_WINDOW / WINDOW_NOT_READY / UNAVAILABLE。 */
        public static String reason(String status) {
            String code = status == null ? "" : status;
            switch (code) {
                case "READY": return "已发现可用的运行窗口";
                case "NO_ENDPOINT": return "未发现运行进程：请先运行脚本并保持界面打开";
                case "NO_WINDOW": return "已发现运行进程，但没有运行窗口：请运行带界面的脚本并保持窗口打开";
                case "WINDOW_NOT_READY": return "运行窗口尚未挂载或未完成测量：请等界面就绪后重试";
                case "UNAVAILABLE": return "运行进程失联或未及时响应：请确认脚本仍在运行后重试";
                default: return "未发现运行窗口：请先运行脚本并保持界面打开";
            }
        }
    }

    static JSONObject command(JSONObject request) throws Exception {
        String target=request.getString("targetId");
        if (!target.matches("[0-9]{1,10}:[A-Za-z0-9-]{1,80}")) throw new IllegalArgumentException("请选择运行窗口");
        Messenger server=peers.get(Integer.parseInt(target.substring(0,target.indexOf(':'))));
        if (server==null || !server.getBinder().isBinderAlive()) throw new IllegalStateException("运行窗口失效，请重新获取 runtime_targets");
        JSONObject reply=send(server,request);
        if ("query".equals(request.getString("action"))) {
            if (!target.equals(reply.getString("targetId"))) throw new IllegalStateException("运行窗口已变化");
            reply.put("sessionId","live");
        }
        return reply;
    }

    private static void checkWorker() {
        if (Looper.myLooper()==Looper.getMainLooper()) throw new IllegalStateException("不能在界面线程等待联动");
    }

    private static JSONObject send(Messenger peer,JSONObject request) throws Exception {
        checkWorker();
        CountDownLatch ready=new CountDownLatch(1);
        Bundle[] reply=new Bundle[1];
        dispatch(peer, request, m -> {
            if (m.sendingUid==Process.myUid()) { reply[0]=m.getData(); ready.countDown(); }
            return true;
        });
        if (!ready.await(1800,TimeUnit.MILLISECONDS)) throw new IllegalStateException("运行窗口响应超时，请检查脚本");
        return decode(reply[0]);
    }

    private static void dispatch(Messenger peer, JSONObject request, Handler.Callback callback)
            throws android.os.RemoteException {
        Message command=Message.obtain();
        command.replyTo=new Messenger(new Handler(thread.getLooper(),callback));
        command.getData().putString("request",request.toString());
        command.getData().putLong("until",SystemClock.elapsedRealtime()+1500);
        peer.send(command);
    }

    private static JSONObject decode(Bundle reply) throws Exception {
        if (reply.containsKey("error")) throw new IllegalStateException(reply.getString("error"));
        return new JSONObject(reply.getString("result"));
    }
}
