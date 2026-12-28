// SPDX-License-Identifier: MIT
package org.autojs.source.engine.android;

import static android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_ACCESSIBILITY_BUTTON;
import static android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_ACCESSIBILITY_SHORTCUT;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.provider.Settings;
import android.util.Log;

import com.stardust.autojs.execution.ScriptUiDisplay;
import com.stardust.autojs.core.accessibility.AccessibilityRequest;
import com.stardust.autojs.core.accessibility.VirtualDisplayGestures;
import com.stardust.autojs.runtime.api.remote.RemoteAutomationBridge;
import com.stardust.autojs.runtime.exception.ScriptException;
import com.stardust.autojs.runtime.exception.ScriptInterruptedException;
import com.stardust.autojs.runtime.api.remote.RemoteUiSelector;
import com.stardust.automator.NodeActionArguments;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * {@code kind:"automation"} 的 Java 宿主实现。
 *
 * <p>引擎模块不能反向依赖 app 模块，所以这里用反射拿 app 侧的
 * {@code com.jdkshen.aijspro.flutterpoc.scriptproc.AutomationHostClient}，它实现
 * {@link RemoteAutomationBridge.Backend} 并绑定主进程常驻的
 * {@code AutomationHostService}。本类<b>不会</b>调用 {@code RemoteAutomationBridge.install}：
 * 该全局安装只属于 {@code :script} 进程，在 :node24 安装会污染现有脚本进程的自动化路由。
 *
 * <p>每个 Node 任务一个实例，任务结束由 {@link #close()} 解绑；不缓存主进程授权，不伪造成功。
 * 仅主屏上需要无障碍的操作可发起本次任务的授权请求，状态查询不会触发弹窗。
 */
public final class Node24AutomationBridge implements AutoCloseable {

    private static final String TAG = "Node24Automation";
    private static final String CLIENT_CLASS =
            "com.jdkshen.aijspro.flutterpoc.scriptproc.AutomationHostClient";
    private static final String SERVICE_NOT_ENABLED_MESSAGE =
            "无障碍服务未开启，请在系统设置中开启 AI.js Pro 的无障碍服务";
    private static final String SERVICE_NOT_RUNNING_MESSAGE =
            "无障碍服务已开启但未运行，请回到 AI.js Pro 重新打开后再试";
    private static final int MAX_GESTURE_STROKES = 10;
    private static final int MAX_GESTURE_POINTS = 1000;
    private static final long MAX_GESTURE_OFFSET_MS = 60_000L;
    /** 单个 selector JSON 的字符上限（与 Binder/主进程节点协议保持余量）。 */
    private static final int MAX_SELECTOR_CHARS = 32_768;
    /**
     * getNodeInfo/动作接口的匹配序号上限（Node 线协议冻结值 0..255）。
     *
     * <p>R07 复核（2026-10-31）：宿主 {@code AutomationHostBackend} 的 findNodes 单次最多
     * {@code MAX_FIND_RESULTS=500} 项，{@code normalizeIndex} 只夹到遍历上限 4999，所以宿主本身
     * 能处理更大的序号；但 Node 侧请求契约一直冻结在 255（同级的
     * {@code Node24SelectorBridgeTest} 把 256/300 判为非法并断言后端不被调用），本轮不放开，
     * 避免与既有契约和同级测试冲突。
     *
     * <p>定位大树里的节点不要靠加大位置序号：插入/删除/列表复用后同一个序号会指向别的节点。
     * 请使用 path + 身份选择器（{@link com.stardust.autojs.runtime.api.remote.RemoteUiObject}
     * 的 token/generation，Node 侧 Node/NodeView 的 token/generation/isStale）。
     */
    private static final int MAX_NODE_INDEX = 255;
    /** selector.index 过滤的是 indexInParent，范围与主进程遍历上限一致。 */
    private static final int MAX_SELECTOR_INDEX = 8191;
    /** selector.depth / selector.path 长度上限。 */
    private static final int MAX_SELECTOR_DEPTH = 63;
    /** bounds 坐标允许屏幕外负值，但绝对值必须有界，避免意外超大坐标。 */
    private static final long MAX_BOUNDS_ABS = 10_000_000L;
    private static final String SUPPORTED_SELECTOR_KEYS =
            "id/text/textContains/textStartsWith/textMatches/desc/descContains/className/"
                    + "packageName/clickable/enabled/scrollable/depth/index/path/bounds";
    /** setTextNode 文本上限：JS 字符数 32Ki，UTF-8 编码 64KiB；超限明确报错，不截断。 */
    private static final int MAX_SET_TEXT_CHARS = 32_768;
    private static final int MAX_SET_TEXT_UTF8_BYTES = 64 * 1024;
    /** matchTextPatternBatch 的 pattern/批次上限；批次是纯计算，不经过 Binder/节点树。 */
    private static final int MAX_BATCH_PATTERN_CHARS = 32_768;
    private static final int MAX_BATCH_TEXTS = 256;
    private static final int MAX_BATCH_TEXT_CHARS = 64 * 1024;

    private final Context mContext;
    private final Node24Images mImages;
    private final ScriptUiDisplay mDisplay;
    private final GestureWaiter mGestureWaiter = new GestureWaiter();
    private static final long ACCESSIBILITY_TIMEOUT_MS = 60_000L;
    private final AccessibilityRequest.Session mAccessibilitySession = new AccessibilityRequest.Session();

    // handle() holds the bridge monitor during synchronous JNI calls. Cancellation must
    // never acquire that monitor, nor interrupt a pooled thread after it left this job.
    static final class GestureWaiter {
        private Thread waiting;
        private boolean stopped;

        synchronized void enter() {
            if (stopped) throw new IllegalStateException("VD_GESTURE_CANCELLED");
            if (waiting != null) throw new IllegalStateException("VD_INPUT_BUSY");
            waiting = Thread.currentThread();
        }

        synchronized void leave() { waiting = null; }

        synchronized void stop() {
            stopped = true;
            if (waiting != null) waiting.interrupt();
        }
    }

    void cancelDisplayGestures() { mGestureWaiter.stop(); }

    // A request can be waiting in synchronized handle(). Never take its monitor to cancel.
    void cancelAccessibilityRequest() {
        mAccessibilitySession.cancel();
    }

    private void checkCancellation() {
        if (mAccessibilitySession.isCancelled() || mClosed) {
            throw new IllegalStateException("本次 Node 任务的自动化资源已释放");
        }
    }

    private RemoteAutomationBridge.Backend mBackend;
    private Object mClient;
    private boolean mClosed;
    private boolean mBackendFailureLogged;

    public Node24AutomationBridge(Context context, Node24Images images) {
        this(context, images, null);
    }

    Node24AutomationBridge(Context context, Node24Images images, ScriptUiDisplay display) {
        mDisplay = display;
        mContext = context.getApplicationContext();
        mImages = images;
    }

    // ------------------------------------------------------------------
    // kind:"automation" 入口
    // ------------------------------------------------------------------

    /** 返回宿主统一 envelope。 */
    public JSONObject handle(JSONObject request) {
        String action = request.optString("action", "");
        long received = "captureIndependent".equals(action) || request.optBoolean("trace")
                ? android.os.SystemClock.elapsedRealtimeNanos() : 0L;
        return handleSerialized(request, received);
    }

    private synchronized JSONObject handleSerialized(JSONObject request, long received) {
        try {
            String action = request.optString("action", "");
            switch (action) {
                case "status":
                    return status();
                case "openSettings":
                    if (mDisplay != null) throw unsupported(action);
                    checkCancellation();
                    // Only enableService marks this request. Plain openSettings always opens Settings.
                    if (Boolean.TRUE.equals(request.opt("requestIfNeeded"))) {
                        long timeout = requireRange(request.opt("timeoutMs"), 1, Integer.MAX_VALUE, "timeoutMs");
                        if (requestAccessibility(timeout)) return ok("ready");
                    }
                    openAccessibilitySettings();
                    return ok(Boolean.TRUE);
                case "click":
                    return ok(click(request));
                case "longClick":
                    return ok(longClick(request));
                case "press":
                    return ok(press(request));
                case "swipe":
                    return ok(swipe(request));
                case "gesture":
                    return ok(gesture(request));
                case "back":
                    return ok(mDisplay == null ? requireReady().back() : mDisplay.key(mContext, "back"));
                case "home":
                    return ok(mDisplay == null ? requireReady().home() : mDisplay.key(mContext, "home"));
                case "recents":
                    return ok(requireReady().recents());
                case "notifications":
                    return ok(requireReady().notifications());
                case "performGlobalAction": {
                    Object raw = request.opt("actionId");
                    if (!(raw instanceof Number) || ((Number) raw).intValue() <= 0
                            || ((Number) raw).doubleValue() != ((Number) raw).intValue()) {
                        throw new IllegalArgumentException("actionId 必须是正整数");
                    }
                    int id = ((Number) raw).intValue();
                    if (mDisplay != null) {
                        if (id == 1 || id == 2) return ok(mDisplay.key(mContext, id == 1 ? "back" : "home"));
                        throw unsupported(action);
                    }
                    int api = android.os.Build.VERSION.SDK_INT;
                    if ((id == 7 && api < 24) || ((id == 8 || id == 9) && api < 28)
                            || (id >= 10 && id <= 15 && api < 31)) {
                        throw new UnsupportedOperationException("当前 Android 版本不支持全局动作 " + id);
                    }
                    if (id == GLOBAL_ACTION_ACCESSIBILITY_BUTTON || id == GLOBAL_ACTION_ACCESSIBILITY_SHORTCUT) {
                        return ok(performAccessibilityShortcut(id,
                                key -> Settings.Secure.getString(mContext.getContentResolver(), key)));
                    }
                    boolean accepted = requireReady().performGlobalAction(id);
                    return ok(accepted || (id == 7 &&
                            com.stardust.autojs.runtime.api.AdbSplitScreen.toggle()));
                }
                case "currentPackage":
                    if (mDisplay == null) throw new IllegalStateException("No virtual display");
                    return ok(mDisplay.foreground(mContext, false));
                case "currentActivity":
                    if (mDisplay != null) return ok(mDisplay.foreground(mContext, true));
                    return ok(requireNodeBackend(false).currentActivity());
                case "takeScreenshot":
                    if (mDisplay != null && request.optBoolean("trace"))
                        return ok(captureBound(request, received, false));
                    return ok(takeScreenshot(request.optInt("maxWidth", 0),
                            request.optInt("maxHeight", 0)));
                case "captureIndependent":
                    if (request.has("displayId") || request.has("slot") || request.has("runId"))
                        throw new IllegalArgumentException("VD_INVALID_DISPLAY");
                    if (mDisplay == null) return ok(Node24Capture.failure("VD_NO_BOUND_DISPLAY", null));
                    return ok(captureBound(request, received, true));
                case "matchTextPatternBatch":
                    // 纯计算：不连接 Backend/A11y；异常/未就绪时也可安全用于本地文本判定。
                    return matchTextPatternBatch(request);
                case "findNodes":
                case "getLatestNodeDump":
                case "getNodeInfo":
                case "clickNode":
                case "longClickNode":
                case "setTextNode":
                case "nodeAction":
                    return handleNodeAction(action, request);
                default:
                    return error("automation 不支持的操作：" + action
                            + "（支持 status/openSettings/click/longClick/press/swipe/gesture/"
                            + "back/home/recents/notifications/performGlobalAction/currentActivity/takeScreenshot/captureIndependent/matchTextPatternBatch/"
                            + "findNodes/getNodeInfo/getLatestNodeDump/clickNode/longClickNode/"
                            + "setTextNode/nodeAction）");
            }
        } catch (IllegalArgumentException | IllegalStateException | UnsupportedOperationException expected) {
            // Bad arguments and an unavailable service are normal caller-visible outcomes.
            // Do not log the full request (it can include text entered by a script).
            return error(describe(expected));
        } catch (Throwable failure) {
            Log.w(TAG, "automation action failed", failure);
            return error(describe(failure));
        }
    }

    interface ShortcutSettings {
        String read(String key);
    }

    // Android can accept SystemUI's PendingIntent even with no assigned target.
    // Keep the platform's submission result only for a configured shortcut. Do
    // not request service access for an unassigned key or log the target names.
    boolean performAccessibilityShortcut(int id, ShortcutSettings settings) {
        final String key;
        if (id == GLOBAL_ACTION_ACCESSIBILITY_BUTTON) key = "accessibility_button_targets";
        else if (id == GLOBAL_ACTION_ACCESSIBILITY_SHORTCUT) key = "accessibility_shortcut_target_service";
        else throw new IllegalArgumentException("未知无障碍快捷操作");
        checkCancellation();
        String targets = readShortcutTargets(settings, key);
        if (targets == null) return false;
        RemoteAutomationBridge.Backend service = requireReady();
        // User may have changed assignments during the permission prompt.
        if (!targets.equals(readShortcutTargets(settings, key))) return false;
        checkCancellation();
        return service.performGlobalAction(id);
    }

    private static String readShortcutTargets(ShortcutSettings settings, String key) {
        try {
            String targets = settings.read(key);
            if (targets != null) {
                for (String target : targets.split(":")) {
                    String name = target.trim();
                    if (!name.isEmpty() && !"null".equals(name)) return targets;
                }
            }
        } catch (SecurityException | IllegalArgumentException unavailable) {
            // A vendor may not expose the standard shortcut setting.
        }
        return null;
    }

    private JSONObject status() {
        boolean backendReady = false;
        boolean enabled = false;
        try {
            RemoteAutomationBridge.Backend backend = backend();
            backendReady = safeReady(backend);
            enabled = safeEnabled(backend);
        } catch (Throwable error) {
            // 主进程后端缺失/未连接：status 仍如实反映系统设置里的 enabled，ready 固定 false；
            // 具体动作入口会返回明确错误。轮询时只记一次日志，避免刷屏。
            if (!mBackendFailureLogged) {
                mBackendFailureLogged = true;
                Log.w(TAG, "automation status unavailable", error);
            }
        }
        if (!enabled) {
            // 即使后端不存在，:node24 也能读系统设置，不能把「已开启」误报成未开启。
            enabled = readAccessibilityEnabledFromSettings();
        }
        // task-139 follow-up：ready 表示「动作现在能成功」，必须与 enabled 绑定；
        // 系统无障碍已关闭但后端仍连接时不能报 ready=true（否则脚本会误判）。
        boolean ready = enabled && backendReady;
        try {
            return ok(new JSONObject().put("enabled", enabled).put("ready", ready));
        } catch (JSONException impossible) {
            return error("automation.status 响应编码失败");
        }
    }

    private boolean readAccessibilityEnabledFromSettings() {
        if (mContext == null) {
            // 正常构造器保证非 null；纯 JVM 测试注入 fake backend 时按未开启处理。
            return false;
        }
        try {
            if (android.provider.Settings.Secure.getInt(mContext.getContentResolver(),
                    android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 1) {
                return false;
            }
            String services = android.provider.Settings.Secure.getString(mContext.getContentResolver(),
                    android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (services == null) {
                return false;
            }
            String prefix = mContext.getPackageName() + "/";
            for (String name : services.split(":")) {
                if (name != null && name.startsWith(prefix)) {
                    return true;
                }
            }
        } catch (Throwable error) {
            Log.w(TAG, "read accessibility settings failed", error);
        }
        return false;
    }

    private boolean click(JSONObject request) {
        int x = requireCoordinate(request, "x");
        int y = requireCoordinate(request, "y");
        return mDisplay == null ? requireReady().click(x, y) : mDisplay.tap(mContext, x, y);
    }

    private boolean longClick(JSONObject request) {
        int x = requireCoordinate(request, "x");
        int y = requireCoordinate(request, "y");
        return mDisplay == null ? requireReady().longClick(x, y) : mDisplay.swipe(mContext, x, y, x, y, 650L);
    }

    /** 一次同点按压：用一条 stroke 表达，保留 duration。 */
    private boolean press(JSONObject request) {
        int x = requireCoordinate(request, "x");
        int y = requireCoordinate(request, "y");
        long duration = request.optLong("duration", 0L);
        if (duration < 1L || duration > 60_000L) {
            throw new IllegalArgumentException("press.duration 必须在 1..60000 毫秒之间，收到：" + duration);
        }
        if (mDisplay != null) return mDisplay.swipe(mContext, x, y, x, y, duration);
        try {
            return requireReady().gesture(pressGestureJson(x, y, duration));
        } catch (JSONException error) {
            throw new IllegalArgumentException("press 参数编码失败：" + error.getMessage(), error);
        }
    }

    private boolean swipe(JSONObject request) {
        int x1 = requireCoordinate(request, "x1");
        int y1 = requireCoordinate(request, "y1");
        int x2 = requireCoordinate(request, "x2");
        int y2 = requireCoordinate(request, "y2");
        long duration = request.optLong("duration", 300L);
        if (duration < 1L || duration > 60_000L) {
            throw new IllegalArgumentException("swipe.duration 必须在 1..60000 毫秒之间，收到：" + duration);
        }
        if (mDisplay != null) return mDisplay.swipe(mContext, x1, y1, x2, y2, duration);
        return requireReady().swipe(x1, y1, x2, y2, duration);
    }

    private boolean gesture(JSONObject request) {
        JSONArray strokes = request.optJSONArray("strokes");
        if (strokes == null) {
            throw new IllegalArgumentException("gesture 需要 strokes 数组");
        }
        try {
            if (mDisplay != null) {
                String wire = displayGesture(strokes);
                mGestureWaiter.enter();
                try {
                    return mDisplay.gesture(mContext, wire);
                } finally {
                    mGestureWaiter.leave();
                }
            }
            String normalized = normalizeStrokes(strokes);
            return requireReady().gesture(normalized);
        } catch (JSONException error) {
            throw new IllegalArgumentException("gesture 参数编码失败：" + error.getMessage(), error);
        }
    }

    // ------------------------------------------------------------------
    // matchTextPatternBatch：纯计算，不访问 Backend/A11y/节点树
    // ------------------------------------------------------------------

    /**
     * 批量 Java 正则匹配。JS 侧把本地节点 dump 的文本一次送来，这里用同一个编译后的
     * {@link Pattern} 逐条做完整匹配（{@link java.util.regex.Matcher#matches()}），
     * 保持 {@code textMatches} 的 Java Pattern 语义，避免逐节点跨进程查询。
     *
     * <p>该方法不调用 Backend/AccessibilityService，可在无后端（纯 JVM 测试）时使用；
     * 参数错误与非法正则都返回现有 error envelope，不伪装成“没有匹配”。
     */
    private static JSONObject matchTextPatternBatch(JSONObject request) {
        try {
            String source = requireBatchPattern(request);
            JSONArray texts = requireBatchTexts(request);
            // 只编译一次；matches() 是完整匹配，不是 contains/find。
            Pattern pattern = Pattern.compile(source);
            JSONArray results = new JSONArray();
            for (int i = 0; i < texts.length(); i++) {
                // 上面已严格校验每项都是 String；opt 避免为不可达的 get() 声明 JSONException。
                results.put(pattern.matcher((String) texts.opt(i)).matches());
            }
            return ok(results);
        } catch (PatternSyntaxException failure) {
            return error("matchTextPatternBatch.pattern 不是合法的 Java 正则表达式："
                    + describe(failure));
        } catch (IllegalArgumentException failure) {
            return error(describe(failure));
        }
    }

    private static String requireBatchPattern(JSONObject request) {
        Object raw = request == null ? null : request.opt("pattern");
        if (!(raw instanceof String)) {
            throw new IllegalArgumentException(
                    "matchTextPatternBatch.pattern 必须是字符串，收到：" + valueType(raw));
        }
        String pattern = (String) raw;
        if (pattern.length() > MAX_BATCH_PATTERN_CHARS) {
            throw new IllegalArgumentException("matchTextPatternBatch.pattern 过长（"
                    + pattern.length() + " 字符，上限 " + MAX_BATCH_PATTERN_CHARS + "）");
        }
        return pattern;
    }

    /**
     * texts 必须是 JSON 数组，最多 {@value #MAX_BATCH_TEXTS} 项，每项必须是 String（不做
     * 数字/对象/null 的宽松转换），且所有文本字符数之和不超过
     * {@value #MAX_BATCH_TEXT_CHARS}。
     */
    private static JSONArray requireBatchTexts(JSONObject request) {
        Object raw = request == null ? null : request.opt("texts");
        if (!(raw instanceof JSONArray)) {
            throw new IllegalArgumentException(
                    "matchTextPatternBatch.texts 必须是 JSON 数组，收到：" + valueType(raw));
        }
        JSONArray texts = (JSONArray) raw;
        if (texts.length() > MAX_BATCH_TEXTS) {
            throw new IllegalArgumentException("matchTextPatternBatch.texts 过长（"
                    + texts.length() + " 项，上限 " + MAX_BATCH_TEXTS + " 项）");
        }
        long totalChars = 0L;
        for (int i = 0; i < texts.length(); i++) {
            Object value = texts.opt(i);
            if (!(value instanceof String)) {
                throw new IllegalArgumentException("matchTextPatternBatch.texts[" + i
                        + "] 必须是字符串，收到：" + valueType(value));
            }
            totalChars += ((String) value).length();
        }
        if (totalChars > MAX_BATCH_TEXT_CHARS) {
            throw new IllegalArgumentException("matchTextPatternBatch.texts 总长度过长（"
                    + totalChars + " 字符，上限 " + MAX_BATCH_TEXT_CHARS + "）");
        }
        return texts;
    }

    /**
     * 节点查询/动作统一入口。
     *
     * <p>参数错误、未就绪和主进程返回的协议错误都转换成现有 error envelope；不会把解析失败
     * 伪装成「没找到节点」。真正的后端运行时异常仍交给 {@link #handle(JSONObject)} 统一记录。
     */
    private JSONObject handleNodeAction(String action, JSONObject request) {
        try {
            switch (action) {
                case "findNodes":
                    return findNodes(request);
                case "getLatestNodeDump":
                    if (mDisplay == null) return nodeArray(requireReady().getLatestNodeDump(), action);
                    JSONObject query = new JSONObject().put("displayId", mDisplay.getId()).put("_displaySnapshot", true);
                    return nodeArray(requireNodeBackend().findNodes(query.toString()), action);
                case "getNodeInfo":
                    return getNodeInfo(request);
                case "clickNode":
                    return ok(clickNode(request));
                case "longClickNode":
                    return ok(longClickNode(request));
                case "setTextNode":
                    return ok(setTextNode(request));
                case "nodeAction":
                    return ok(nodeAction(request));
                default:
                    return error("automation 不支持的操作：" + action);
            }
        } catch (IllegalArgumentException | IllegalStateException | JSONException failure) {
            return error(describe(failure));
        }
    }

    private JSONObject findNodes(JSONObject request) throws JSONException {
        String selectorJson = requireSelectorJson(request);
        // findNodes 返回全部匹配项、本身不按 index 取结果；但统一校验请求字段，
        // 避免非法 index 被静默忽略后与其它动作行为不一致。
        requireNodeIndex(request);
        return nodeArray(requireNodeBackend().findNodes(selectorJson), "findNodes");
    }

    private JSONObject nodeArray(String raw, String action) throws JSONException {
        if (raw == null) {
            throw new JSONException(action + " 响应为 null，主进程节点协议错误");
        }
        try {
            return ok(RemoteUiSelector.checkedNodes(raw, mDisplay == null ? 0 : mDisplay.getId(), -1));
        } catch (JSONException error) {
            throw new JSONException(action + " 响应不是合法的 JSON 数组：" + describe(error));
        }
    }

    private JSONObject getNodeInfo(JSONObject request) throws JSONException {
        String selectorJson = requireSelectorJson(request);
        int index = requireNodeIndex(request);
        String raw = requireNodeBackend().getNodeInfo(selectorJson, index);
        if (raw == null) {
            throw new JSONException("getNodeInfo 响应为 null，主进程节点协议错误");
        }
        // 契约里空串才表示「没有匹配到节点」；其它非法 JSON 必须报协议错误，不能返回 null。
        if (raw.isEmpty()) {
            return ok(JSONObject.NULL);
        }
        try {
            JSONObject value = new JSONObject(raw);
            if (mDisplay != null) {
                int expected = new JSONObject(selectorJson).optInt("windowId", -1);
                int actual = value.optInt("windowId", -1);
                if (value.optInt("displayId", -1) != mDisplay.getId() || actual < 0
                        || (expected >= 0 && actual != expected)) {
                    throw new IllegalStateException("虚拟屏节点来源不匹配");
                }
            }
            return ok(value);
        } catch (JSONException error) {
            throw new JSONException("getNodeInfo 响应不是合法的 JSON 对象：" + describe(error));
        }
    }

    private boolean clickNode(JSONObject request) {
        String selectorJson = requireSelectorJson(request);
        int index = requireNodeIndex(request);
        return requireNodeBackend().clickNode(selectorJson, index);
    }

    private boolean longClickNode(JSONObject request) {
        String selectorJson = requireSelectorJson(request);
        int index = requireNodeIndex(request);
        return requireNodeBackend().longClickNode(selectorJson, index);
    }

    private boolean setTextNode(JSONObject request) {
        String selectorJson = requireSelectorJson(request);
        int index = requireNodeIndex(request);
        String text = requireNodeText(request);
        return requireNodeBackend().setTextNode(selectorJson, index, text);
    }

    private boolean nodeAction(JSONObject request) {
        String selectorJson = requireSelectorJson(request);
        int index = requireNodeIndex(request);
        String action = requireNodeActionName(request);
        JSONArray arguments = requireNodeActionArguments(request);
        NodeActionArguments.validate(action, arguments);
        return requireNodeBackend().nodeAction(selectorJson, index, action, arguments.toString());
    }

    /** actionName 必须是字符串且属于主机契约白名单，拒绝 optString 的数字/对象宽松转换。 */
    private static String requireNodeActionName(JSONObject request) {
        Object raw = request == null ? null : request.opt("actionName");
        if (!(raw instanceof String)) {
            throw new IllegalArgumentException(
                    "nodeAction.actionName 必须是字符串，收到：" + valueType(raw));
        }
        String action = (String) raw;
        if (action.isEmpty()) {
            throw new IllegalArgumentException("nodeAction 缺少 actionName");
        }
        return action;
    }

    /** arguments 必须存在且是 JSON 数组；无参动作传 []，缺省/对象/字符串一律拒绝。 */
    private static JSONArray requireNodeActionArguments(JSONObject request) {
        Object raw = request == null ? null : request.opt("arguments");
        if (!(raw instanceof JSONArray)) {
            throw new IllegalArgumentException(
                    "nodeAction 需要 arguments 字段且必须是 JSON 数组（无参动作传 []），收到："
                            + valueType(raw));
        }
        return (JSONArray) raw;
    }

    /**
     * 校验 selector 并返回真正传给主进程的 JSON。
     *
     * <p>主进程的 {@code SelectorSpec.parse} 会忽略未知字段、并把部分类型宽松转换（例如
     * {@code optString} 会把数字变字符串）；这里必须先严格拒绝，否则条件会被静默忽略后
     * 仍按剩余条件执行动作，可能误点其它节点。
     */
    private String requireSelectorJson(JSONObject request) {
        return selectorForDisplay(request, mDisplay == null ? 0 : mDisplay.getId());
    }

    static String selectorForDisplay(JSONObject request, int displayId) {
        Object raw = request == null ? null : request.opt("selector");
        if (!(raw instanceof JSONObject)) {
            if (raw == null || raw == JSONObject.NULL) {
                throw new IllegalArgumentException(
                        "automation 节点操作需要 selector（JSON 对象；空对象 {} 表示无过滤条件）");
            }
            throw new IllegalArgumentException("selector 必须是 JSON 对象，收到：" + valueType(raw));
        }
        JSONObject selector = (JSONObject) raw;
        if (displayId <= 0) return validateSelector(selector);
        try {
            JSONObject copy = new JSONObject(selector.toString());
            boolean hasIdentity = copy.has("displayId") || copy.has("windowId");
            String action = request.optString("action");
            boolean mutation = !"getNodeInfo".equals(action) && !"findNodes".equals(action);
            if (mutation && (!hasIdentity || !copy.has("path") || requireNodeIndex(request) != 0)) {
                throw new IllegalArgumentException("虚拟屏操作需要已查询的节点身份");
            }
            int window = -1;
            if (hasIdentity) {
                if (requireIntegral(copy.remove("displayId"), "displayId") != displayId) {
                    throw new IllegalArgumentException("虚拟屏节点来源不匹配");
                }
                long value = requireIntegral(copy.remove("windowId"), "windowId");
                if (value < 0 || value > Integer.MAX_VALUE) throw new IllegalArgumentException("windowId 无效");
                window = (int) value;
            }
            validateSelector(copy);
            copy.put("displayId", displayId);
            if (window >= 0) copy.put("windowId", window);
            return copy.toString();
        } catch (JSONException failure) {
            throw new IllegalArgumentException("虚拟屏节点条件无效", failure);
        }
    }

    private static String validateSelector(JSONObject selector) {
        if (selector == null) {
            throw new IllegalArgumentException("selector 不能为空");
        }
        String selectorJson = selector.toString();
        if (selectorJson.length() > MAX_SELECTOR_CHARS) {
            throw new IllegalArgumentException("selector JSON 过长（" + selectorJson.length()
                    + " 字符，上限 " + MAX_SELECTOR_CHARS + "）");
        }
        for (Iterator<String> keys = selector.keys(); keys.hasNext(); ) {
            String key = keys.next();
            Object value = selector.opt(key);
            switch (key) {
                case "id":
                case "text":
                case "textContains":
                case "textStartsWith":
                case "desc":
                case "descContains":
                case "className":
                case "packageName":
                    requireString(value, "selector." + key);
                    break;
                case "algorithm":
                    String algorithm=requireString(value,"selector.algorithm");
                    if (!"BFS".equalsIgnoreCase(algorithm) && !"DFS".equalsIgnoreCase(algorithm))
                        throw new IllegalArgumentException("selector.algorithm 只支持 BFS/DFS");
                    break;
                case "textMatches":
                    validateTextMatches(requireString(value, "selector.textMatches"));
                    break;
                case "clickable":
                case "enabled":
                case "scrollable":
                    requireBoolean(value, "selector." + key);
                    break;
                case "depth":
                    requireRange(value, 0L, MAX_SELECTOR_DEPTH, "selector.depth");
                    break;
                case "index":
                    requireRange(value, 0L, MAX_SELECTOR_INDEX, "selector.index");
                    break;
                case "path":
                    validatePath(value);
                    break;
                case "bounds":
                    validateBounds(value);
                    break;
                default:
                    throw new IllegalArgumentException("selector 不支持字段：" + key
                            + "（支持 " + SUPPORTED_SELECTOR_KEYS + "）");
            }
        }
        return selectorJson;
    }

    private static void validateTextMatches(String regex) {
        try {
            Pattern.compile(regex);
        } catch (PatternSyntaxException error) {
            throw new IllegalArgumentException("selector.textMatches 不是合法的 Java 正则表达式："
                    + describe(error), error);
        }
    }

    private static void validatePath(Object value) {
        if (!(value instanceof JSONArray)) {
            throw new IllegalArgumentException("selector.path 必须是非负整数数组，收到："
                    + valueType(value));
        }
        JSONArray path = (JSONArray) value;
        if (path.length() > MAX_SELECTOR_DEPTH) {
            throw new IllegalArgumentException("selector.path 过长（" + path.length()
                    + " 项，上限 " + MAX_SELECTOR_DEPTH + "）");
        }
        for (int i = 0; i < path.length(); i++) {
            requireRange(path.opt(i), 0L, Integer.MAX_VALUE, "selector.path[" + i + "]");
        }
    }

    private static void validateBounds(Object value) {
        if (!(value instanceof JSONObject)) {
            throw new IllegalArgumentException("selector.bounds 必须是对象，收到：" + valueType(value));
        }
        JSONObject bounds = (JSONObject) value;
        if (bounds.length() != 4) {
            throw new IllegalArgumentException(
                    "selector.bounds 必须且只能包含 left/top/right/bottom 四个整数");
        }
        for (Iterator<String> keys = bounds.keys(); keys.hasNext(); ) {
            String key = keys.next();
            if (!isBoundsKey(key)) {
                throw new IllegalArgumentException("selector.bounds 不支持字段：" + key);
            }
        }
        long left = requireBoundsValue(bounds, "left");
        long top = requireBoundsValue(bounds, "top");
        long right = requireBoundsValue(bounds, "right");
        long bottom = requireBoundsValue(bounds, "bottom");
        if (right < left) {
            throw new IllegalArgumentException("selector.bounds.right 必须 >= left");
        }
        if (bottom < top) {
            throw new IllegalArgumentException("selector.bounds.bottom 必须 >= top");
        }
    }

    private static boolean isBoundsKey(String key) {
        return "left".equals(key) || "top".equals(key) || "right".equals(key)
                || "bottom".equals(key);
    }

    private static long requireBoundsValue(JSONObject bounds, String name) {
        if (!bounds.has(name)) {
            throw new IllegalArgumentException("selector.bounds 缺少 " + name);
        }
        long value = requireIntegral(bounds.opt(name), "selector.bounds." + name);
        if (value < -MAX_BOUNDS_ABS || value > MAX_BOUNDS_ABS) {
            throw new IllegalArgumentException("selector.bounds." + name + " 绝对值不能超过 "
                    + MAX_BOUNDS_ABS + "，收到：" + value);
        }
        return value;
    }

    /** 请求级 index：省略时默认第 0 个；显式 null/非整数/越界都拒绝。 */
    private static int requireNodeIndex(JSONObject request) {
        Object raw = request == null ? null : request.opt("index");
        if (raw == null) {
            return 0;
        }
        return (int) requireRange(raw, 0L, MAX_NODE_INDEX, "index");
    }

    private static String requireNodeText(JSONObject request) {
        Object raw = request == null ? null : request.opt("text");
        if (!(raw instanceof String)) {
            throw new IllegalArgumentException("setTextNode.text 必须是字符串，收到：" + valueType(raw));
        }
        String text = (String) raw;
        if (text.length() > MAX_SET_TEXT_CHARS) {
            throw new IllegalArgumentException("setTextNode.text 过长：" + text.length()
                    + " 字符（上限 " + MAX_SET_TEXT_CHARS + " 字符 / "
                    + MAX_SET_TEXT_UTF8_BYTES + " UTF-8 字节）");
        }
        int utf8Bytes = text.getBytes(StandardCharsets.UTF_8).length;
        if (utf8Bytes > MAX_SET_TEXT_UTF8_BYTES) {
            throw new IllegalArgumentException("setTextNode.text 的 UTF-8 编码过长：" + utf8Bytes
                    + " 字节（上限 " + MAX_SET_TEXT_CHARS + " 字符 / "
                    + MAX_SET_TEXT_UTF8_BYTES + " UTF-8 字节）");
        }
        return text;
    }

    private static String requireString(Object value, String label) {
        if (!(value instanceof String)) {
            throw new IllegalArgumentException(label + " 必须是字符串，收到：" + valueType(value));
        }
        return (String) value;
    }

    private static void requireBoolean(Object value, String label) {
        if (!(value instanceof Boolean)) {
            throw new IllegalArgumentException(label + " 必须是布尔值，收到：" + valueType(value));
        }
    }

    private static long requireRange(Object value, long min, long max, String label) {
        long parsed = requireIntegral(value, label);
        if (parsed < min || parsed > max) {
            throw new IllegalArgumentException(label + " 必须在 " + min + ".." + max
                    + " 之间，收到：" + parsed);
        }
        return parsed;
    }

    /**
     * 只接受 JSON 中真正的数字节点，且数值必须是整数。字符串 "1"、布尔 true、1.5 都拒绝；
     * 用 BigDecimal 正确拒绝超出 long 范围的整数，避免 longValue() 静默回绕。
     */
    private static long requireIntegral(Object value, String label) {
        if (!(value instanceof Number)) {
            throw new IllegalArgumentException(label + " 必须是整数，收到：" + valueType(value));
        }
        try {
            return new BigDecimal(value.toString()).longValueExact();
        } catch (NumberFormatException | ArithmeticException error) {
            throw new IllegalArgumentException(label + " 必须是整数，收到：" + value);
        }
    }

    private static String valueType(Object value) {
        if (value == null || value == JSONObject.NULL) {
            return "null";
        }
        if (value instanceof String) {
            return "字符串";
        }
        if (value instanceof Boolean) {
            return "布尔值";
        }
        if (value instanceof Number) {
            return "数字";
        }
        if (value instanceof JSONObject) {
            return "JSON 对象";
        }
        if (value instanceof JSONArray) {
            return "JSON 数组";
        }
        return value.getClass().getSimpleName();
    }

    private JSONObject captureBound(JSONObject request, long received, boolean independent) throws Exception {
        int wait = independent && request.has("waitMs") ? (int) requireRange(request.opt("waitMs"), 1,
                com.stardust.autojs.execution.ScriptFrameStream.MAX_WAIT_MS, "waitMs")
                : com.stardust.autojs.execution.ScriptFrameStream.DEFAULT_WAIT_MS;
        return Node24Capture.capture(mContext, mDisplay, mImages, request, received, wait, independent,
                () -> mClosed || mAccessibilitySession.isCancelled() || Thread.currentThread().isInterrupted());
    }

    static Bitmap scaleVirtualScreenshot(Bitmap source, int maxWidth, int maxHeight) {
        Bitmap image = null;
        try {
            int width = source.getWidth(), height = source.getHeight();
            int w = normalizeScreenshotLimit(maxWidth), h = normalizeScreenshotLimit(maxHeight);
            double scale = Math.min(w == 0 ? 1d : w / (double) width, h == 0 ? 1d : h / (double) height);
            image = scale >= 1d ? source : Bitmap.createScaledBitmap(source,
                    Math.max(1, (int) Math.round(width * scale)),
                    Math.max(1, (int) Math.round(height * scale)), true);
            return image;
        } finally {
            if (image != source) source.recycle();
        }
    }

    /**
     * 无障碍截图：PFD 像素管道优先 → Phase A Raw 文件 → PNG 回退；解码成图片句柄后立即清理。
     * 不把临时文件路径暴露给 JS，也不复用上一次截图授权/文件/管道。
     *
     * <p>回退链（规格 2026-10-22 Phase A/B）：
     * <ol>
     *   <li>Phase B：主进程 {@code screenshotPixels} 通过 {@link ParcelFileDescriptor}
     *       管道直传 32B 头 + ARGB_8888 原始像素，省掉 14MB 临时文件中转；</li>
     *   <li>Phase A：主进程按 {@code .n24r} 后缀直写 Raw 临时文件；</li>
     *   <li>原 PNG 临时文件（历史兼容路径）。</li>
     * </ol>
     * 任何一级失败都静默落到下一级，对外错误提示保持 PNG 历史文案。
     */
    private JSONObject takeScreenshot(int maxWidth, int maxHeight) throws Exception {
        if (mDisplay != null) {
            return mImages.register(scaleVirtualScreenshot(mDisplay.capture(mContext), maxWidth, maxHeight));
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            throw new IllegalStateException("无障碍截图需要 Android 11（API 30）及以上");
        }
        // task-226：Node 侧可传 maxWidth/maxHeight；0=全分辨率，负数/超大值先归一化。
        final int widthLimit = normalizeScreenshotLimit(maxWidth);
        final int heightLimit = normalizeScreenshotLimit(maxHeight);
        RemoteAutomationBridge.Backend backend = requireReady();
        File directory = mContext.getCacheDir();
        if (directory == null) {
            directory = mContext.getFilesDir();
        }
        return takeScreenshotWithFallback(directory,
                () -> readScreenshotPixels(backend, widthLimit, heightLimit),
                backend::screenshot, mImages::readRawFile, mImages::readFile);
    }

    /** 无障碍截图尺寸上限：0=全分辨率；负数/0 归 0，超大值 clamp，避免异常尺寸/内存请求。 */
    static final int MAX_SCREENSHOT_LIMIT = 16384;

    static int normalizeScreenshotLimit(int value) {
        if (value <= 0) {
            return 0;
        }
        return Math.min(value, MAX_SCREENSHOT_LIMIT);
    }

    /**
     * Phase B：主进程读写端分离的像素管道。
     *
     * <p>{@code screenshotPixels} 立即返回 readEnd，writeEnd 由主进程后台线程写 header + 像素。
     * 这里用 AutoCloseInputStream 读满整帧（{@code readRawStream} 负责 header 校验/预算/
     * Bitmap 解码/注册），读完关闭 readEnd；外层 try-with-resources 再兜底关闭 pfd。
     * 管道为 null、写端提前关闭、截断等都会抛异常，交给回退链。
     */
    private JSONObject readScreenshotPixels(RemoteAutomationBridge.Backend backend,
            int maxWidth, int maxHeight) throws Exception {
        // maxWidth/maxHeight = 0 表示全分辨率（坐标与 PNG/Phase A 路径一致）；format 复用 Phase A 常量。
        try (ParcelFileDescriptor pfd = backend.screenshotPixels(
                maxWidth, maxHeight, RawScreenshotFormat.FORMAT_ARGB_8888)) {
            if (pfd == null) {
                throw new IllegalStateException(SCREENSHOT_PIXELS_NULL_MESSAGE);
            }
            try (ParcelFileDescriptor.AutoCloseInputStream pixels =
                         new ParcelFileDescriptor.AutoCloseInputStream(pfd)) {
                return mImages.readRawStream(pixels);
            }
        }
    }

    // ------------------------------------------------------------------
    // 截图临时文件 / Raw 优先回退（纯 JVM 单测覆盖）
    // ------------------------------------------------------------------

    /** 主进程截图调用（{@code backend.screenshot} 的最小抽象，便于纯 JVM 单测）。 */
    interface ScreenshotCapture {
        String screenshot(String targetPath) throws Exception;
    }

    /** 图片解码（{@code Node24Images.readRawFile/readFile} 的最小抽象，便于纯 JVM 单测）。 */
    interface ScreenshotDecoder {
        JSONObject decode(String path) throws Exception;
    }

    /** Phase B 像素管道读取（{@code screenshotPixels + readRawStream} 的最小抽象，便于纯 JVM 单测）。 */
    interface ScreenshotPixelsReader {
        JSONObject read() throws Exception;
    }

    /** 历史 PNG 路径的两句错误提示：回退后的对外错误必须保持原样。 */
    static final String SCREENSHOT_MISSING_FILE_MESSAGE =
            "无障碍截图失败：主进程未返回截图文件（请确认无障碍服务已开启且系统支持截图）";
    static final String SCREENSHOT_EMPTY_FILE_MESSAGE =
            "无障碍截图失败：主进程截图文件不存在或为空";
    /** Phase B 管道为空时的内部错误：只在 suppressed 里出现，对外仍是 PNG 历史文案。 */
    static final String SCREENSHOT_PIXELS_NULL_MESSAGE =
            "无障碍截图失败：主进程未返回像素管道";

    private static final String SCREENSHOT_FILE_PREFIX = "node24-shot-";
    private static final String RAW_SCREENSHOT_SUFFIX = ".n24r";
    private static final String PNG_SCREENSHOT_SUFFIX = ".png";

    /** 每次尝试都用新 UUID 的临时文件名，避免复用上一次的半写文件。 */
    static File screenshotTemporaryFile(File directory, UUID id, boolean raw) {
        return new File(directory, SCREENSHOT_FILE_PREFIX + id
                + (raw ? RAW_SCREENSHOT_SUFFIX : PNG_SCREENSHOT_SUFFIX));
    }

    /** 主进程返回的截图文件必须存在且非空（缺失 / 0 字节 / 半写都算失败）。 */
    static boolean isUsableScreenshotFile(File file) {
        return file != null && file.isFile() && file.length() > 0L;
    }

    /**
     * 单次截图尝试（Raw 或 PNG）：新 UUID 临时文件 → 主进程写文件 → 校验 → 解码。
     * 无论成功失败，finally 都删除临时文件与主进程返回的 saved 文件（防半写/泄漏）。
     */
    static JSONObject captureScreenshotOnce(File directory, boolean raw,
            ScreenshotCapture capture, ScreenshotDecoder decoder) throws Exception {
        File temporary = screenshotTemporaryFile(directory, UUID.randomUUID(), raw);
        File saved = null;
        try {
            String path = capture.screenshot(temporary.getAbsolutePath());
            if (path == null || path.trim().isEmpty()) {
                throw new IllegalStateException(SCREENSHOT_MISSING_FILE_MESSAGE);
            }
            saved = new File(path);
            if (!isUsableScreenshotFile(saved)) {
                throw new IllegalStateException(SCREENSHOT_EMPTY_FILE_MESSAGE);
            }
            return decoder.decode(saved.getAbsolutePath());
        } finally {
            // 真实临时资源不能留着；无论解码成功与否都删（主进程失败时的半写文件也在这里清）。
            deleteQuietly(temporary);
            if (saved != null && !saved.equals(temporary)) {
                deleteQuietly(saved);
            }
        }
    }

    /**
     * 截图三级回退链，优先级从高到低：
     * <ol>
     *   <li>Phase B：ParcelFileDescriptor 像素管道（{@code screenshotPixels + readRawStream}）；</li>
     *   <li>Phase A：{@code .n24r} Raw 临时文件（主进程直写像素）；</li>
     *   <li>原 PNG 临时文件（历史兼容路径）。</li>
     * </ol>
     * 每次尝试使用独立资源、失败各自清理；只回退 {@link Exception}（含 RuntimeException/
     * IOException/JSONException），OOM 等 Error 直接上抛。三级都失败时抛出 PNG 路径的异常
     * （对外错误提示保持历史文案），PFD/Raw 的失败原因依次挂到 {@code suppressed} 便于排查。
     */
    static JSONObject takeScreenshotWithFallback(File directory,
            ScreenshotPixelsReader pixelsReader,
            ScreenshotCapture capture, ScreenshotDecoder rawDecoder, ScreenshotDecoder pngDecoder)
            throws Exception {
        Exception pixelsFailure = null;
        try {
            return pixelsReader.read();
        } catch (Exception failure) {
            pixelsFailure = failure;
        }
        Exception rawFailure = null;
        try {
            return captureScreenshotOnce(directory, true, capture, rawDecoder);
        } catch (Exception failure) {
            rawFailure = failure;
        }
        try {
            return captureScreenshotOnce(directory, false, capture, pngDecoder);
        } catch (Exception pngFailure) {
            if (pixelsFailure != null) {
                pngFailure.addSuppressed(pixelsFailure);
            }
            if (rawFailure != null) {
                pngFailure.addSuppressed(rawFailure);
            }
            throw pngFailure;
        }
    }

    private void openAccessibilitySettings() {
        Intent intent = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        mContext.startActivity(intent);
    }

    // ------------------------------------------------------------------
    // 主进程后端（反射，无编译依赖）
    // ------------------------------------------------------------------

    private RemoteAutomationBridge.Backend backend() {
        if (mClosed) {
            throw new IllegalStateException("本次 Node 任务的自动化资源已释放");
        }
        if (mBackend != null) {
            return mBackend;
        }
        try {
            Class<?> type = Class.forName(CLIENT_CLASS, true, mContext.getClassLoader());
            Object client;
            try {
                Method getInstance = type.getMethod("getInstance", Context.class);
                client = getInstance.invoke(null, mContext);
            } catch (NoSuchMethodException noSingleton) {
                Constructor<?> constructor = type.getDeclaredConstructor(Context.class);
                constructor.setAccessible(true);
                client = constructor.newInstance(mContext);
            }
            if (!(client instanceof RemoteAutomationBridge.Backend)) {
                throw new IllegalStateException(CLIENT_CLASS
                        + " 未实现 RemoteAutomationBridge.Backend，无法复用主进程无障碍");
            }
            Method connect = type.getMethod("connect");
            Object connected = connect.invoke(client);
            if (!(connected instanceof Boolean) || !((Boolean) connected)) {
                throw new IllegalStateException(
                        "无法绑定主进程 AutomationHostService（未注册/主进程不可用/绑定超时）；"
                                + "无障碍动作未执行");
            }
            mClient = client;
            mBackend = (RemoteAutomationBridge.Backend) client;
            return mBackend;
        } catch (ClassNotFoundException missing) {
            throw new IllegalStateException("Node24 自动化宿主不可用：APK 中缺少 " + CLIENT_CLASS
                    + "（:node24 与主进程必须来自同一个 APK）", missing);
        } catch (InvocationTargetException error) {
            Throwable cause = error.getCause() == null ? error : error.getCause();
            throw new IllegalStateException("连接主进程自动化服务失败：" + describe(cause), cause);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException("Node24 自动化宿主反射失败：" + describe(error), error);
        }
    }

    private static UnsupportedOperationException unsupported(String action) {
        return new UnsupportedOperationException("虚拟屏不支持 " + action + "，未操作主屏");
    }

    static String displayGesture(JSONArray strokes) throws JSONException {
        return VirtualDisplayGestures.checkedWire(new JSONArray(normalizeStrokes(strokes)));
    }

    private RemoteAutomationBridge.Backend requireReady() {
        // The default backend has no display parameter. Even a stale target must not fall through.
        if (mDisplay != null) throw unsupported("主屏无障碍或全局操作");
        return requireNodeBackend();
    }

    /** Global accessibility broadcasts bypass handle(), but require the same live service. */
    synchronized void requireEventService() {
        requireReady();
    }

    private boolean requestAccessibility(long timeoutMs) {
        if (mDisplay != null) return false;
        checkCancellation();
        try {
            boolean connected = mAccessibilitySession.requestIfNeeded(mContext, "Node.js 脚本", timeoutMs);
            checkCancellation();
            return connected;
        } catch (ScriptInterruptedException interrupted) {
            throw new IllegalStateException("Node.js 无障碍申请已取消", interrupted);
        } catch (ScriptException failure) {
            throw new IllegalStateException(describe(failure), failure);
        }
    }

    /** Only use for node requests after attaching the current display to the selector. */
    private RemoteAutomationBridge.Backend requireNodeBackend() {
        return requireNodeBackend(true);
    }

    private RemoteAutomationBridge.Backend requireNodeBackend(boolean mayRequest) {
        checkCancellation();
        if (mDisplay != null) mDisplay.checkAvailable(mContext);
        RemoteAutomationBridge.Backend backend = backend();
        boolean enabled = safeEnabled(backend) || readAccessibilityEnabledFromSettings();
        if (!enabled && mayRequest && requestAccessibility(ACCESSIBILITY_TIMEOUT_MS)) {
            // A granted setting and a connected Node-side binder are separate conditions.
            enabled = safeEnabled(backend) || readAccessibilityEnabledFromSettings();
        }
        if (enabled && safeReady(backend)) {
            checkCancellation();
            return backend;
        }
        throw new IllegalStateException(accessibilityRequirementMessage(enabled));
    }

    private static boolean safeReady(RemoteAutomationBridge.Backend backend) {
        try {
            return backend.isReady();
        } catch (Throwable error) {
            Log.w(TAG, "isReady failed", error);
            return false;
        }
    }

    private static boolean safeEnabled(RemoteAutomationBridge.Backend backend) {
        try {
            return backend.isAccessibilityServiceEnabled();
        } catch (Throwable error) {
            Log.w(TAG, "isAccessibilityServiceEnabled failed", error);
            return false;
        }
    }

    static String accessibilityRequirementMessage(boolean enabled) {
        return enabled ? SERVICE_NOT_RUNNING_MESSAGE : SERVICE_NOT_ENABLED_MESSAGE;
    }

    private static int requireCoordinate(JSONObject request, String name) {
        long value = request.optLong(name, Long.MIN_VALUE);
        if (value == Long.MIN_VALUE || value < 0L || value > 100_000L) {
            throw new IllegalArgumentException(name + " 必须是 0..100000 的整数坐标");
        }
        return (int) value;
    }

    // ------------------------------------------------------------------
    // 纯逻辑（单测覆盖）
    // ------------------------------------------------------------------

    /** 构造同点按压手势 JSON；由主进程 GestureDescription 执行。 */
    static String pressGestureJson(int x, int y, long duration) throws JSONException {
        JSONObject start = new JSONObject().put("x", x).put("y", y).put("t", 0L);
        JSONObject end = new JSONObject().put("x", x).put("y", y).put("t", duration);
        JSONArray stroke = new JSONArray().put(start).put(end);
        JSONArray strokes = new JSONArray().put(stroke);
        return strokes.toString();
    }

    /**
     * 校验并规范化 strokes。输入 t 是相对整个 gesture 起点的绝对毫秒数（契约），但主进程
     * AutomationHostService 的 StrokeDescription 需要「每条 stroke 的 startTime + stroke 内相对 t」：
     * 因此把首点 t 提为 startTime，并从该 stroke 所有 t 中减去它。只保留 x/y/t（首点另有 startTime），
     * 要求每点 t 在 0..60000、stroke 内单调不减、坐标非负且有限。
     * 上限与主进程 AutomationHostService 的解析器一致（10 条 stroke）。
     */
    static String normalizeStrokes(JSONArray strokes) throws JSONException {
        if (strokes == null || strokes.length() == 0) {
            throw new IllegalArgumentException("gesture.strokes 不能为空");
        }
        if (strokes.length() > MAX_GESTURE_STROKES) {
            throw new IllegalArgumentException("gesture 最多支持 " + MAX_GESTURE_STROKES + " 条 stroke");
        }
        JSONArray normalized = new JSONArray();
        for (int i = 0; i < strokes.length(); i++) {
            JSONArray points = strokes.optJSONArray(i);
            if (points == null || points.length() == 0) {
                throw new IllegalArgumentException("gesture.strokes[" + i + "] 必须是非空点数组");
            }
            if (points.length() > MAX_GESTURE_POINTS) {
                throw new IllegalArgumentException("gesture.strokes[" + i + "] 点数过多（上限 "
                        + MAX_GESTURE_POINTS + "）");
            }
            JSONArray normalizedPoints = new JSONArray();
            long startTime = 0L;
            long previousT = 0L;
            for (int j = 0; j < points.length(); j++) {
                JSONObject point = points.optJSONObject(j);
                if (point == null) {
                    throw new IllegalArgumentException("gesture.strokes[" + i + "][" + j + "] 必须是对象");
                }
                if (!point.has("x") || !point.has("y")) {
                    throw new IllegalArgumentException("gesture.strokes[" + i + "][" + j + "] 缺少 x/y");
                }
                double x = point.optDouble("x", Double.NaN);
                double y = point.optDouble("y", Double.NaN);
                long t = point.optLong("t", 0L);
                if (Double.isNaN(x) || Double.isNaN(y) || Double.isInfinite(x) || Double.isInfinite(y)) {
                    throw new IllegalArgumentException("gesture.strokes[" + i + "][" + j + "] 坐标不是有限数字");
                }
                if (x < 0 || y < 0) {
                    throw new IllegalArgumentException("gesture.strokes[" + i + "][" + j
                            + "] 坐标必须是非负数，收到：" + x + "," + y);
                }
                if (t < 0L || t > MAX_GESTURE_OFFSET_MS) {
                    throw new IllegalArgumentException("gesture.strokes[" + i + "][" + j
                            + "].t 必须在 0.." + MAX_GESTURE_OFFSET_MS + " 毫秒之间");
                }
                if (j == 0) {
                    startTime = t;
                } else if (t < previousT) {
                    throw new IllegalArgumentException("gesture.strokes[" + i + "][" + j
                            + "].t 必须单调不减（" + previousT + " -> " + t + "）");
                }
                JSONObject normalizedPoint = new JSONObject()
                        .put("x", x).put("y", y).put("t", t - startTime);
                if (j == 0) {
                    // AutomationHostService 从每条 stroke 的首点读取延迟；旧客户端缺省为 0。
                    normalizedPoint.put("startTime", startTime);
                }
                normalizedPoints.put(normalizedPoint);
                previousT = t;
            }
            normalized.put(normalizedPoints);
        }
        return normalized.toString();
    }

    private static void deleteQuietly(File file) {
        if (file == null) {
            return;
        }
        try {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        } catch (Throwable error) {
            Log.w(TAG, "delete temporary screenshot failed: " + file, error);
        }
    }

    private static JSONObject ok(Object value) {
        try {
            return new JSONObject().put("ok", true)
                    .put("value", value == null ? JSONObject.NULL : value);
        } catch (JSONException error) {
            return error("automation 响应编码失败：" + error.getMessage());
        }
    }

    private static JSONObject error(String message) {
        try {
            return new JSONObject().put("ok", false)
                    .put("error", message == null ? "未知自动化错误" : message);
        } catch (JSONException ignored) {
            return new JSONObject();
        }
    }

    private static String describe(Throwable failure) {
        if (failure == null) {
            return "未知错误";
        }
        String message = failure.getMessage();
        if (message == null || message.trim().isEmpty()) {
            message = failure.getClass().getSimpleName();
        }
        return message;
    }

    /** 任务结束/取消/异常统一解绑；不触碰进程级 RemoteAutomationBridge。 */
    @Override
    public void close() {
        cancelAccessibilityRequest();
        Object client;
        synchronized (this) {
            if (mClosed) return;
            mClosed = true;
            client = mClient;
            mClient = null;
            mBackend = null;
        }
        if (client == null) {
            return;
        }
        try {
            Method disconnect = client.getClass().getMethod("disconnect");
            disconnect.invoke(client);
        } catch (Throwable error) {
            Log.w(TAG, "disconnect AutomationHostClient failed", error);
        }
    }
}
