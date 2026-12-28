package com.stardust.autojs.runtime.api;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Outline;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.ViewOutlineProvider;
import android.view.animation.PathInterpolator;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.os.Build;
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

import androidx.core.graphics.ColorUtils;

import com.stardust.autojs.R;
import com.stardust.enhancedfloaty.util.WindowTypeCompat;

import java.io.IOException;

/**
 * One window layout for the host launcher and the display-bound / standalone controllers.
 * The owner supplies the display context and actions. No execution or Activity is shared.
 * All methods run on the main looper.
 */
public abstract class ScriptControllerBar {
    private static final String TAG = "ScriptControllerBar";
    private final Context visual;
    private final boolean workspace;
    private final boolean stopAll;
    private final String positionKey;
    private int textSecondary;
    private boolean dark;
    private Boolean renderedStopAction;
    private int runAccent;
    private int surface;
    private int danger;
    private ImageView runView, hostedView;
    private boolean added;
    private boolean disposed;
    protected boolean collapsed;
    protected LinearLayout barView;
    private LinearLayout actionRow, titleView;
    private static final int TARGET_DP = 48;
    private static final int EDGE_DP = 8;
    private ValueAnimator foldAnimator;
    private float foldFraction;
    private int collapsedWidth;
    private WindowManager windowManager;
    private ImageView dragView, editView, logView, closeView;
    private TextView labelView, statusView;
    private ChevronView collapseView;
    private WindowManager.LayoutParams params;
    private Rect safeBounds;
    private float touchDownX;
    private float touchDownY;
    private int startX;
    private int startY;
    private boolean dragging;

    protected ScriptControllerBar(Context visual, boolean workspace, boolean stopAll, String positionKey) {
        this.visual = visual;
        this.workspace = workspace;
        this.stopAll = stopAll;
        this.positionKey = positionKey;
    }

    protected abstract void toggleRun();
    protected abstract void openLog();
    protected abstract void closeFromButton();
    protected abstract void onBarDetached();
    protected abstract void updateLabel();
    protected abstract void applyTheme();
    protected void onBarAttached() { }
    protected void launchHosted(View button) { }
    protected void openEditor() { }

    private int panelWidthDp() { return workspace ? 224 : 180; }

    protected final boolean transitioning() { return foldAnimator != null; }

