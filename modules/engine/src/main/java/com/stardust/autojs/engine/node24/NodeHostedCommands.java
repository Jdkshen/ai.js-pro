package com.stardust.autojs.engine.node24;

import android.os.Looper;

import androidx.annotation.Keep;

import org.json.JSONObject;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** :script routing for explicit Node ViewHost sessions. UI objects stay in the owning pool slot. */
@Keep
public final class NodeHostedCommands {
    public static final String TICKET = "aijs_viewhost_ticket";
    public static final int MAX_CHARS = 196608; // Messenger strings are UTF-16; leave space for the envelope.
    public static final long MAX_TIMEOUT_MS = 30000;
    private static final Pattern UUID = Pattern.compile(
            "(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    private static final Map<String, Route> routes = new HashMap<>();

    private NodeHostedCommands() {}

    public interface Channel {
        String hostedCommand(String id, String ticket, String json, long timeoutMs) throws Exception;
    }

    public static boolean valid(String ticket) {
        return ticket != null && UUID.matcher(ticket).matches();
    }

    /** A malformed or partial request must not accidentally run as an ordinary foreground UI. */
    public static String requested(Object marker, Object ticket, boolean ui, boolean pooled) {
        if (marker == null && ticket == null) return null;
        if (!"1".equals(marker) || !(ticket instanceof String) || !valid((String) ticket))
            throw new IllegalArgumentException("Node 托管需要有效的启动凭据");
        if (!ui || !pooled) throw new IllegalArgumentException("Node 托管仅支持进程池内的 UI 脚本");
        return (String) ticket;
    }

    public static final class Route implements AutoCloseable {
        final String ticket, id;
        final Channel client;
        boolean ready;

        private Route(String ticket, String id, Channel client) {
            this.ticket = ticket;
            this.id = id;
            this.client = client;
        }

        @Override public void close() {
            synchronized (routes) {
                if (routes.remove(ticket, this)) routes.notifyAll();
            }
        }
    }

    public static Route bind(String ticket, String id, Channel client) {
        if (!valid(ticket) || id == null || id.isEmpty() || client == null)
            throw new IllegalArgumentException("无效的 Node 托管路由");
        synchronized (routes) {
            if (routes.containsKey(ticket)) throw new IllegalStateException("Node 托管凭据已使用");
            Route route = new Route(ticket, id, client);
            routes.put(ticket, route);
            routes.notifyAll();
            return route;
        }
    }

    /** Only the owning service may acknowledge begin(). Never select the last active Node engine. */
    public static void ready(String ticket, String id, Channel client) {
        synchronized (routes) {
            Route route = routes.get(ticket);
            if (route != null && route.id.equals(id) && route.client == client) {
                route.ready = true;
                routes.notifyAll();
            }
        }
    }

    public static boolean alive(String ticket) {
        synchronized (routes) {
            Route route = routes.get(ticket);
            return route != null && route.ready;
        }
    }

    public static String call(String ticket, String requestJson, long timeoutMs) {
        if (Looper.myLooper() == Looper.getMainLooper())
            return error("VIEWHOST_THREAD", "请在后台线程调用 Node 托管命令", false);
        return callWorker(ticket, requestJson, timeoutMs);
    }

    static String callWorker(String ticket, String json, long timeoutMs) {
        if (!valid(ticket)) return error("VIEWHOST_TICKET", "Node 托管凭据无效", false);
        if (json == null || json.isEmpty() || json.length() > MAX_CHARS)
            return error("VIEWHOST_REQUEST_SIZE", "Node 托管请求为空或过大", false);
        long budget = Math.max(0, Math.min(timeoutMs, MAX_TIMEOUT_MS));
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budget);
        Route route = null;
        boolean sent = false;
        try {
            synchronized (routes) {
                while (true) {
                    Route current = routes.get(ticket);
                    if (route != null && current != route) return ended();
                    route = current;
                    if (route != null && route.ready) break;
                    long left = deadline - System.nanoTime();
                    if (left <= 0) return timeout(false);
                    TimeUnit.NANOSECONDS.timedWait(routes, left);
                }
            }
            long left = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (left <= 0) return timeout(false);
            sent = true;
            String result = route.client.hostedCommand(route.id, ticket, json, left);
            if (result == null || result.length() > MAX_CHARS)
                return error("VIEWHOST_RESPONSE_SIZE", "Node 托管响应为空或过大", true);
            return result;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return error("VIEWHOST_INTERRUPTED", "Node 托管等待已中断", sent);
        } catch (Exception failed) {
            return error("VIEWHOST_DISCONNECTED", "Node 托管通道已断开", sent);
        }
    }

    public static String ended() {
        return error("VIEWHOST_NODE_ENDED", "Node 托管任务已结束", false);
    }

    public static String timeout(boolean sent) {
        return error("VIEWHOST_TIMEOUT", sent ? "等待 Node 托管命令超时" : "等待 Node 托管启动超时", sent);
    }

    public static String error(String code, String message, boolean unknown) {
        try {
            return new JSONObject().put("ok", false).put("unknownOutcome", unknown)
                    .put("error", new JSONObject().put("code", code).put("message", message)).toString();
        } catch (Exception invalid) {
            throw new IllegalStateException(invalid);
        }
    }
}
