package com.stardust.autojs.core.accessibility;

import android.content.Context;

import com.stardust.autojs.runtime.exception.ScriptException;
import com.stardust.autojs.runtime.exception.ScriptInterruptedException;

import java.util.concurrent.TimeUnit;

/** Per-execution foreground consent. Only the full application installs a host. */
public final class AccessibilityRequest {
    private AccessibilityRequest() {}

    public interface Host {
        boolean ready(Context context);
        boolean onMainThread();
        void request(Context context, String label, long timeoutMs, Session session);
    }

    private static volatile Host installed;

    public static void install(Host host) {
        installed = host;
    }

    public static final class Session {
        private volatile boolean cancelled;
        private boolean pending;
        private boolean previouslyConfirmed;
        private String failure;

        public boolean isCancelled() {
            return cancelled;
        }

        public void cancel() {
            synchronized (this) {
                cancelled = true;
                notifyAll();
            }
        }

        public void checkActive() {
            if (cancelled || Thread.currentThread().isInterrupted()) throw new ScriptInterruptedException();
        }

        /** False is reserved for standalone runtimes without a host. Never swallow a refusal. */
        public boolean requestIfNeeded(Context context, String label, long timeoutMs) {
            Host host = installed;
            if (host == null) return false;
            checkActive();
            if (host.ready(context)) return true;
            if (host.onMainThread()) {
                throw new ScriptException("界面线程无法等待无障碍授权，请先在侧栏开启后重试");
            }
            long budget = timeoutMs <= 0 ? 60000L : Math.min(60000L, timeoutMs);
            long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budget);
            synchronized (this) {
                while (pending) {
                    checkActive();
                    long remaining = until - System.nanoTime();
                    if (remaining <= 0) throw new ScriptException("等待无障碍确认超时");
                    try {
                        TimeUnit.NANOSECONDS.timedWait(this, remaining);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new ScriptInterruptedException(e);
                    }
                }
                checkActive();
                if (failure != null) throw new ScriptException(failure);
                pending = true;
            }
            String error = null;
            try {
                if (!host.ready(context)) {
                    if (previouslyConfirmed) throw new ScriptException("无障碍服务已关闭，请在侧栏重新开启");
                    long left = TimeUnit.NANOSECONDS.toMillis(until - System.nanoTime());
                    if (left <= 0) throw new ScriptException("等待无障碍确认超时");
                    host.request(context, label, left, this);
                    checkActive();
                    if (System.nanoTime() - until >= 0) throw new ScriptException("等待无障碍确认超时");
                    if (!host.ready(context)) throw new ScriptException("无障碍服务尚未连接，请在侧栏确认");
                    previouslyConfirmed = true;
                }
                return true;
            } catch (ScriptInterruptedException ex) {
                throw ex;
            } catch (RuntimeException ex) {
                error = ex.getMessage() == null ? "无障碍申请失败" : ex.getMessage();
                throw ex;
            } finally {
                synchronized (this) {
                    failure = error;
                    pending = false;
                    notifyAll();
                }
            }
        }
    }
}