    protected final void installBar(int offsetDp) throws IOException {
        Context context = visual;
        if (barView != null) return;
        windowManager = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
        if (windowManager == null) throw new IOException("无法获取悬浮窗服务");

        LinearLayout panel = new LinearLayout(context) {
            @Override protected void onConfigurationChanged(Configuration configuration) {
                super.onConfigurationChanged(configuration);
                post(() -> {
                    if (barView != this) return;
                    applyTheme();
                    if (foldAnimator != null) foldAnimator.end();
                    resizeWindow();
                });
            }
        };
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER_VERTICAL);
        panel.setPadding(dp(context, 4), dp(context, 4), dp(context, 4), dp(context, 4));
        panel.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        // Animate only the visible bounds. Resize WindowManager once per transition.
        panel.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline outline) {
                int w = v.getWidth(), h = v.getHeight();
                if (w == 0 || h == 0) return;
                float fraction = w <= collapsedWidth ? 1f : foldFraction;
                int left = Math.max(0, Math.round((w - collapsedWidth) * fraction));
                int bottom = Math.round(h + (collapsedWidth - h) * fraction);
                float radius = dp(context, 21) * (1f - fraction) + collapsedWidth * .5f * fraction;
                outline.setRoundRect(left, 0, w, bottom, radius);
            }
        });
        panel.setElevation(dp(context, 8));
        LinearLayout headerView = new LinearLayout(context) {
            private final Rect hit = new Rect();
            private View handle;

            @Override public boolean dispatchTouchEvent(MotionEvent event) {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    handle = null;
                    for (int i = 0; i < getChildCount(); i++) {
                        View child = getChildAt(i);
                        if (child == hostedView || child.getVisibility() != View.VISIBLE) continue;
                        if (foldAnimator != null && child != collapseView) continue;
                        child.getHitRect(hit);
                        if (hit.contains((int) event.getX(), (int) event.getY())) {
                            handle = child;
                            break;
                        }
                    }
                }
                // Keep a single drag owner even if the pointer crosses the hosted-run button.
                if (handle == null) return foldAnimator != null || super.dispatchTouchEvent(event);
                View target = handle;
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) handle = null;
                return dragBar(target, event);
            }
        };
        headerView.setGravity(Gravity.CENTER_VERTICAL);
        panel.addView(headerView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        dragView = imageAction(context, R.drawable.ic_script_bar_handle, "拖动脚本控制条", null);
        headerView.addView(dragView);

        titleView = new LinearLayout(context);
        titleView.setOrientation(LinearLayout.VERTICAL);
        titleView.setGravity(Gravity.CENTER_VERTICAL);
        titleView.setPadding(dp(context, 5), 0, dp(context, 2), 0);
        headerView.addView(titleView, new LinearLayout.LayoutParams(
                0, dp(context, TARGET_DP), 1));
        labelView = new TextView(context);
        labelView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        labelView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        labelView.setIncludeFontPadding(false);
        labelView.setSingleLine();
        labelView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        titleView.addView(labelView);
        statusView = new TextView(context);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        statusView.setSingleLine();
        statusView.setIncludeFontPadding(false);
        statusView.setCompoundDrawablePadding(dp(context, 4));
        statusView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.addView(statusView);

        hostedView = imageAction(context, R.drawable.ic_script_bar_host, "托管运行", null);
        hostedView.setFocusable(true);
        if (workspace) hostedView.setOnClickListener(this::launchHosted);
        if (workspace) headerView.addView(hostedView);

        collapseView = new ChevronView(context);
        collapseView.setOnClickListener(view -> setCollapsed(!collapsed));
        collapseView.setLayoutParams(actionSize(context));
        headerView.addView(collapseView);

        actionRow = new LinearLayout(context) {
            @Override public boolean dispatchTouchEvent(MotionEvent event) {
                return foldAnimator != null || super.dispatchTouchEvent(event);
            }
        };
        actionRow.setGravity(Gravity.CENTER_VERTICAL);
        actionRow.setPadding(0, dp(context, 2), 0, 0);
        panel.addView(actionRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        runView = imageAction(context, R.drawable.ic_script_bar_play, "运行当前脚本", view -> toggleRun());
        editView = imageAction(context, R.drawable.ic_script_bar_edit, "编辑当前脚本", view -> openEditor());
        logView = imageAction(context, R.drawable.ic_script_bar_log, "查看运行日志", view -> openLog());
        closeView = imageAction(context, R.drawable.ic_script_bar_exit,
                "关闭控制条并停止本条启动的普通脚本", view -> closeFromButton());
        for (ImageView action : new ImageView[]{runView, editView, logView, closeView}) {
            if (!workspace && action == editView) continue;
            actionRow.addView(action, new LinearLayout.LayoutParams(0, dp(context, TARGET_DP), 1f));
        }

        SharedPreferences prefs = context.getSharedPreferences("flutter-glass", Context.MODE_PRIVATE);
        params = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowTypeCompat.getWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                android.graphics.PixelFormat.TRANSLUCENT);
        // x is an absolute display coordinate, persisted in the same space as MotionEvent.getRawX().
        params.gravity = Gravity.TOP | Gravity.LEFT;
        // The fold animation already moves the left edge. Animating the new window
        // origin again makes the arrow jump away from its touch target on resize.
        if (Build.VERSION.SDK_INT >= 34) params.setCanPlayMoveAnimation(false);
        if (Build.VERSION.SDK_INT >= 30) params.setFitInsetsTypes(0);
        params.x = prefs.getInt(positionKey + ".x", dp(context, 24));
        params.y = prefs.getInt(positionKey + ".y", dp(context, workspace ? 140 : 64));
        params.y += dp(context, offsetDp);
        params.setTitle("脚本控制器");
        panel.setId(R.id.controller_root);
        labelView.setId(R.id.controller_title);
        runView.setId(R.id.controller_toggle);
        logView.setId(R.id.controller_log);
        closeView.setId(R.id.controller_close);
        barView = panel;
        collapsed = false;
        panel.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {
                if (!disposed) onBarAttached();
            }

            @Override public void onViewDetachedFromWindow(View view) {
                if (view == barView) onBarDetached();
            }
        });
        try {
            applyCollapsed();
            applyTheme();
            resizeWindow();
            windowManager.addView(panel, params);
            added = !disposed;
        } catch (RuntimeException error) {
            throw new IOException("无法打开脚本控制条，请检查悬浮窗权限", error);
        }
    }

    private static LinearLayout.LayoutParams actionSize(Context context) {
        int size = dp(context, TARGET_DP);
        LinearLayout.LayoutParams result = new LinearLayout.LayoutParams(size, size);
        return result;
    }

    private static ImageView imageAction(Context context, int icon, String description,
                                         View.OnClickListener listener) {
        ImageView view = new ImageView(context);
        view.setImageResource(icon);
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int padding = dp(context, 11);
        view.setPadding(padding, padding, padding, padding);
        view.setContentDescription(description);
        if (Build.VERSION.SDK_INT >= 26) view.setTooltipText(description);
        view.setLayoutParams(actionSize(context));
        if (listener != null) {
            view.setFocusable(true);
            view.setOnClickListener(listener);
        }
        return view;
    }

    private boolean dragBar(View view, MotionEvent event) {
        if (params == null || windowManager == null || barView == null) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                view.setPressed(true);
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
                view.setPressed(false);
                dragging = true;
                params.x = startX + dx;
                params.y = startY + dy;
                updateWindowLayout();
                return true;
            }
            case MotionEvent.ACTION_UP:
                view.setPressed(false);
                if (dragging) savePosition();
                else if (view.isClickable()) view.performClick();
                dragging = false;
                return true;
            case MotionEvent.ACTION_CANCEL:
                view.setPressed(false);
                if (dragging) savePosition();
                dragging = false;
                return true;
            default:
                return false;
        }
    }

    private Rect displayBounds() {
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

    private void resizeWindow() {
        if (barView == null || params == null) return;
        safeBounds = displayBounds();
        int edge = dp(visual, EDGE_DP);
        int width = dp(visual, panelWidthDp());
        int oldWidth = params.width;
        int available = Math.max(1, safeBounds.width() - 2 * edge);
        int button = Math.min(dp(visual, TARGET_DP),
                Math.max(1, (available - barView.getPaddingLeft() - barView.getPaddingRight()) / (workspace ? 4 : 3)));
        for (View handle : new View[]{dragView, hostedView, collapseView}) {
            LinearLayout.LayoutParams slot = (LinearLayout.LayoutParams) handle.getLayoutParams();
            int wanted = handle == hostedView ? Math.min(button, dp(visual, 36)) : button;
            if (slot.width != wanted) {
                slot.width = wanted;
                handle.setLayoutParams(slot);
            }
        }
        collapsedWidth = button + barView.getPaddingLeft() + barView.getPaddingRight();
        if (collapsed) {
            LinearLayout.LayoutParams arrow = (LinearLayout.LayoutParams) collapseView.getLayoutParams();
            width = arrow.width + arrow.leftMargin + arrow.rightMargin
                    + barView.getPaddingLeft() + barView.getPaddingRight();
        }
        params.width = Math.min(width, available);
        // The arrow stays under the finger when the panel changes size.
        if (oldWidth > 0) params.x += oldWidth - params.width;
        barView.measure(View.MeasureSpec.makeMeasureSpec(params.width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        params.height = barView.getMeasuredHeight();
        barView.invalidateOutline();
        updateWindowLayout();
    }

    private void updateWindowLayout() {
        if (barView == null || params == null || safeBounds == null) return;
        int edge = dp(visual, EDGE_DP);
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

    private void savePosition() {
        if (params == null) {
            return;
        }
        int x = params.x;
        if (collapsed && safeBounds != null) {
            int width = Math.min(dp(visual, panelWidthDp()), safeBounds.width() - 2 * dp(visual, EDGE_DP));
            x += params.width - width;
        }
        visual.getSharedPreferences("flutter-glass", Context.MODE_PRIVATE).edit()
                .putInt(positionKey + ".x", x).putInt(positionKey + ".y", params.y).apply();
    }

    /** 自绘的收起/展开 chevron：几何居中，不受字体基线影响。 */
    private static final class ChevronView extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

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

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float half = getWidth() * 0.19f;
            float top = getHeight() * 0.10f;
            float bottom = getHeight() * 0.10f;
            path.rewind();
            path.moveTo(cx - half, cy - top);
            path.lineTo(cx, cy + bottom);
            path.lineTo(cx + half, cy - top);
            canvas.drawPath(path, mPaint);
        }
    }

    protected final void setCollapsed(boolean value) {
        if (barView == null || collapsed == value) return;
        // A second tap on the stationary arrow reverses the current transition.
        // Do not finish the old animation: its listener would resize the window twice.
        float from = foldFraction;
        if (foldAnimator != null) {
            ValueAnimator previous = foldAnimator;
            foldAnimator = null;
            previous.cancel();
        }
        if (disposed || barView == null) return;
        collapsed = value;
        if (!barView.isAttachedToWindow() || !barView.isLaidOut() || (Build.VERSION.SDK_INT >= 26 && !ValueAnimator.areAnimatorsEnabled())) {
            applyCollapsed();
            resizeWindow();
            updateLabel();
            return;
        }
        // The same overlay stays attached. Do not run ChangeBounds on a detached WindowId.
        if (!value) {
            applyCollapsed();
            resizeWindow();
            paintFold(from);
        }
        float to = value ? 1f : 0f;
        ValueAnimator animator = ValueAnimator.ofFloat(from, to);
        foldAnimator = animator;
        animator.setDuration(Math.max(1, Math.round(260 * Math.abs(to - from))));
        animator.setInterpolator(new PathInterpolator(.22f, 0f, .18f, 1f));
        animator.addUpdateListener(a -> paintFold((float) a.getAnimatedValue()));
        animator.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (foldAnimator != animation) return;
                foldAnimator = null;
                if (disposed || barView == null) return;
                applyCollapsed();
                if (collapsed) resizeWindow();
                updateLabel();
            }
        });
        animator.start();
    }

    private void paintFold(float fraction) {
        foldFraction = fraction;
        collapseView.setRotation(180f * fraction);
        float fade = Math.max(0f, 1f - fraction * 1.75f);
        titleView.setAlpha(fade);
        dragView.setAlpha(fade);
        hostedView.setAlpha(fade * (hostedView.isEnabled() ? 1f : .6f));
        actionRow.setAlpha(fade);
        actionRow.setTranslationY(-dp(visual, 6) * fraction);
        barView.invalidateOutline();
    }

    private void applyCollapsed() {
        int optional = collapsed ? View.GONE : View.VISIBLE;
        dragView.setVisibility(optional);
        titleView.setVisibility(optional);
        hostedView.setVisibility(optional);
        actionRow.setVisibility(optional);
        paintFold(collapsed ? 1f : 0f);
        String description = collapsed ? "展开脚本控制条" : "收起脚本控制条";
        collapseView.setContentDescription(description);
        if (Build.VERSION.SDK_INT >= 26) collapseView.setTooltipText(description);
    }

    public static int controllerAccent(boolean dark) { return dark ? 0xff78ddcf : 0xff006b63; }

    protected final void paintTheme(boolean isDark) {
        if (barView == null) return;
        Context context = barView.getContext();
        dark = isDark;
        surface = dark ? 0xff191b24 : 0xffffffff;
        int textPrimary = dark ? 0xfff4f4fc : 0xff1c1e2a;
        textSecondary = dark ? 0xffbac0d0 : 0xff505365;
        danger = dark ? 0xffffaeb3 : 0xffa1273e;
        runAccent = controllerAccent(dark);
        GradientDrawable panel = new GradientDrawable();
        panel.setColor(ColorUtils.setAlphaComponent(surface, 246));
        panel.setCornerRadius(dp(context, 21));
        panel.setStroke(Math.max(1, Math.round(context.getResources().getDisplayMetrics().density * .7f)),
                ColorUtils.setAlphaComponent(textPrimary, dark ? 58 : 42));
        barView.setBackground(panel);
        barView.setClipToOutline(true);
        labelView.setTextColor(textPrimary);
        statusView.setTextColor(textSecondary);
        int neutral = ColorUtils.blendARGB(surface, textPrimary, dark ? .105f : .077f);
        for (ImageView action : new ImageView[]{dragView, editView, logView, closeView}) {
            action.setColorFilter(action == logView ? (dark ? 0xffadcaff : 0xff395885) : textPrimary);
            action.setBackground(disc(context, neutral, textPrimary));
        }
        hostedView.setColorFilter(textSecondary);
        hostedView.setPadding(dp(context, 7), dp(context, 13), dp(context, 7), dp(context, 13));
        hostedView.setBackground(disc(context, 0, textSecondary));
        collapseView.setColor(runAccent);
        collapseView.setBackground(disc(context, ColorUtils.blendARGB(surface, runAccent, .14f), runAccent));
        renderedStopAction = null;
    }

    protected final void render(String name, String state, boolean stop, boolean enabled, boolean highlight) {
        if (disposed || barView == null) return;
        if (renderedStopAction == null || renderedStopAction != stop) {
            renderRunAction(stop);
            renderedStopAction = stop;
        }
        if (hostedView.isEnabled() != enabled) {
            hostedView.setEnabled(enabled);
            hostedView.setAlpha(enabled ? 1f : .6f);
        }
        if (runView.isEnabled() != enabled) {
            runView.setEnabled(enabled);
            runView.setAlpha(enabled ? 1f : .6f);
        }
        setTextIfChanged(labelView, name);
        if (state != null) {
            setTextIfChanged(statusView, state);
            statusView.setTextColor(highlight ? runAccent : textSecondary);
        }
    }

    /** Equal tap cells, circular ink even when a narrow display changes the available width. */
    private static RippleDrawable disc(Context context, int fill, int ink) {
        GradientDrawable face = new GradientDrawable();
        face.setShape(GradientDrawable.OVAL);
        face.setColor(fill);
        int size = dp(context, TARGET_DP) - dp(context, 2);
        face.setSize(size, size);
        android.graphics.drawable.LayerDrawable centered =
                new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{face});
        if (Build.VERSION.SDK_INT >= 23) centered.setLayerGravity(0, Gravity.CENTER);
        return new RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(ink, 45)), centered, null);
    }

    private void renderRunAction(boolean stop) {
        Context context = runView.getContext();
        int ink = stop ? danger : runAccent;
        int fill = ColorUtils.blendARGB(surface, ink, dark ? .20f : .15f);
        runView.setImageResource(stop ? R.drawable.ic_script_bar_stop : R.drawable.ic_script_bar_play);
        runView.setColorFilter(ink);
        runView.setBackground(disc(context, fill, ink));
        String description = stop ? (stopAll ? "停止全部脚本" : "停止当前脚本") : "运行当前脚本";
        runView.setContentDescription(description);
        if (Build.VERSION.SDK_INT >= 26) runView.setTooltipText(description);
        GradientDrawable dot = new GradientDrawable();
        dot.setColor(stop ? runAccent : textSecondary);
        dot.setShape(GradientDrawable.OVAL);
        dot.setBounds(0, 0, dp(context, 5), dp(context, 5));
        statusView.setCompoundDrawablesRelative(dot, null, null, null);
    }

    private static void setTextIfChanged(TextView view, String text) {
        if (!TextUtils.equals(view.getText(), text)) view.setText(text);
    }

    private static int dp(Context context, int value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                context.getResources().getDisplayMetrics()));
    }

    protected final void disposeBar(boolean removeWindow) {
        if (disposed) return;
        disposed = true;
        if (foldAnimator != null) foldAnimator.cancel();
        LinearLayout panel = barView;
        WindowManager manager = windowManager;
        barView = titleView = actionRow = null;
        labelView = statusView = null;
        runView = hostedView = null;
        dragView = editView = logView = closeView = null;
        collapseView = null;
        windowManager = null;
        params = null;
        safeBounds = null;
        if (removeWindow && panel != null && manager != null && (added || panel.isAttachedToWindow())) {
            try {
                manager.removeViewImmediate(panel);
            } catch (RuntimeException error) {
                Log.w(TAG, "无法移除脚本控制条", error);
            }
        }
    }
}
