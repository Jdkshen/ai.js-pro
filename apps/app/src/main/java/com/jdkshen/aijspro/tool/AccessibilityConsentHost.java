package com.jdkshen.aijspro.tool;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;

import com.stardust.autojs.core.accessibility.AccessibilityRequest;
import com.stardust.autojs.runtime.exception.ScriptException;
import com.stardust.autojs.runtime.exception.ScriptInterruptedException;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Explicit requests only. A connection or status change never triggers this host. */
public final class AccessibilityConsentHost implements AccessibilityRequest.Host {
    static final int REFUSED = 1, ALLOW = 2, SETTINGS = 3, BUSY = 4, UNAVAILABLE = 5;
    static final String CHANNEL = "accessibility_request";

    /** Native UI entry points must not wait on the looper or replay a stale capture. */
    public static AccessibilityRequest.Session forTool(Context context, String label, Runnable ready, Runnable failed) {
        Context app = context.getApplicationContext();
        AccessibilityRequest.Session session = new AccessibilityRequest.Session();
        android.os.Handler main = new android.os.Handler(Looper.getMainLooper());
        new Thread(() -> {
            try {
                if (!session.requestIfNeeded(app, label, 60000L))
                    throw new ScriptException("请在系统设置开启无障碍");
                main.post(() -> {
                    if (!session.isCancelled()) ready.run();
                });
            } catch (RuntimeException error) {
                main.post(() -> {
                    if (session.isCancelled()) return;
                    android.widget.Toast.makeText(app, error.getMessage(), android.widget.Toast.LENGTH_SHORT).show();
                    failed.run();
                });
            }
        }, "accessibility-tool-request").start();
        return session;
    }

    @Override public boolean ready(Context context) {
        return AccessibilityServiceTool.isConnected(context);
    }

    @Override public boolean onMainThread() {
        return Looper.myLooper() == Looper.getMainLooper();
    }

    @Override public void request(Context context, String label, long timeoutMs, AccessibilityRequest.Session session) {
        long deadline = SystemClock.elapsedRealtime() + timeoutMs;
        if (AccessibilityServiceTool.isAccessibilityServiceEnabled(context)) {
            // A service already selected by the user may still be binding after startup.
            waitUntilConnected(context, session, Math.min(deadline, SystemClock.elapsedRealtime() + 4000L));
            return;
        }
        CountDownLatch answered = new CountDownLatch(1);
        AtomicInteger answer = new AtomicInteger();
        IAccessibilityConsent.Stub callback = new IAccessibilityConsent.Stub() {
            @Override public boolean pending() {
                return answer.get() == 0 && !session.isCancelled() && SystemClock.elapsedRealtime() < deadline;
            }
            @Override public void respond(int result) {
                if (pending() && answer.compareAndSet(0, result)) answered.countDown();
            }
        };
        Bundle extras = new Bundle();
        extras.putBinder(CHANNEL, callback);
        Intent prompt = new Intent(context, AccessibilityConsentActivity.class)
                .putExtras(extras).putExtra("source", label)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                        | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
        try {
            session.checkActive();
            try {
                context.startActivity(prompt);
            } catch (RuntimeException failure) {
                throw new ScriptException("无法显示无障碍确认，请在 AI.js Pro 侧栏开启", failure);
            }
            while (true) {
                session.checkActive();
                long left = deadline - SystemClock.elapsedRealtime();
                if (left <= 0) throw new ScriptException("无障碍确认超时，请在侧栏开启后重试");
                if (answered.await(Math.min(100L, left), TimeUnit.MILLISECONDS)) break;
            }
            session.checkActive();
            long left = deadline - SystemClock.elapsedRealtime();
            if (left <= 0) throw new ScriptException("无障碍确认已超时");
            switch (answer.get()) {
                case ALLOW:
                    // No root, pairing, silent grant or new permission request. The decision is one-shot.
                    if (!AccessibilityServiceTool.isAccessibilityServiceEnabled(context)
                            && !AccessibilityServiceTool.enableAfterConfirmation(context, left,
                                    () -> !session.isCancelled() && !Thread.currentThread().isInterrupted()
                                            && SystemClock.elapsedRealtime() < deadline)) {
                        session.checkActive();
                        throw new ScriptException("无障碍未连接，请在系统设置中确认。"
                                + AccessibilityServiceTool.getFastEnableError());
                    }
                    break;
                case SETTINGS:
                    if (!AccessibilityServiceTool.isAccessibilityServiceEnabled(context)) {
                        throw new ScriptException("系统设置中未开启 AI.js Pro 无障碍服务");
                    }
                    break;
                case BUSY:
                    throw new ScriptException("已有其他无障碍请求等待确认，请稍后重试");
                case UNAVAILABLE:
                    throw new ScriptException("无法打开系统无障碍设置，请从侧栏手动开启");
                default:
                    throw new ScriptException("已取消无障碍申请，本次运行不会再次申请");
            }
            waitUntilConnected(context, session, Math.min(deadline, SystemClock.elapsedRealtime() + 4000L));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ScriptInterruptedException(ex);
        } finally {
            answer.compareAndSet(0, REFUSED);
        }
    }

    private void waitUntilConnected(Context context, AccessibilityRequest.Session session, long until) {
        while (SystemClock.elapsedRealtime() < until) {
            session.checkActive();
            if (ready(context)) return;
            try {
                Thread.sleep(80L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new ScriptInterruptedException(ex);
            }
        }
        throw new ScriptException("无障碍服务尚未连接，请在侧栏检查后重试");
    }
}
