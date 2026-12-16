package com.jdkshen.aijspro.flutterpoc;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.graphics.ColorUtils;

import com.jdkshen.aijspro.R;
import com.jdkshen.aijspro.external.HostScripts;
import com.jdkshen.aijspro.model.sample.SampleFiles;
import com.jdkshen.aijspro.theme.AppThemePalette;
import com.jdkshen.aijspro.theme.AppThemeRepository;
import com.jdkshen.aijspro.ui.editor.ProCodeEditorActivity;
import com.jdkshen.aijspro.ui.floating.FloatingRunState;
import com.jdkshen.aijspro.ui.floating.FloatingUiStyle;

import com.jdkshen.aijspro.flutterpoc.scriptproc.PocScriptHost;
import com.stardust.autojs.ScriptEngineService;
import com.stardust.autojs.execution.ExecutionConfig;
import com.stardust.autojs.execution.ScriptExecution;
import com.stardust.autojs.script.JavaScriptFileSource;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.lang.ref.WeakReference;

/**
 * 「悬浮运行」显示的原生悬浮控制条：
 * 可拖动（位置持久化），同一按钮闲置时 ▶ 运行当前脚本，运行时红色 ⏹ 停止全部，
 * 另有编辑、运行日志和关闭。收起后保留可拖动的展开箭头。
 *
 * <p>「停止当前」入口已按用户要求移除（task-42）：停止只保留 ⏹ 停止全部，
 * 与音量上键/通知栏停止同一语义；切换脚本/关闭悬浮条时的内部清理不算 UI 入口。
 *
 * <p>Phase1 起运行/停止都交给主进程统一入口 {@link PocRuntime#runScript} /
 * {@link PocRuntime#stopRunningTaskForNotification}：默认跑在 :script 宿主进程里（崩了不影响主界面），
 * 宿主不可用时回退 :native/主进程；开关关闭时保持 Phase0 的主进程引擎路径。
 */
final class PocFloatingBar {

    private static final String TAG = "GlassFlutterPoc";
    private static final android.os.Handler MAIN = new android.os.Handler(android.os.Looper.getMainLooper());
    private static final Runnable STATUS_TICK = PocFloatingBar::updateLabel;
    private static final String PREFS = "flutter-glass";
    private static final String KEY_X = "floaty_bar.x";
    private static final String KEY_Y = "floaty_bar.y";
    private static final int TARGET_DP = 44;
    private static final int ACTION_MARGIN_DP = 2;
    private static final int PANEL_WIDTH_DP = 270;
    private static final int EDGE_DP = 8;
    private static WeakReference<Activity> permissionOwner = new WeakReference<>(null);
    private static File pendingFile;
    private static long statusVisibleUntil;
    private static TextView runView;
    private static Boolean renderedStopAction;
    private static FloatingRunState runState = new FloatingRunState();

    private static WindowManager windowManager;
    private static LinearLayout barView, actionRow, titleView;
    private static ImageView dragView, editView, logView, closeView;
    private static TextView labelView, statusView;
    private static ChevronView collapseView;
    private static boolean collapsed;
    private static WindowManager.LayoutParams params;
    private static Rect safeBounds;
    private static Context appContext;
    private static File scriptFile;
    private static String ownedToken;
    private static ScriptExecution execution;

    private static float touchDownX;
    private static float touchDownY;
    private static int startX;
    private static int startY;
    private static boolean dragging;

    private PocFloatingBar() {
    }

    static boolean isShowing() {
        return barView != null;
    }

