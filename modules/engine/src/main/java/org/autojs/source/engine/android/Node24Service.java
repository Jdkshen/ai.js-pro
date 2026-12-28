// SPDX-License-Identifier: MIT
package org.autojs.source.engine.android;

import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.*;
import android.system.Os;
import com.stardust.autojs.engine.node24.NodeHostedCommands;
import com.stardust.autojs.execution.ScriptUiDisplay;
import com.stardust.autojs.engine.node24.NodeHostedWindow;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import org.autojs.source.engine.Node24Engine;
import org.json.JSONArray;
import org.json.JSONObject;

/** Non-exported, one-active-run service in :node24. No legacy application boot. */
public class Node24Service extends Service {
    private static volatile String processName;
    public static String actualProcessName() {
        String value = processName;
        if (value != null) return value;
        if (Build.VERSION.SDK_INT >= 28) value = android.app.Application.getProcessName();
        if (value == null || value.isEmpty()) {
            try (java.io.FileInputStream input = new java.io.FileInputStream("/proc/self/cmdline")) {
                byte[] bytes = new byte[512]; int count = input.read(bytes), end = 0;
                while (end < count && bytes[end] != 0) end++;
                value = new String(bytes, 0, end, java.nio.charset.StandardCharsets.UTF_8);
            } catch (Exception ignored) { value = ""; }
        }
        processName = value;
        return value;
    }
    public static final int EXECUTE=1,RESULT=2,CANCEL=3,EVENT=4,LOG=5;
    static final int HOST_READY=6,HOST_COMMAND=7,HOST_REPLY=8,JOB_STARTED=9;
    // task-167：主进程 -> :node24 的任务状态广播/控制通道（主进程任务页要能看到 uiScript keep-alive 任务）。
    public static final String ACTION_NODE24_STATE="com.jdkshen.aijspro.NODE24_STATE";
    public static final String ACTION_NODE24_CONTROL="com.jdkshen.aijspro.NODE24_CONTROL";
    /** task-175 spike：同进程多 Node24Engine 并行/取消验证（仅 debug 触发）。 */
    public static final String ACTION_NODE24_SPIKE="com.jdkshen.aijspro.NODE24_SPIKE";
    public static final String EXTRA_STATE="state",EXTRA_COMMAND="command",EXTRA_ID="id",
        EXTRA_FILENAME="filename",EXTRA_SOURCE="source",EXTRA_UI_SCRIPT="uiScript",
        EXTRA_STARTED_AT="startedAt",EXTRA_CANCELLED="cancelled";
    private BroadcastReceiver controlReceiver;
    /** uiScript/显式 hold 的 native 事件循环寿命上限；与 Node24Client 的等待预算一致。 */
    private static final long UI_HOLD_FALLBACK_MS=600_000L;
    /** UI 已关闭后给 JS 清理（destroy 回调/stopRunning）的宽限；超时则取消 native 执行。 */
    private static final long UI_CLOSE_GRACE_MS=1_000L;
    /** 未观察到 closeRequested 时，UI 从有到无的兜底宽限（避免把替换界面的短暂空窗当关闭）。 */
    private static final long UI_CLOSE_FALLBACK_MS=3_000L;
    /** Activity show/replacement 的最长等待（NodeUiActivityClient.show 为 10s）；此窗口内不算 UI 关闭。 */
    private static final long UI_REPLACEMENT_WINDOW_MS=10_000L;
    /** UI 生命周期轮询间隔（独立 daemon 线程，不在主线程/Binder 线程）。 */
    private static final long UI_WATCH_INTERVAL_MS=200L;
    /** 实时控制台与最终 logs 桶共用 64 KiB 预算；另限消息条数，避免逐行 Binder 消息打满事务队列。 */
    private static final int LIVE_LOG_BUDGET_BYTES=65536;
    private static final int LIVE_LOG_MAX_LINES=4096;
    private static final long SOFT_STOP_GRACE_MS=750L;
    private static final long NATIVE_STOP_GRACE_MS=2500L;
    private static final long CLEANUP_DEADLINE_MS=6000L;
    private static final int FORCE_STOP_REQUESTS=4;
    private static final NodeProcessSlot PROCESS_SLOT = new NodeProcessSlot();
    private final AtomicReference<Job> active=new AtomicReference<>();
    private boolean destroyed;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    // The Node worker is occupied for the whole lifetime of a UI. Never block it or
    // the main Messenger handler on a command which needs the Android UI thread.
    private final ThreadPoolExecutor hostedWorker=new ThreadPoolExecutor(0,1,20,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1),r -> new Thread(r,"node24-hosted-command"));
    // task-174：单 job 槽忙时不再立刻 BUSY，而是有界排队（≤8s）；超时才回明确中文提示。
    private static final long PENDING_TIMEOUT_MS=8000L;
    private static final int MAX_PENDING_JOBS=4;
    private final java.util.ArrayDeque<PendingJob> pending=new java.util.ArrayDeque<>();
    private final Handler mainHandler=new Handler(Looper.getMainLooper());
    private final class PendingJob {
        final Job job;final long deadline;
        PendingJob(Job job,long deadline){this.job=job;this.deadline=deadline;}
    }
    private final Messenger messenger=new Messenger(new Handler(Looper.getMainLooper()) {
        @Override public void handleMessage(Message message) {
            if (message.sendingUid!=android.os.Process.myUid()) return;
            if (message.what==HOST_COMMAND) {
                dispatchHosted(message);
                return;
            }
            if (message.what==CANCEL) {
                cancelJob(message.getData().getString("id"));
                return;
            }
            if (message.what==EVENT) {
                // task-58/59：主进程把 UI/生命周期事件投递到 :node24 的轮询队列（B 的 NodeUiHost 用）。
                Job job=active.get();
                if (job!=null && job.id.equals(message.getData().getString("id"))) job.postEvent(message.getData());
                return;
            }
            if (message.what!=EXECUTE || message.replyTo==null) return;
            String id=null;
            try {
                JSONObject request=new JSONObject(message.getData().getString("payload"));
                id=request.getString("id");
                Job job=new Job(request,message.replyTo);
                if(!active.compareAndSet(null,job)) { enqueuePending(job); return; }
                startJob(job);
            } catch(Exception error) {
                android.util.Log.e("Node24Service","Invalid engine request",error);
                if(id!=null) try {
                    sendResult(message.replyTo, new JSONObject().put("id",id).put("status","ENGINE_ERROR")
                            .put("success",false).put("message","Node 请求无效：" + error.getMessage()).toString());
                } catch(Exception replyError) { android.util.Log.w("Node24Service","Cannot report invalid request",replyError); }
            }
        }
    });

    /** Main looper only. Claim the process before dispatching anything to the worker. */
    private void startJob(Job job) {
        if (destroyed || !PROCESS_SLOT.acquire(job.lease)) {
            active.compareAndSet(job, null);
            replyBusy(job,"上一个 Node 实例仍在退出，请稍后重试");
            return;
        }
        broadcastState("started",job);
        worker.execute(job);
    }

    private void cancelJob(String id) {
        if (id == null) return;
        Job job=active.get();
        if (job!=null && job.id.equals(id)) { job.cancel(); return; }
        Job queued=null;
        synchronized (pending) {
            for (java.util.Iterator<PendingJob> it=pending.iterator(); it.hasNext();) {
                Job candidate=it.next().job;
                if (candidate.id.equals(id)) { it.remove(); queued=candidate; break; }
            }
        }
        if (queued!=null) try {
            queued.reply(new JSONObject().put("status","CANCELLED").put("success",false).put("cancelled",true));
        } catch (org.json.JSONException invalid) { android.util.Log.w("Node24Service","Invalid cancellation reply",invalid); }
    }
    /** task-174：当前 job 忙时排队；等待期间不再让客户端立刻 BUSY。 */
    private void enqueuePending(Job job) {
        Job running=active.get();
        if(running!=null && running.cancelled) {
            // 正在停止：进程马上会被结束，排队请求会随进程丢失；立刻回明确提示让用户稍后重试。
            replyBusy(job,"当前 Node 脚本正在停止，请稍后重试");
            return;
        }
        synchronized(pending) {
            if(pending.size()>=MAX_PENDING_JOBS) {
                replyBusy(job,"已有 Node 脚本正在运行（排队已满），请先停止后再运行");
                return;
            }
            pending.addLast(new PendingJob(job,SystemClock.elapsedRealtime()+PENDING_TIMEOUT_MS));
            android.util.Log.i("Node24Service","job queued id="+job.id
                    +" pending="+pending.size()+" active="+(running==null?"none":running.id));
        }
        mainHandler.postDelayed(this::drainPending,PENDING_TIMEOUT_MS+100L);
    }

    /** 从排队请求里取下一个可执行 job；过期请求回明确中文 BUSY。 */
    private void drainPending() {
        synchronized(pending) {
            while(!pending.isEmpty()) {
                PendingJob head=pending.peekFirst();
                if(head==null) return;
                if(SystemClock.elapsedRealtime()>head.deadline) {
                    pending.pollFirst();
                    replyBusy(head.job,"已有 Node 脚本正在运行（Node UI/悬浮窗或上一个任务未结束），已等待 8 秒仍未释放；请先停止当前脚本再运行");
                    continue;
                }
                if(active.compareAndSet(null,head.job)) {
                    pending.pollFirst();
                    startJob(head.job);
                }
                return;
            }
        }
    }

    /** task-174：取消时把排队请求全部回明确提示，避免它们等 8s 或随进程丢失导致客户端超时。 */
    private void failPendingForCancel() {
        synchronized(pending) {
            while(!pending.isEmpty()) {
                PendingJob item=pending.pollFirst();
                if(item!=null) replyBusy(item.job,"当前 Node 脚本正在停止，请稍后重试");
            }
        }
    }

    private void replyBusy(Job job,String message) {
        if(job==null) return;
        android.util.Log.w("Node24Service","job busy id="+job.id+" message="+message);
        try { job.reply(new JSONObject().put("status","BUSY").put("success",false).put("message",message)); }
        catch(Exception ignored) { }
    }

    @Override public void onCreate() {
        super.onCreate();
        // task-167：主进程任务页「停止」/「停止全部」通过广播下发 cancel/cancelAll（非导出，同一 UID）。
        try {
            controlReceiver=new BroadcastReceiver() {
                @Override public void onReceive(Context context,Intent intent) {
                    if(intent==null)return;
                    Job job=active.get();
                    String command=intent.getStringExtra(EXTRA_COMMAND);
                    if("cancelAll".equals(command)) {
                        failPendingForCancel();
                        if(job!=null) job.cancel();
                    }
                    else if("cancel".equals(command)) cancelJob(intent.getStringExtra(EXTRA_ID));
                    else if(job!=null && "query".equals(command)) broadcastState("started",job);
                }
            };
            IntentFilter filter=new IntentFilter(ACTION_NODE24_CONTROL);
            if(Build.VERSION.SDK_INT>=33) registerReceiver(controlReceiver,filter,Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(controlReceiver,filter);
        } catch(Throwable error) { android.util.Log.w("Node24Service","register control receiver failed",error); }
    }
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        if(intent!=null && ACTION_NODE24_SPIKE.equals(intent.getAction())){
            new Thread(this::runMultiEngineSpike,"node24-multi-spike").start();
            return START_NOT_STICKY;
        }
        return super.onStartCommand(intent,flags,startId);
    }

    /**
     * task-175 spike：在同一进程创建 2 个 Node24Engine 并行执行，并测试第三个的 cancel。
     * 结果只打 logcat（SPIKE_*），不进入生产执行路径；用于确认 libajsnode24bridge 是否支持多实例。
     */
    private void runMultiEngineSpike(){
        android.util.Log.i("SPIKE","SPIKE_START pid="+android.os.Process.myPid());
        Node24Engine a=null,b=null,c=null;
        try {
            Node24Libraries.load(this);
            final Node24Engine ea=new Node24Engine(); a=ea;
            final Node24Engine eb=new Node24Engine(); b=eb;
            final long[] times=new long[2];
            final String[] results=new String[2];
            final long wallStart=android.os.SystemClock.elapsedRealtime();
            Thread ta=new Thread(()->{
                long t0=android.os.SystemClock.elapsedRealtime();
                try {
                    Node24Engine.Result r=ea.execute(
                        "\"nodejs\"; const t=Date.now(); setTimeout(()=>{ console.log('SPIKE_A_DONE '+(Date.now()-t)); },3000);",
                        "/spike-a.js",20000L);
                    results[0]="exit="+r.exitCode+" cancelled="+r.cancelled+" error="+r.error;
                } catch(Throwable e){ results[0]="ERROR "+e; }
                times[0]=android.os.SystemClock.elapsedRealtime()-t0;
                android.util.Log.i("SPIKE","SPIKE_A_END ms="+times[0]+" "+results[0]);
            },"spike-a");
            Thread tb=new Thread(()->{
                long t0=android.os.SystemClock.elapsedRealtime();
                try {
                    Node24Engine.Result r=eb.execute(
                        "\"nodejs\"; const t=Date.now(); let n=0; const id=setInterval(()=>{ n++; if(n>=6){ clearInterval(id); console.log('SPIKE_B_DONE '+(Date.now()-t)); } },500);",
                        "/spike-b.js",20000L);
                    results[1]="exit="+r.exitCode+" cancelled="+r.cancelled+" error="+r.error;
                } catch(Throwable e){ results[1]="ERROR "+e; }
                times[1]=android.os.SystemClock.elapsedRealtime()-t0;
                android.util.Log.i("SPIKE","SPIKE_B_END ms="+times[1]+" "+results[1]);
            },"spike-b");
            ta.start(); tb.start();
            ta.join(25000); tb.join(25000);
            android.util.Log.i("SPIKE","SPIKE_PARALLEL wall="+(android.os.SystemClock.elapsedRealtime()-wallStart)
                +" a="+times[0]+" b="+times[1]+" bothEnded="+(ta.isAlive()==false && tb.isAlive()==false));
            // cancel 测试：单实例长循环，1s 后 cancel。
            final Node24Engine ec=new Node24Engine(); c=ec;
            final Node24Engine.Result[] cancelResult=new Node24Engine.Result[1];
            Thread tc=new Thread(()->{
                try { cancelResult[0]=ec.execute("\"nodejs\"; setInterval(()=>{},1000);","/spike-c.js",30000L); }
                catch(Throwable e){ android.util.Log.i("SPIKE","SPIKE_C_ERROR "+e); }
            },"spike-c");
            tc.start(); Thread.sleep(1000L); ec.cancel();
            tc.join(8000);
            android.util.Log.i("SPIKE","SPIKE_CANCEL alive="+tc.isAlive()
                +" result="+(cancelResult[0]==null?"null":("cancelled="+cancelResult[0].cancelled+" exit="+cancelResult[0].exitCode)));
        } catch(Throwable error){
            android.util.Log.e("SPIKE","SPIKE_FAIL",error);
        } finally {
            try{ if(a!=null)a.close(); }catch(Throwable ignored){ android.util.Log.w("SPIKE","stream a close failed",ignored); }
            try{ if(b!=null)b.close(); }catch(Throwable ignored){ android.util.Log.w("SPIKE","stream b close failed",ignored); }
            try{ if(c!=null)c.close(); }catch(Throwable ignored){ android.util.Log.w("SPIKE","stream c close failed",ignored); }
            android.util.Log.i("SPIKE","SPIKE_END");
        }
    }

    private void dispatchHosted(Message message) {
        Job job=active.get();
        Bundle data=message.getData();
        String nonce=data.getString("nonce");
        if(job==null || message.replyTo==null || !job.reply.equals(message.replyTo)
                || !job.id.equals(data.getString("id")) || job.ticket==null
                || !job.ticket.equals(data.getString(NodeHostedCommands.TICKET))
                || !NodeHostedCommands.valid(nonce))return;
        String json=data.getString("payload");
        long deadline=data.getLong("deadline");
        if(json==null || json.isEmpty() || json.length()>NodeHostedCommands.MAX_CHARS) {
            job.hostedReply(nonce,NodeHostedCommands.error("VIEWHOST_REQUEST_SIZE","Node 托管请求为空或过大",false));
            return;
        }
        try {
            hostedWorker.execute(() -> {
                long left=deadline-SystemClock.elapsedRealtime();
                String result;
                if(active.get()!=job || !job.hosted || job.cancelled || job.executeReturned)
                    result=NodeHostedCommands.ended();
                else if(left<=0 || left>NodeHostedCommands.MAX_TIMEOUT_MS)
                    result=NodeHostedCommands.timeout(false);
                else try {
                    result=NodeHostedWindow.command(job.ticket,json,left,data);
                    if(result==null || result.isEmpty() || result.length()>NodeHostedCommands.MAX_CHARS)
                        result=NodeHostedCommands.error("VIEWHOST_RESPONSE_SIZE","Node 托管响应为空或过大",true);
                } catch(Exception e) {
                    result=NodeHostedCommands.error("VIEWHOST_COMMAND_FAILED","Node 托管命令执行失败",true);
                }
                job.hostedReply(nonce,result);
            });
        } catch(RejectedExecutionException busy) {
            job.hostedReply(nonce,NodeHostedCommands.error("VIEWHOST_BUSY","Node 托管命令繁忙",false));
        }
    }

    @Override public IBinder onBind(Intent intent) { return messenger.getBinder(); }
    @Override public void onDestroy() {
        destroyed=true;
        failPendingForCancel();
        try { if(controlReceiver!=null) unregisterReceiver(controlReceiver); } catch(Throwable ignored) { }
        controlReceiver=null;
        Job job=active.get();if(job!=null)job.cancel();hostedWorker.shutdownNow();worker.shutdown();super.onDestroy();
    }
    /** 任务状态广播：started/finished/cancelled + id/filename/uiScript/startedAt，供主进程任务页登记。 */
    private void broadcastState(String state,Job job) {
        if(job==null)return;
        try {
            Intent intent=new Intent(ACTION_NODE24_STATE).setPackage(getPackageName());
            intent.putExtra(EXTRA_STATE,state).putExtra(EXTRA_ID,job.id)
                .putExtra(EXTRA_FILENAME,job.filename).putExtra(EXTRA_SOURCE,
                    job.source.length()>4096 ? job.source.substring(0,4096) : job.source)
                .putExtra(EXTRA_UI_SCRIPT,job.uiScript).putExtra(EXTRA_STARTED_AT,job.startedAt)
                .putExtra(EXTRA_CANCELLED,job.cancelled)
                .putExtra("executionState", job.lifecycle.phase().name());
            sendBroadcast(intent);
        } catch(Throwable error) { android.util.Log.w("Node24Service","broadcast state failed",error); }
    }
    private static void sendResult(Messenger reply, String json) throws RemoteException {
        Message response = Message.obtain(null, RESULT);
        Bundle data = new Bundle();
        data.putString("payload", json);
        response.setData(data);
        reply.send(response);
    }
    private final class Job implements Runnable {
        final Object lease=new Object();
        final String id,source,filename;final long timeout;final long holdMillis;final boolean uiScript;final Messenger reply;
        final String ticket;
        final ScriptUiDisplay uiDisplay;
        volatile boolean hosted;
        final int ownerEngineId;
        final long startedAt=System.currentTimeMillis();
        final com.stardust.autojs.engine.ScriptExecutionLifecycle lifecycle =
                new com.stardust.autojs.engine.ScriptExecutionLifecycle();
        final java.util.concurrent.CountDownLatch executionDone = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch retirementDone = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.atomic.AtomicBoolean hardCancelStarted = new java.util.concurrent.atomic.AtomicBoolean();
        volatile boolean cancelled;volatile boolean finished;volatile boolean executeReturned;volatile Node24Engine engine;volatile Node24HostBridge host;
        volatile boolean runComplete, cleanupComplete, cleanupFailed;
        final java.util.concurrent.atomic.AtomicBoolean retirementScheduled = new java.util.concurrent.atomic.AtomicBoolean();
        final java.util.concurrent.atomic.AtomicBoolean retirementWatchStarted = new java.util.concurrent.atomic.AtomicBoolean();
        final java.util.concurrent.atomic.AtomicBoolean retirementClaimed = new java.util.concurrent.atomic.AtomicBoolean();
        final java.util.concurrent.atomic.AtomicBoolean replied = new java.util.concurrent.atomic.AtomicBoolean();
        /** 实时日志只由 node24-output 线程写入；锁同时保护 seq/delivered 与 64 KiB/条数预算。 */
        private final java.util.concurrent.atomic.AtomicBoolean cleanupStarted=
                new java.util.concurrent.atomic.AtomicBoolean();
        private volatile Thread cleanupThread;
        private final Object logLock=new Object();
        private int logSeq,logBytes,logLines,deliveredLogs;
        private boolean logStreamStopped;
        Job(JSONObject request,Messenger reply) throws Exception {
            this.reply=reply;id=request.getString("id");
            ownerEngineId=request.optInt("ownerEngineId",-1);
            source=request.has("sourceFile")
                ? Node24SourceTransport.read(getCacheDir(),request.getString("sourceFile"))
                : request.getString("source");
            filename=request.getString("filename");timeout=request.getLong("timeoutMillis");
            holdMillis=Math.max(0L,Math.min(600_000L,request.optLong("holdMillis",0L)));
            uiScript=request.optBoolean("uiScript",false);
            ticket=request.optString(NodeHostedCommands.TICKET,null);
            uiDisplay=ScriptUiDisplay.read(request);
            if (uiDisplay!=null && ticket!=null) throw new IOException("虚拟屏目标和执行模式冲突");
            if(!id.matches("[A-Za-z0-9_-]{1,64}") || source.length()>Node24SourceTransport.MAX_BYTES || !filename.startsWith("/")
                || filename.length()>1024 || filename.indexOf(0)>=0 || timeout<1 || timeout>3600000)
                throw new IOException("Invalid Node request (timeout 1..3600000 ms)");
        }
        private void hostedReply(String nonce,String result) {
            try {
                Message message=Message.obtain(null,nonce==null?HOST_READY:HOST_REPLY);
                Bundle data=new Bundle();
                data.putString("id",id);
                data.putString(NodeHostedCommands.TICKET,ticket);
                data.putString("nonce",nonce);
                data.putString("payload",result);
                message.setData(data);
                reply.send(message);
            } catch(RemoteException disconnected) {
                if(nonce==null)cancel();
            }
        }
        void cancel() {
            final boolean first;
            final int requests;
            synchronized (this) {
                if (finished) return;
                requests = lifecycle.requestStop();
                first = !cancelled;
                cancelled = true;
            }
            if (!first) {
                if (requests >= FORCE_STOP_REQUESTS) startHardCancellation();
                return;
            }
            Node24HostBridge currentHost = host;
            if (currentHost != null) currentHost.cancelDisplayGestures();
            failPendingForCancel();
            broadcastState("stopping", this);
            final Node24Engine current = engine;
            if (current != null && !executeReturned) {
                Thread soft = new Thread(() -> {
                    try {
                        if (!current.requestExit() && !executeReturned) startHardCancellation();
                    } catch (Throwable unavailable) {
                        if (!executeReturned && !finished) startHardCancellation();
                    }
                }, "node24-request-exit");
                soft.setDaemon(true);
                soft.start();
            }
            Thread deadline = new Thread(() -> {
                try {
                    if (!executionDone.await(SOFT_STOP_GRACE_MS, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                        startHardCancellation();
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    startHardCancellation();
                }
            }, "node24-soft-stop-deadline");
            deadline.setDaemon(true);
            deadline.start();
        }

        private void startHardCancellation() {
            if (executeReturned || finished || !hardCancelStarted.compareAndSet(false, true)) return;
            Thread hard = new Thread(this::cancelNativeAndArmWatchdog, "node24-hard-stop");
            hard.setDaemon(true);
            hard.start();
        }

        private void cancelNativeAndArmWatchdog() {
            lifecycle.cancelling();
            // task-174：取消立即失败掉排队请求（进程即将结束，排队请求不可能再执行）。
            failPendingForCancel();
            // 先取 engine/host 快照并按顺序取消：先 cancel native（异步，execute 尚未返回时也可调用），
            // 再唤醒可能卡在投屏授权页的宿主线程。反过来先唤醒会让 JS 抢先退出并把 engine 置空，
            // 导致这里错过 native cancel，最终把取消误报成 success。
            Node24Engine current=engine;
            Node24HostBridge currentHost=host;
            if(currentHost!=null) currentHost.beginCallbackShutdown();
            if(current!=null)try{current.cancel();}catch(IllegalStateException alreadyClosed){}
            if(currentHost!=null) currentHost.cancelPendingProjection();
            if(currentHost!=null) startCleanup(currentHost);
            // task-181：池进程（:node24_1..N）取消只取消 native，不 800ms 杀进程；
            // 给 2.5s 宽限让 execute 正常以 CANCELLED 返回，超时仍未返回才 kill/invalidate。
            final boolean poolProcess = isPoolProcess();
            if (!poolProcess) {
                // legacy :node24 保持原行为：800ms 硬兜底（task-174）。
                Thread forceHalt = new Thread(() -> {
                    try { Thread.sleep(800L); } catch (InterruptedException ignored) { return; }
                    Job running=active.get();
                    if(running!=null && running!=this) return;
                    android.util.Log.w("Node24Service","cancel force halt id="+id
                            +" active="+(running==null?"none":running.id));
                    haltUnfinished("停止请求超时");
                }, "node24-cancel-forcehalt");
                forceHalt.setDaemon(true);
                forceHalt.start();
            }
            Thread watchdog = new Thread(() -> {
                try { executionDone.await(NATIVE_STOP_GRACE_MS, java.util.concurrent.TimeUnit.MILLISECONDS); }
                catch (InterruptedException ignored) { return; }
                Job running=active.get();
                if(running!=null && running!=this) return;
                if (poolProcess && (finished || executeReturned)) {
                    // task-185：池进程里 execute 已返回（cancelled 结果已/正在回复），
                    // 此时还要做 closeUiAfterExecution/bridge.close 等清理；杀死进程会让
                    // Node24Client 变成 IOException: Node24 service disconnected，
                    // 用户主动关 Node UI 会被误报成脚本错误。清理完成自然会回复 CANCELLED。
                    android.util.Log.i("Node24Service","cancel pool graceful: finished="+finished
                            +" executeReturned="+executeReturned+" id="+id);
                    return;
                }
                android.util.Log.w("Node24Service","cancel watchdog: force halt id="+id
                        +" pool="+poolProcess+" finished="+finished);
                haltUnfinished("原生引擎停止超时");
            }, "node24-cancel-watchdog");
            watchdog.setDaemon(true);
            watchdog.start();
        }

        /** task-175：池进程（:node24_1..N）取消后保持 warm，下一次运行可 <1s 复用；旧 :node24 继续退出。 */
        private boolean isPoolProcess() {
            return actualProcessName().contains(":node24_");
        }

        private void haltUnfinished(String reason) {
            // Normal release and an expired watchdog can race. Claim the slot before
            // draining its queue, otherwise a late timeout may kill a new occupant.
            if(active.get() != this || !retirementClaimed.compareAndSet(false,true)
                    || !PROCESS_SLOT.retire(lease, false)) return;
            failPendingForCancel();
            // The slot is unsafe. Keep it occupied until death, but send a terminal result
            // before killing it so a requested stop is not mistaken for an unexpected crash.
            try {
                reply(NodeProcessExit.retirement(cancelled, reason));
            } catch (org.json.JSONException invalid) {
                android.util.Log.w("Node24Service", "Unable to report slot retirement", invalid);
            }
            haltProcess();
        }

        private void haltProcess() {
            try { stopSelf(); } catch(Throwable ignored) { }
            try { android.os.Process.killProcess(android.os.Process.myPid()); } catch(Throwable ignored) { }
        }

        void finishAndHaltIfCancelled() {
            finished = true;
            if (!cancelled || isPoolProcess()) return;
            Thread halt = new Thread(() -> {
                try { Thread.sleep(350L); } catch (InterruptedException ignored) { }
                // task-174：有排队请求/新 job 接手时不能杀进程。
                synchronized(pending) { if(!pending.isEmpty()) return; }
                if(PROCESS_SLOT.retire(lease, true)) haltProcess();
            }, "node24-cancel-halt");
            halt.setDaemon(true);
            halt.start();
        }

        // task-174：旧的 800ms halt 已合并进 cancel() 的 forceHalt（1.5s + 新 job 检测）。
        /**
         * Visible UI lives until closed or explicitly stopped. Ordinary scripts retain their budget.
         */
        long nativeTimeoutMillis() {
            if(uiScript) return 0L;
            if(!uiScript && holdMillis<=0L) return timeout;
            long budget=holdMillis>0L?holdMillis:UI_HOLD_FALLBACK_MS;
            return Math.max(1L,Math.min(UI_HOLD_FALLBACK_MS,budget));
        }
        /** native 已返回后关闭残留 UI：此时已没有 JS 事件循环能继续驱动界面。 */
        void closeUiAfterExecution(Node24HostBridge bridge) {
            boolean overlay=false,activity=false;
            try { overlay=bridge.hasUiOverlay(); } catch(Throwable ignored) { }
            try { activity=bridge.hasNodeUiActivity(); } catch(Throwable ignored) { }
            // task-164：floating overlay 不在 NodeUiHost.hasOverlay 状态里；只要 job 结束就无条件 closeAll，
            // 避免脚本结束/取消后浮窗常驻、多次运行叠加。
            try {
                boolean closed=bridge.closeUiOverlay();
                // task-218：direct = WindowManagerGlobal.mViews 里直接挂载的 Node overlay 清理数。
                int direct=bridge.getLastDirectOverlayCount();
                android.util.Log.i("Node24Service","post-execute ui close id="+id
                        +" overlay="+overlay+" activity="+activity+" direct="+direct+" requested="+closed);
            } catch(Throwable error) {
                cleanupFailed = true;
                android.util.Log.w("Node24Service","post-execute ui close failed id="+id,error);
            }
            // task-94：主进程 NodeUiActivity 也在这里关闭（在 active 清空前，避免误关下一任务的 session）。
            try {
                com.stardust.autojs.engine.node24.NodeUiActivityClient client=
                        com.stardust.autojs.engine.node24.NodeUiActivityClient.get();
                if(client.hasActivity() && !client.isClosed()) client.close();
            } catch(Throwable closeError) {
                cleanupFailed = true;
                android.util.Log.w("Node24Service","close NodeUiActivity failed",closeError);
            }
        }
        /** task-186：UI/Binder 清理放到独立线程，Job 只做有界等待，避免阻塞重跑窗口。 */
        void startCleanup(Node24HostBridge bridge) {
            if(bridge==null || !cleanupStarted.compareAndSet(false,true)) return;
            lifecycle.releasingResources();
            Thread cleanup=new Thread(() -> {
                long t0=SystemClock.elapsedRealtime();
                try {
                    try { closeUiAfterExecution(bridge); }
                    catch(Throwable error) {
                        cleanupFailed = true;
                        android.util.Log.w("Node24Service", "UI cleanup failed id="+id, error);
                    }
                    try { bridge.close(); }
                    catch(Throwable error) {
                        cleanupFailed = true;
                        android.util.Log.w("Node24Service", "bridge cleanup failed id="+id, error);
                    }
                } finally {
                    cleanupFailed |= bridge.requiresProcessRecycle();
                    cleanupComplete = true;
                    releaseSlotWhenComplete();
                    android.util.Log.i("Node24Service","cleanup done id="+id
                            +" elapsed="+(SystemClock.elapsedRealtime()-t0)+"ms");
                }
            }, "node24-cleanup");
            cleanup.setDaemon(true);
            cleanupThread=cleanup;
            cleanup.start();
            startRetirementDeadline();
        }

        private void startRetirementDeadline() {
            if (!retirementWatchStarted.compareAndSet(false, true)) return;
            Thread deadline = new Thread(() -> {
                boolean retired;
                try { retired = retirementDone.await(CLEANUP_DEADLINE_MS, java.util.concurrent.TimeUnit.MILLISECONDS); }
                catch (InterruptedException ignored) { return; }
                if (!retired && active.get() == this) {
                    android.util.Log.e("Node24Service", "cleanup deadline; recycle unsafe slot id="+id);
                    haltUnfinished("界面或运行资源清理超时");
                }
            }, "node24-cleanup-deadline");
            deadline.setDaemon(true);
            deadline.start();
        }

        private void releaseSlotWhenComplete() {
            if (!runComplete || !cleanupComplete) return;
            if (cleanupFailed) {
                if (!retirementScheduled.compareAndSet(false, true)) return;
                Thread retire = new Thread(() -> {
                    try { Thread.sleep(350L); }
                    catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
                    if (active.get() == this) {
                        haltUnfinished("界面或运行资源清理失败");
                    }
                }, "node24-unsafe-slot-retirement");
                retire.setDaemon(true);
                retire.start();
                return;
            }
            if(!retirementClaimed.compareAndSet(false,true)) return;
            lifecycle.released();
            PROCESS_SLOT.release(lease);
            retirementDone.countDown();
            if (active.compareAndSet(this, null)) {
                broadcastState(cancelled ? "cancelled" : "finished", this);
                mainHandler.post(Node24Service.this::drainPending);
            }
        }
        void awaitCleanup(long millis) {
            Thread cleanup=cleanupThread;
            if(cleanup==null) return;
            try { cleanup.join(millis); }
            catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        }
        void postEvent(Bundle data) {
            Node24HostBridge bridge=host;
            if(bridge==null || data==null) return;
            try {
                String payload=data.getString("payload");
                JSONObject json=payload==null||payload.isEmpty()?null:new JSONObject(payload);
                bridge.enqueueEvent(data.getString("type"),json);
            } catch(Throwable error) { android.util.Log.w("Node24Service","Invalid host event",error); }
        }
        void reply(JSONObject result) {
            if (!replied.compareAndSet(false,true)) return;
            try {
                result.put("id",id).put("engine","NODE24_SOURCE");
                try {
                    sendResult(reply,NodeResultPayload.encode(result));
                } catch (TransactionTooLargeException rejected) {
                    // Retry the response only. Never run the job twice.
                    sendResult(reply,NodeResultPayload.compact(result));
                }
            } catch(Exception error) { android.util.Log.w("Node24Service","Client disconnected",error); }
        }
        /**
         * task-168：把 OutputCapture 的一行实时送给主进程。seq 与该行在最终 logs 数组中的下标一致，
         * 客户端因此可以只回填没有实时投递的行。发送量有界；一旦超限/失败/取消就永久停止实时流，
         * 剩余内容仍由 RESULT.logs 兜底，不会无界刷 Binder。
         */
        void sendLog(String line) {
            if(line==null || line.isEmpty() || reply==null) return;
            synchronized(logLock) {
                if(logStreamStopped) return;
                if(cancelled) { logStreamStopped=true; return; }
                int size=line.getBytes(StandardCharsets.UTF_8).length;
                if(logLines>=LIVE_LOG_MAX_LINES || size>LIVE_LOG_BUDGET_BYTES-logBytes) {
                    logStreamStopped=true; return;
                }
                int seq=logSeq;
                try {
                    Message message=Message.obtain(null,LOG);
                    Bundle data=new Bundle();
                    data.putString("id",id);
                    data.putString("line",line);
                    data.putInt("seq",seq);
                    message.setData(data);
                    reply.send(message);
                    logSeq++;logBytes+=size;logLines++;deliveredLogs++;
                } catch(Throwable error) {
                    logStreamStopped=true;
                    android.util.Log.w("Node24Service","live log send failed id="+id,error);
                }
            }
        }
        int deliveredLogs() { synchronized(logLock) { return deliveredLogs; } }
        @Override public void run() {
            lifecycle.running();
            long start=SystemClock.elapsedRealtime();JSONObject result=new JSONObject();
            // task-65：stage 记录当前步骤；外层 catch 打 Log.e，任何一步异常都能定位。
            String stage="job-start";
            long nativeTimeout=nativeTimeoutMillis();
            Node24HostBridge bridge=null;
            android.util.Log.i("Node24Service","job start build=task65-safe id="+id
                    +" holdMillis="+holdMillis+" uiScript="+uiScript
                    +" nativeTimeoutMillis="+nativeTimeout+" scriptLen="+source.length());
            try {
                Message started=Message.obtain(null,JOB_STARTED);
                Bundle identity=started.getData();
                identity.putString("id",id);
                identity.putString("process",actualProcessName());
                identity.putInt("pid",android.os.Process.myPid());
                reply.send(started);
                stage="runtime-load";
                File runtime=Node24Libraries.load(Node24Service.this);
                // task-58：注入 node24/prelude.js（+ 可选 node24/ui.js），并给 Node 提供 Java 反射宿主桥。
                stage="prelude-wrap";
                String prepared=Node24Prelude.wrap(Node24Service.this,source,filename,uiDisplay != null);
                stage="host-bridge";
                if (uiDisplay != null) uiDisplay.checkAvailable(Node24Service.this);
                bridge=new Node24HostBridge(Node24Service.this,
                        Node24Prelude.projectDir(filename), ownerEngineId, uiDisplay);
                android.util.Log.i("Node24Service","host bridge ready id="+id+" "+bridge.describeState());
                // task-164：清掉上一次运行残留的 floating overlay/Node UI。
                try { bridge.closeUiOverlay(); } catch(Throwable ignored) { }
                try (Node24Engine current=new Node24Engine(); OutputCapture output=new OutputCapture(this::sendLog)) {
                    UiLifecycleWatcher watcher=null;
                    try {
                        stage="execute";
                        if(ticket!=null) {
                            if(!uiScript || !NodeHostedCommands.valid(ticket)
                                    || !actualProcessName().matches(".*:node24_[123]") || cancelled)
                                throw new IllegalStateException("Node 托管需在指定 UI 进程池槽执行");
                            NodeHostedWindow.begin(ticket);
                            hosted=true;
                            hostedReply(null,null);
                        }
                        engine=current;host=bridge;
                        if (cancelled) {
                            bridge.cancelDisplayGestures();
                            bridge.beginCallbackShutdown();
                            current.cancel();
                        }
                        watcher=new UiLifecycleWatcher(id,bridge,this::cancel);
                        Node24Engine.Result value;
                        try {
                            watcher.start();
                            value=current.execute(prepared,filename,nativeTimeout,bridge);
                            executeReturned=true;
                            executionDone.countDown();
                            startRetirementDeadline();
                        } catch(Throwable executeError) {
                            executeReturned=true;
                            executionDone.countDown();
                            startRetirementDeadline();
                            android.util.Log.e("Node24Service","execute threw id="+id,executeError);
                            throw executeError;
                        } finally {
                            watcher.stop();
                        }
                        android.util.Log.i("Node24Service","execute returned id="+id+" exitCode="+value.exitCode
                                +" cancelled="+value.cancelled+" timedOut="+value.timedOut
                                +" uiCloseCancel="+watcher.cancelledByUiClose());
                        stage="post-execute";
                        bridge.beginCallbackShutdown();
                        // task-65：先无条件打一行，再逐项求值；每项都安全（bridge 内部已 try/catch）。
                        String bridgeState;
                        try { bridgeState=bridge.describeState(); }
                        catch(Throwable stateError) { bridgeState="state-ERR:"+stateError.getClass().getSimpleName(); }
                        try {
                            android.util.Log.i("Node24Service","post-execute id="+id+" "+bridgeState
                                    +" nativeTimeoutMillis="+nativeTimeout
                                    +" uiCloseCancel="+watcher.cancelledByUiClose());
                        } catch(Throwable logError) {
                            android.util.Log.e("Node24Service","post-execute log failed",logError);
                        }
                        // native 已返回 = JS 事件循环结束/被取消/超时；holdMillis 已经作为 native 寿命消耗，
                        // 不再做第二段 10 分钟 Java holdAlive。残留 UI 由下面的 finally 立即关闭。
                        stage="close-output";
                        output.close();
                        stage="collect-result";
                        // Job.cancel 可能发生在 native 返回之后（例如唤醒授权等待后 JS 正常退出），
                        // 以 Job 标记为准合并，避免把取消回报成 success。
                        boolean wasCancelled=cancelled||value.cancelled;
                        // task-194/195：process.exit() 语义收口。
                        // - prelude 显式记录了 exit 请求：exit(0) 强制成功/exitCode=0（即使 native
                        //   因关闭竞态返回 1）；非 0 保留失败并带 code；
                        // - 没有记录时退回 native 结果（exitCode==0 即成功，非 0 失败）。
                        int requestedExit = bridge == null ? -1 : bridge.exitRequestedCode();
                        boolean succeeded = !wasCancelled && !value.timedOut
                                && (requestedExit >= 0 ? requestedExit == 0 : value.exitCode == 0);
                        int effectiveExitCode = requestedExit >= 0 ? requestedExit : value.exitCode;
                        String state=wasCancelled?"CANCELLED":value.timedOut?"TIMEOUT":succeeded?"SUCCESS":"SCRIPT_ERROR";
                        String message=value.error;
                        String scriptError=bridge == null ? "" : bridge.scriptError();
                        if(!succeeded && !wasCancelled && !value.timedOut && !scriptError.isEmpty())
                            message=scriptError;
                        if(!succeeded && (message==null || message.isEmpty()))
                            message="Node 脚本异常退出，exitCode="+effectiveExitCode;
                        result.put("status",state).put("success",succeeded).put("exitCode",effectiveExitCode)
                            .put("cancelled",wasCancelled).put("timedOut",value.timedOut).put("message",message)
                            .put("exitRequested",requestedExit)
                            .put("logs",output.lines()).put("logsDelivered",deliveredLogs())
                            .put("engineVersion","Node 24.22.0").put("sourceName",filename)
                            .put("uid",android.os.Process.myUid()).put("pid",android.os.Process.myPid())
                            .put("process",actualProcessName()).put("runtimeDirectory",runtime.getPath())
                            .put("heldMillis",0L).put("nativeTimeoutMillis",nativeTimeout)
                            .put("uiCloseCancelled",watcher.cancelledByUiClose())
                            .put("prelude",Node24Prelude.describeAssets(Node24Service.this).toString())
                            .put("legacyNodeLoaded",Node24Libraries.maps().contains("/libv8.so"))
                            .put("legacyAutoJsApiAvailable",false).put("scopePolicy","isolated_per_evaluation");
                        // Deliver only after retirement: a result releases the client pool lease.
                    } finally {
                        if(hosted) {
                            hosted=false;
                            NodeHostedWindow.end(ticket);
                        }
                        // 先停轮询线程，再启动异步清理；最多等 600ms 保证 BACK 后 ≤1s 可重跑，
                        // 清理未完成的部分在后台继续（bridge 是旧任务实例，不影响新任务）。
                        if(watcher!=null) watcher.stop();
                        startCleanup(bridge);
                        awaitCleanup(600L);
                        engine=null;host=null;
                    }
                }
            } catch(Throwable error) {
                android.util.Log.e("Node24Service","job failed id="+id+" stage="+stage
                        +" scriptLen="+source.length(),error);
                try { result.put("status","ENGINE_ERROR").put("success",false)
                        .put("stage",stage).put("message",error.toString()); }
                catch(Exception ignored) {
                    // 真错误已在上一行用 Log.e 记录；这里只是「把错误写进 result API 载荷」失败，
                    // 取消状态本身由 Job.cancelled 驱动 ⇒ 可吞（Lead 2026-11-12 按 W1 审计结论加注）。
                }
            } finally {
                // 覆盖 runtime-load/Node24Engine 构造失败等未进入内层 finally 的路径。
                if(bridge!=null) startCleanup(bridge);
                engine=null;host=null;
                executionDone.countDown();
                if (bridge == null) cleanupComplete = true;
                runComplete = true;
                // The runtime result may be delivered early, but its slot cannot
                // host a new script until all old UI/native owners have released.
                releaseSlotWhenComplete();
            }
            try {
                if (!retirementDone.await(CLEANUP_DEADLINE_MS + 500L, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                    haltUnfinished("等待运行资源释放超时");
                    return;
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                haltUnfinished("等待运行资源释放时被中断");
                return;
            }
            // 取消竞态兜底：Job.cancel 可能发生在结果收集或 finally 清理期间；最终回复前
            // 统一以 Job.cancelled 为准，取消绝不回报 success。
            if(cancelled) {
                try { result.put("status","CANCELLED").put("success",false).put("cancelled",true); }
                catch(Exception ignored) {
                    // 同上：只影响返回载荷字段，取消状态由 Job.cancelled 驱动 ⇒ 可吞。
                }
            }
            try {result.put("elapsedMillis",SystemClock.elapsedRealtime()-start);}catch(Exception ignored){
                // 只是补一个统计字段失败，不影响结果正确性 ⇒ 可吞（同上）。
            }
            reply(result);
            finishAndHaltIfCancelled();
        }
    }

    /**
     * 独立 daemon 线程观察 UI 生命周期（不占主线程/Binder 线程）。
     *
     * <p>只有「曾经看到过 Node UI」的任务才进入关闭判定：Back / ui.close / Activity finish 后，
     * closeRequested 或 UI 从有到无会给 JS 一个短清理窗口（destroy 回调 → stopRunning）。
     * 若 JS 忙循环无法轮询 destroy，则在窗口结束后 cancel native 执行，避免等 native timeout。
     * headless keepRunning、启动阶段、无 UI 脚本不会因为一直没有 UI 而被取消。
     */
    private static final class UiLifecycleWatcher implements Runnable {
        private final String id;
        private final Node24HostBridge bridge;
        private final Runnable requestStop;
        private final Thread thread;
        private volatile boolean running=true;
        private volatile boolean cancelledByUiClose;
        private boolean sawUi;
        private boolean closed;
        private long closedAt;
        private long missingSince;

        UiLifecycleWatcher(String id,Node24HostBridge bridge,Runnable requestStop) {
            this.id=id;this.bridge=bridge;this.requestStop=requestStop;
            thread=new Thread(this,"node24-ui-lifecycle");thread.setDaemon(true);
        }
        void start() { thread.start(); }
        /** 幂等停止；先禁止 cancel，再打断/join，保证 engine 不会被 close 后调用。 */
        void stop() {
            synchronized(this) { running=false; }
            thread.interrupt();
            if(Thread.currentThread()==thread) return;
            try { thread.join(1_500L); }
            catch(InterruptedException interrupted) { Thread.currentThread().interrupt(); }
        }
        boolean cancelledByUiClose() { return cancelledByUiClose; }
        @Override public void run() {
            while(running) {
                boolean activity=false,overlay=false;
                try { activity=bridge.hasNodeUiActivity(); } catch(Throwable ignored) { }
                try { overlay=bridge.hasUiOverlay(); } catch(Throwable ignored) { }
                long now=SystemClock.elapsedRealtime();
                if(activity || overlay) {
                    if(!sawUi) {
                        sawUi=true;
                        android.util.Log.i("Node24Service","ui lifecycle open id="+id
                                +" activity="+activity+" overlay="+overlay);
                    } else if(closed) {
                        android.util.Log.i("Node24Service","ui lifecycle reopened id="+id
                                +", defer close cancel");
                    }
                    closed=false;closedAt=0L;missingSince=0L;
                } else if(sawUi) {
                    boolean closeRequested=false;
                    try { closeRequested=bridge.isUiOverlayClosed(); } catch(Throwable ignored) { }
                    if(closeRequested) {
                        if(!closed) {
                            closed=true;closedAt=now;
                            android.util.Log.i("Node24Service","ui lifecycle close requested id="+id
                                    +" graceMillis="+UI_CLOSE_GRACE_MS);
                        }
                    } else {
                        boolean recentUi=false;
                        try { recentUi=bridge.hasRecentUiRequest(UI_REPLACEMENT_WINDOW_MS); }
                        catch(Throwable ignored) { }
                        if(recentUi) {
                            // 正在 show/替换 Activity：界面短暂空窗不能当作关闭。
                            missingSince=0L;
                        } else {
                            if(missingSince==0L) missingSince=now;
                            if(!closed && now-missingSince>=UI_CLOSE_FALLBACK_MS) {
                                closed=true;closedAt=now;
                                android.util.Log.i("Node24Service","ui lifecycle missing id="+id
                                        +" fallbackMillis="+UI_CLOSE_FALLBACK_MS);
                            }
                        }
                    }
                    if(closed && now-closedAt>=UI_CLOSE_GRACE_MS) {
                        synchronized(this) {
                            if(!running) return;
                            cancelledByUiClose=true;
                            android.util.Log.i("Node24Service","ui lifecycle grace expired id="+id
                                    +", cancel native execute");
                            // 与 Job.cancel 相同：先唤醒可能仍在等待投屏授权弹窗的宿主线程，
                            // 否则 UI 已关闭时 job 仍要空等到 55s 授权超时。
                            bridge.cancelPendingProjection();
                            try { requestStop.run(); }
                            catch(Throwable error) {
                                android.util.Log.w("Node24Service","ui lifecycle cancel failed id="+id,error);
                            }
                        }
                        return;
                    }
                }
                try { Thread.sleep(UI_WATCH_INTERVAL_MS); }
                catch(InterruptedException interrupted) {
                    if(!running) return;
                }
            }
        }
    }

    /** Capture C/Node stdout+stderr in this dedicated process, with a bounded buffer. */
    static final class OutputCapture implements AutoCloseable {
        /** 每读到一行（EOF 时的尾行也算）回调一次；用简单接口保持最小 SDK 兼容。 */
        interface LineSink { void onLine(String line); }
        private final FileDescriptor originalOut,originalErr;
        private final ParcelFileDescriptor[] pipe;
        private final ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        private final ByteArrayOutputStream lineBuffer=new ByteArrayOutputStream();
        private final LineSink liveSink;
        private final Thread reader;private boolean closed;
        OutputCapture() throws Exception { this(null); }
        OutputCapture(LineSink liveSink) throws Exception {
            this.liveSink=liveSink;
            originalOut=Os.dup(FileDescriptor.out);originalErr=Os.dup(FileDescriptor.err);
            pipe=ParcelFileDescriptor.createPipe();
            reader=new Thread(()->{
                try(InputStream input=new ParcelFileDescriptor.AutoCloseInputStream(pipe[0])) {
                    byte[] buffer=new byte[4096];int size;
                    while((size=input.read(buffer))!=-1) {
                        synchronized(bytes) {
                            int keep=Math.min(size,65536-bytes.size());if(keep>0)bytes.write(buffer,0,keep);
                        }
                        // follow-up(task-155)：console.log 在 UI 脚本运行期间也要可观测。
                        // task-168：每行同时经 LineSink 实时送回主进程；logcat 仍保留用于诊断。
                        for (int i = 0; i < size; i++) {
                            byte b = buffer[i];
                            if (b == '\n') {
                                flushConsoleLine();
                            } else if (b != '\r') {
                                synchronized (lineBuffer) {
                                    if (lineBuffer.size() < 8192) lineBuffer.write(b);
                                }
                            }
                        }
                    }
                }catch(IOException ignored){} finally { flushConsoleLine(); }
            },"node24-output");reader.setDaemon(true);reader.start();
            try { Os.dup2(pipe[1].getFileDescriptor(),1);Os.dup2(pipe[1].getFileDescriptor(),2); }
            catch(Exception error) { close();throw error; }
            pipe[1].close();
        }
        @Override public synchronized void close() throws Exception {
            if(closed)return;closed=true;
            try { Os.dup2(originalOut,1);Os.dup2(originalErr,2); }
            finally { Os.close(originalOut);Os.close(originalErr);pipe[1].close(); }
            reader.join(2000);
            if(reader.isAlive()) { pipe[0].close();throw new IOException("Node output reader did not finish"); }
        }
        private void flushConsoleLine() {
            String line;
            synchronized (lineBuffer) {
                if (lineBuffer.size() == 0) return;
                line = new String(lineBuffer.toByteArray(), StandardCharsets.UTF_8);
                lineBuffer.reset();
            }
            if (line.isEmpty()) return;
            try { android.util.Log.i("Node24Console", line); } catch (Throwable ignored) { }
            com.stardust.autojs.engine.node24.NodeUiLocalSession.onConsoleLine(line);
            LineSink sink=liveSink;
            if(sink!=null) try { sink.onLine(line); }
            catch(Throwable error) { android.util.Log.w("Node24Service","live log sink failed",error); }
        }

        JSONArray lines() { synchronized(bytes) {
            JSONArray lines=new JSONArray();String value=new String(bytes.toByteArray(),StandardCharsets.UTF_8);
            for(String line:value.split("\\r?\\n"))if(!line.isEmpty())lines.put(line);return lines;
        } }
    }
}