    static Object show(Activity activity, String path) throws Exception {
        File file = new File(path).getCanonicalFile();
        if (!file.isFile()) {
            throw new IOException("脚本不存在：" + file.getName());
        }
        if (!file.getName().toLowerCase(java.util.Locale.ROOT).matches(".+\\.(js|mjs)")) {
            throw new IOException("请选择 JavaScript 脚本");
        }
        if (BuildVersion.overlayForbidden(activity)) {
            permissionOwner = new WeakReference<>(activity);
            pendingFile = file;
            try {
                activity.startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + activity.getPackageName())));
            } catch (RuntimeException error) {
                forgetPermission(activity);
                throw new IOException("无法打开悬浮窗授权页", error);
            }
            return new JSONObject().put("needsPermission", true);
        }
        forgetPermission(activity);
        open(activity, file);
        return new JSONObject().put("needsPermission", false);
    }

    static void resumePermission(Activity activity) {
        if (permissionOwner.get() != activity) return;
        File file = pendingFile;
        forgetPermission(activity);
        if (file == null || BuildVersion.overlayForbidden(activity)) return;
        try {
            open(activity, file);
        } catch (IOException error) {
            Toast.makeText(activity, error.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    static void forgetPermission(Activity activity) {
        if (permissionOwner.get() != activity) return;
        permissionOwner.clear();
        pendingFile = null;
    }

    private static void open(Activity activity, File file) throws IOException {
        if (!file.isFile()) throw new IOException("脚本不存在：" + file.getName());
        // 换一个脚本时先停掉控制条上正在跑的那个，避免「标题是 A、跑的是 B」。
        // 这是内部清理，不是用户可见的「停止当前」入口（该按钮已移除）。
        if (scriptFile != null && !scriptFile.getPath().equals(file.getPath())) {
            stopCurrentScript();
        }
        scriptFile = file;
        appContext = activity.getApplicationContext();
        statusVisibleUntil = 0;
        install(appContext);
        setCollapsed(false);
        updateLabel();
    }

    private static void install(Context context) throws IOException {
        if (barView != null) return;
        windowManager = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        if (windowManager == null) throw new IOException("无法获取悬浮窗服务");

        LinearLayout panel = new LinearLayout(context) {
            @Override protected void onConfigurationChanged(Configuration configuration) {
                super.onConfigurationChanged(configuration);
                post(() -> { if (barView == this) resizeWindow(); });
            }
        };
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER_VERTICAL);
        panel.setPadding(dp(context, 8), dp(context, 6), dp(context, 8), dp(context, 6));
        panel.setElevation(dp(context, 8));
        LinearLayout headerView = new LinearLayout(context);
        headerView.setGravity(Gravity.CENTER_VERTICAL);
        panel.addView(headerView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        dragView = imageAction(context, R.drawable.ic_drag_handle_black_48dp, "拖动脚本控制条", null);
        dragView.setOnTouchListener(PocFloatingBar::dragBar);
        headerView.addView(dragView);

        titleView = new LinearLayout(context);
        titleView.setOrientation(LinearLayout.VERTICAL);
        titleView.setGravity(Gravity.CENTER_VERTICAL);
        titleView.setPadding(dp(context, 2), 0, dp(context, 4), 0);
        titleView.setOnTouchListener(PocFloatingBar::dragBar);
        headerView.addView(titleView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        labelView = new TextView(context);
        labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        labelView.setTypeface(null, Typeface.BOLD);
        labelView.setSingleLine();
        labelView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        titleView.addView(labelView);
        statusView = new TextView(context);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        statusView.setSingleLine();
        statusView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.addView(statusView);

        collapseView = new ChevronView(context);
        collapseView.setOnClickListener(view -> setCollapsed(!collapsed));
        collapseView.setOnTouchListener(PocFloatingBar::dragBar);
        collapseView.setLayoutParams(actionSize(context));
        headerView.addView(collapseView);

        actionRow = new LinearLayout(context);
        actionRow.setGravity(Gravity.CENTER_VERTICAL);
        actionRow.setPadding(0, dp(context, 4), 0, 0);
        panel.addView(actionRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        runView = new TextView(context);
        runView.setGravity(Gravity.CENTER);
        runView.setSingleLine();
        runView.setEllipsize(TextUtils.TruncateAt.END);
        runView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        runView.setTypeface(null, Typeface.BOLD);
        runView.setIncludeFontPadding(false);
        runView.setFocusable(true);
        runView.setOnClickListener(view -> toggleRun());
        LinearLayout.LayoutParams runParams = actionSize(context);
        runParams.width = 0;
        runParams.weight = 1;
        actionRow.addView(runView, runParams);

        editView = imageAction(context, R.drawable.ic_edit_white_24dp, "编辑当前脚本", view -> openEditor());
        logView = imageAction(context, R.drawable.ic_log_white_24dp, "查看运行日志", view -> openLog());
        closeView = imageAction(context, R.drawable.ic_close_gray600_48dp,
                "关闭控制条并停止当前脚本", view -> close());
        actionRow.addView(editView);
        actionRow.addView(logView);
        actionRow.addView(closeView);

        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                BuildVersion.overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                android.graphics.PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        if (Build.VERSION.SDK_INT >= 30) params.setFitInsetsTypes(0);
        params.x = prefs.getInt(KEY_X, dp(context, 24));
        params.y = prefs.getInt(KEY_Y, dp(context, 140));
        barView = panel;
        runState = new FloatingRunState();
        collapsed = false;
        AppThemeRepository themes = AppThemeRepository.get(context);
        AppThemeRepository.ThemeListener listener = ignored -> applyTheme();
        panel.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) { themes.addListener(listener); }
            @Override public void onViewDetachedFromWindow(View view) {
                themes.removeListener(listener);
                if (barView == panel) clearViews();
            }
        });
        try {
            applyCollapsed();
            applyTheme();
            resizeWindow();
            windowManager.addView(panel, params);
        } catch (RuntimeException error) {
            clearViews();
            throw new IOException("无法打开脚本控制条，请检查悬浮窗权限", error);
        }
    }

    private static LinearLayout.LayoutParams actionSize(Context context) {
        int size = dp(context, TARGET_DP);
        LinearLayout.LayoutParams result = new LinearLayout.LayoutParams(size, size);
        int margin = dp(context, ACTION_MARGIN_DP);
        result.setMargins(margin, 0, margin, 0);
        return result;
    }

    private static ImageView imageAction(Context context, int icon, String description,
                                         View.OnClickListener listener) {
        ImageView view = new ImageView(context);
        view.setImageResource(icon);
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int padding = dp(context, 12);
        view.setPadding(padding, padding, padding, padding);
        view.setContentDescription(description);
        view.setTooltipText(description);
        view.setLayoutParams(actionSize(context));
        if (listener != null) {
            view.setFocusable(true);
            view.setOnClickListener(listener);
        }
        return view;
    }

    private static boolean dragBar(View view, MotionEvent event) {
        if (params == null || windowManager == null || barView == null) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                touchDownX = event.getRawX();
                touchDownY = event.getRawY();
                startX = params.x;
                startY = params.y;
                dragging = false;
                return true;
            case MotionEvent.ACTION_MOVE: {
                int dx = Math.round(event.getRawX() - touchDownX);
                int dy = Math.round(event.getRawY() - touchDownY);
                if (!dragging && Math.max(Math.abs(dx), Math.abs(dy))
                        <= ViewConfiguration.get(view.getContext()).getScaledTouchSlop()) return true;
                dragging = true;
                params.x = startX + dx;
                params.y = startY + dy;
                updateWindowLayout();
                return true;
            }
            case MotionEvent.ACTION_UP:
                if (dragging) savePosition();
                else if (view.isClickable()) view.performClick();
                dragging = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                if (dragging) savePosition();
                dragging = false;
                return true;
            default:
                return false;
        }
    }

    private static Rect displayBounds() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                WindowMetrics metrics = windowManager.getCurrentWindowMetrics();
                Insets insets = metrics.getWindowInsets().getInsetsIgnoringVisibility(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                Rect bounds = metrics.getBounds();
                return new Rect(insets.left, insets.top, bounds.width() - insets.right,
                        bounds.height() - insets.bottom);
            } catch (RuntimeException error) {
                Log.w(TAG, "无法读取悬浮窗口安全区域", error);
            }
        }
        DisplayMetrics metrics = new DisplayMetrics();
        windowManager.getDefaultDisplay().getRealMetrics(metrics);
        return new Rect(0, 0, metrics.widthPixels, metrics.heightPixels);
    }

    private static void resizeWindow() {
        if (barView == null || params == null) return;
        safeBounds = displayBounds();
        int edge = dp(appContext, EDGE_DP);
        int width = dp(appContext, PANEL_WIDTH_DP);
        if (collapsed) {
            LinearLayout.LayoutParams arrow = (LinearLayout.LayoutParams) collapseView.getLayoutParams();
            width = arrow.width + arrow.leftMargin + arrow.rightMargin
                    + barView.getPaddingLeft() + barView.getPaddingRight();
        }
        params.width = Math.max(1, Math.min(width, safeBounds.width() - 2 * edge));
        barView.measure(View.MeasureSpec.makeMeasureSpec(params.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        params.height = barView.getMeasuredHeight();
        updateWindowLayout();
    }

    private static void updateWindowLayout() {
        if (barView == null || params == null || safeBounds == null) return;
        int edge = dp(appContext, EDGE_DP);
        int left = safeBounds.left + edge;
        int top = safeBounds.top + edge;
        params.x = Math.max(left, Math.min(params.x, safeBounds.right - edge - params.width));
        params.y = Math.max(top, Math.min(params.y, safeBounds.bottom - edge - params.height));
        if (barView.isAttachedToWindow()) {
            try {
                windowManager.updateViewLayout(barView, params);
            } catch (RuntimeException error) {
                Log.w(TAG, "无法调整脚本控制条", error);
            }
        }
    }

    private static void savePosition() {
        if (appContext == null || params == null) {
            return;
        }
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt(KEY_X, params.x).putInt(KEY_Y, params.y).apply();
    }

    /** 自绘的收起/展开 chevron：几何居中，不受字体基线影响。 */
    private static final class ChevronView extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean mCollapsed;

        ChevronView(Context context) {
            super(context);
            mPaint.setStyle(Paint.Style.STROKE);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mPaint.setStrokeJoin(Paint.Join.ROUND);
            mPaint.setStrokeWidth(2.1f * context.getResources().getDisplayMetrics().density);
        }

        void setColor(int color) {
            mPaint.setColor(color);
            invalidate();
        }

        void setCollapsed(boolean collapsed) {
            mCollapsed = collapsed;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float half = getWidth() * 0.19f;
            float top = getHeight() * 0.10f;
            float bottom = getHeight() * 0.10f;
            canvas.save();
            if (mCollapsed) {
                canvas.rotate(180f, cx, cy);
            }
            Path path = new Path();
            path.moveTo(cx - half, cy - top);
            path.lineTo(cx, cy + bottom);
            path.lineTo(cx + half, cy - top);
            canvas.drawPath(path, mPaint);
            canvas.restore();
        }
    }

    /**
     * ▶ 运行当前脚本：默认交给 {@link PocRuntime#runScript} 统一入口（:script / :native / 回退
     * 主进程都在这条路由里决定）。
     *
     * <p>以下两种保留 Phase0 的主进程引擎路径（由悬浮条自己持有 execution，用于 ● 运行状态显示）：
     * <ul>
     *   <li>{@code "auto";} 执行模式脚本且 AUTO 门控关闭
     *       （{@link PocRuntime#isAutoInScriptEnabled()} 默认 false；P1 验收后打开开关，
     *       auto 脚本也会和普通脚本一样交给 :script，远程自动化代理见 task-20）；</li>
     *   <li>{@link PocScriptHost#isEnabled()} 关闭（回退开关）。</li>
     * </ul>
     */
    private static void start() {
        statusVisibleUntil = 0L;
        if (scriptFile == null || !scriptFile.isFile()) {
            runState.startFailed();
            updateLabel("脚本不存在，请重新选择");
            return;
        }
        if (isRunning()) {
            // 已经在跑（宿主进程或旧的主进程执行对象）：重复点 ▶ 不重复启动。
            runState.launchReturned(true);
            updateLabel();
            return;
        }
        // A new run starts a new stop cycle; the previous stop's debounce must not block it.
        sLastStopAllAt = 0L;
        ownedToken = null;
        execution = null;
        // auto 脚本在 AUTO 门控关闭时仍留主进程；门控打开（P1 验收后）即和普通脚本一样走 :script。
        boolean autoStaysInMainProcess = PocRuntime.isAutoModeScript(scriptFile)
                && !PocRuntime.isAutoInScriptEnabled();
        if (PocScriptHost.isEnabled() && !autoStaysInMainProcess) {
            try {
                ownedToken = PocRuntime.runScript(appContext, scriptFile.getPath());
            } catch (Throwable error) {
                runState.startFailed();
                Log.w(TAG, "悬浮运行启动失败", error);
                updateLabel("启动失败：" + error.getMessage());
            } finally {
                runState.launchReturned(isRunning());
                updateLabel();
            }
            return;
        }
        // 旧路径：auto 脚本需要主进程 Accessibility；或 PocScriptHost 回退开关关闭。
        try {
            JavaScriptFileSource source = new JavaScriptFileSource(scriptFile);
            ExecutionConfig config = ExecutionConfig.getDefault();
            config.setWorkingDirectory(scriptFile.getParent() == null ? "" : scriptFile.getParent());
            execution = ScriptEngineService.getInstance().execute(source, config);
            if (execution == null) runState.startFailed();
            updateLabel();
        } catch (Throwable error) {
            runState.startFailed();
            Log.w(TAG, "悬浮运行启动失败", error);
            execution = null;
            updateLabel("启动失败：" + error.getMessage());
        } finally {
            runState.launchReturned(isRunning());
            updateLabel();
        }
    }

    /** 与通知/任务管理同源，含 :script/:native/Node 和主进程；不把旧 execution 引用当运行事实。 */
    private static boolean isRunning() {
        return HostScripts.runningNotificationTasks().length() > 0;
    }

    private static void toggleRun() {
        long now = android.os.SystemClock.elapsedRealtime();
        boolean displayedStop = runState.stopAction();
        runState.update(isRunning(), now);
        if (displayedStop != runState.stopAction()) { updateLabel(); return; }
        if (runState.stopAction()) {
            if (runState.beginStop(now)) stopAll();
        } else if (runState.beginStart(now)) start();
        updateLabel();
    }

    /** 换脚本和关闭时只停止本条启动的实例。同一路径还可能由编辑器、MCP 或定时任务运行。 */
    private static void stopCurrentScript() {
        String token = ownedToken;
        ownedToken = null;
        if (token != null) {
            try {
                PocRuntime.stopRunningTaskForNotification(token);
            } catch (Throwable error) {
                Log.w(TAG, "停止宿主进程脚本失败", error);
            }
        }
        ScriptExecution current = execution;
        execution = null;
        if (current != null) {
            try {
                if (!ScriptEngineService.getInstance().stopExecution(current) && current.getEngine() != null) {
                    current.getEngine().forceStop();
                }
            } catch (Throwable error) {
                Log.w(TAG, "悬浮运行停止失败", error);
            }
        }
        updateLabel();
    }

    /** ⏹ 停止全部：宿主进程（:script/:native）里的任务 + 旧主进程引擎任务一起停。 */
    /** task-165：悬浮条 ⏹ 1.2s 防抖，避免连点重复触发停止/通知栏反复刷新。 */
    private static long sLastStopAllAt;

    private static void stopAll() {
        long now = android.os.SystemClock.elapsedRealtime();
        if (now - sLastStopAllAt < 1200L) {
            return;
        }
        sLastStopAllAt = now;
        // task-165：统一停止入口（宿主进程 + 主进程 + Node UI overlay + 前台通知）。
        try {
            PocRuntime.stopAllScripts(appContext);
            ownedToken = null;
            execution = null;
            updateLabel();
        } catch (RuntimeException error) {
            Log.w(TAG, "悬浮运行停止失败", error);
            updateLabel("停止失败，请重试");
        }
    }

    /** task-166：调试广播复验悬浮菜单停止入口（仅 flutterPoc debug）。 */
    static void debugStopAll() {
        stopAll();
    }

    /** Resize the attached window, retaining the launch/stop state and its position. */
    private static void setCollapsed(boolean value) {
        if (barView == null || collapsed == value) return;
        collapsed = value;
        applyCollapsed();
        updateLabel();
        resizeWindow();
    }

    private static void applyCollapsed() {
        int optional = collapsed ? View.GONE : View.VISIBLE;
        dragView.setVisibility(optional);
        titleView.setVisibility(optional);
        actionRow.setVisibility(optional);
        collapseView.setCollapsed(collapsed);
        String description = collapsed ? "展开脚本控制条" : "收起脚本控制条";
        collapseView.setContentDescription(description);
        collapseView.setTooltipText(description);
    }

    /** 原厂控制条的 ✎：在原生 Ace 工作区打开当前脚本。 */
    private static void openEditor() {
        if (appContext == null || scriptFile == null) {
            return;
        }
        try {
            if (!scriptFile.isFile()) {
                updateLabel("脚本不存在，请重新选择");
                return;
            }
            File samples = SampleFiles.sampleRoot(appContext).getCanonicalFile();
            String asset = PocIntegration.bundledSampleAssetPath(appContext, samples, scriptFile);
            Intent intent = asset == null
                    ? ProCodeEditorActivity.intent(appContext, scriptFile)
                    : ProCodeEditorActivity.sampleIntent(appContext, scriptFile, asset);
            appContext.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable error) {
            Log.w(TAG, "打开编辑器失败", error);
            updateLabel("打开编辑器失败，请重试");
        }
    }

    /** Opens the same Flutter log page as the app toolbar. */
    private static void openLog() {
        if (appContext != null) com.jdkshen.aijspro.log.UnifiedLogNavigation.open(appContext);
    }

    private static void close() {
        stopCurrentScript();
        LinearLayout panel = barView;
        WindowManager manager = windowManager;
        clearViews();
        scriptFile = null;
        if (panel != null && manager != null) {
            try {
                manager.removeView(panel);
            } catch (RuntimeException error) {
                Log.w(TAG, "无法移除脚本控制条", error);
            }
        }
    }

    private static void clearViews() {
        MAIN.removeCallbacks(STATUS_TICK);
        barView = titleView = actionRow = null;
        labelView = statusView = runView = null;
        dragView = editView = logView = closeView = null;
        collapseView = null;
        windowManager = null;
        params = null;
        safeBounds = null;
        renderedStopAction = null;
    }

    private static void updateLabel() {
        updateLabel(null);
    }

    private static void applyTheme() {
        if (barView == null) return;
        Context context = barView.getContext();
        AppThemePalette colors = FloatingUiStyle.palette(context);
        barView.setBackground(FloatingUiStyle.inspectorPanel(context, 20));
        barView.setClipToOutline(true);
        labelView.setTextColor(colors.textPrimary);
        statusView.setTextColor(colors.textSecondary);
        dragView.setColorFilter(colors.textSecondary);
        collapseView.setColor(colors.textPrimary);
        int neutral = ColorUtils.setAlphaComponent(colors.textPrimary, 14);
        collapseView.setBackground(FloatingUiStyle.actionBackground(context, neutral, 14));
        for (ImageView action : new ImageView[]{editView, logView, closeView}) {
            action.setColorFilter(colors.textPrimary);
            action.setBackground(FloatingUiStyle.actionBackground(context, neutral, 14));
        }
        renderedStopAction = null;
        updateLabel();
    }

    private static void updateLabel(String status) {
        if (labelView == null || scriptFile == null) return;
        long now = android.os.SystemClock.elapsedRealtime();
        JSONArray tasks = HostScripts.runningNotificationTasks();
        boolean running = tasks.length() > 0;
        runState.update(running, now);
        MAIN.removeCallbacks(STATUS_TICK);
        MAIN.postDelayed(STATUS_TICK, runState.nextRefreshDelay(now));
        AppThemePalette colors = FloatingUiStyle.palette(labelView.getContext());
        boolean stop = runState.stopAction();
        if (renderedStopAction == null || renderedStopAction != stop) {
            renderRunAction(colors, stop);
            renderedStopAction = stop;
        }
        boolean enabled = runState.enabled(now);
        if (runView.isEnabled() != enabled) {
            runView.setEnabled(enabled);
            runView.setAlpha(enabled ? 1f : .6f);
        }

        setTextIfChanged(labelView, scriptFile.getName());
        if (status != null) {
            setTextIfChanged(statusView, status);
            statusView.setTextColor(colors.textSecondary);
            statusVisibleUntil = now + 8000L;
            return;
        }
        if (now < statusVisibleUntil) return;

        String currentStatus = null;
        for (int index = 0; index < tasks.length(); index++) {
            JSONObject task = tasks.optJSONObject(index);
            if (task != null && scriptFile.getPath().equals(task.optString("path"))) {
                switch (task.optString("state")) {
                    case "queued":
                    case "starting":
                        currentStatus = "当前脚本启动中";
                        break;
                    case "stopping":
                        currentStatus = "当前脚本停止中";
                        break;
                    default:
                        currentStatus = "当前脚本运行中";
                }
                break;
            }
        }
        setTextIfChanged(statusView, currentStatus != null ? currentStatus
                : running ? tasks.length() + " 个脚本运行中" : "待运行");
        statusView.setTextColor(currentStatus != null ? FloatingUiStyle.accentText(colors) : colors.textSecondary);
    }

    private static void renderRunAction(AppThemePalette colors, boolean stop) {
        Context context = runView.getContext();
        int fill = stop ? colors.danger : colors.accent;
        int onFill = FloatingUiStyle.onColor(fill);
        int iconResource = stop ? R.drawable.ic_stop_black_48dp : R.drawable.ic_play_arrow_white_48dp;
        Drawable icon = context.getDrawable(iconResource).mutate();
        icon.setTint(onFill);
        int iconSize = dp(context, 18);
        icon.setBounds(0, 0, iconSize, iconSize);
        runView.setCompoundDrawablesRelative(icon, null, null, null);
        runView.setCompoundDrawablePadding(dp(context, 4));
        int padding = dp(context, 9);
        runView.setPadding(padding, 0, padding, 0);
        runView.setText(stop ? "停止全部" : "运行");
        runView.setTextColor(onFill);
        runView.setBackground(FloatingUiStyle.actionBackground(context, fill, 14));
        String description = stop ? "停止全部脚本" : "运行当前脚本";
        runView.setContentDescription(description);
        runView.setTooltipText(description);
    }

    private static void setTextIfChanged(TextView view, String text) {
        if (!TextUtils.equals(view.getText(), text)) view.setText(text);
    }

    private static int dp(Context context, int value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                context.getResources().getDisplayMetrics()));
    }

    /** 系统版本兼容的小工具，避免在布局代码里散落 Build 判断。 */
    static final class BuildVersion {
        static boolean overlayForbidden(Context context) {
            return android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M
                    && !Settings.canDrawOverlays(context);
        }

        static int overlayType() {
            return android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_PHONE;
        }
    }
}
