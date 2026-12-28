package com.jdkshen.aijspro.ui.floating;

import android.animation.ValueAnimator;
import android.content.ComponentCallbacks;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.preference.PreferenceManager;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.view.animation.DecelerateInterpolator;

import com.jdkshen.aijspro.R;
import com.jdkshen.aijspro.engine.NodeUiRenderService;
import com.stardust.enhancedfloaty.FloatyService;
import com.stardust.enhancedfloaty.FloatyWindow;

import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;

public class CircularMenuWindow extends FloatyWindow {
    private static final String TAG = "CircularMenuWindow";
    private static final String KEY_POSITION_X = CircularMenuWindow.class.getName() + ".position.x";
    private static final String KEY_POSITION_Y = CircularMenuWindow.class.getName() + ".position.y";
    private static final String KEY_DOCK_RIGHT = CircularMenuWindow.class.getName() + ".dockRight";
    private static final long RELEASE_SNAP_MS = 180L;
    private static final long HIDE_DELAY_MS = 2000L;
    private static final long HIDE_DURATION_MS = 300L;
    private static final float HIDDEN_ALPHA = 0.55f;
    private static volatile java.lang.ref.WeakReference<CircularMenuWindow> nodeOverlayMenuOwner =
            new java.lang.ref.WeakReference<>(null);

    private final Context context;
    private final CircularMenuFloaty floaty;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable hideWhenIdle = () -> {
        if (canHide()) animateDock(true, HIDE_DURATION_MS);
    };
    private final ComponentCallbacks displayChanges = new ComponentCallbacks() {
        @Override public void onConfigurationChanged(Configuration configuration) {
            main.post(CircularMenuWindow.this::repositionForDisplay);
        }

        @Override public void onLowMemory() { }
    };
    private View ball;
    private CircularActionMenu menu;
    private WindowManager.LayoutParams ballParams;
    private WindowManager.LayoutParams menuParams;
    private View.OnClickListener ballClick;
    private Runnable onClose;
    private ValueAnimator ballAnimator;
    private int screenWidth;
    private int safeTop;
    private int safeBottom;
    private int ballWidth;
    private int ballHeight;
    private int touchSlop;
    private int toolHolds;
    private int touchStartX;
    private int touchStartY;
    private float rawStartX;
    private float rawStartY;
    private boolean dockRight;
    private boolean pressed;
    private boolean dragging;
    private boolean multiTouch;
    private boolean temporarilyHidden;
    private boolean callbacksRegistered;
    private boolean closed;

    public CircularMenuWindow(Context context, CircularMenuFloaty floaty) {
        this.context = context;
        this.floaty = floaty;
    }

    @Override protected void onCreateWindow(Context service, WindowManager manager) {
        if (closed) return;
        updateDisplayBounds();
        menu = floaty.inflateMenuItems(service, this);
        ball = floaty.inflateActionView(service, this);
        ball.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        ballWidth = Math.max(1, ball.getMeasuredWidth());
        ballHeight = Math.max(1, ball.getMeasuredHeight());
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();

        menuParams = createParams(1, 1, false);
        menuParams.setTitle("AI.js Pro radial menu");
        menuParams.flags |= WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
        ballParams = createParams(ballWidth, ballHeight, !temporarilyHidden);
        ballParams.setTitle("AI.js Pro floating ball");
        SharedPreferences preferences = PreferenceManager.getDefaultSharedPreferences(context);
        dockRight = preferences.getBoolean(KEY_DOCK_RIGHT,
                preferences.getInt(KEY_POSITION_X, 0) > screenWidth / 2);
        ballParams.x = dockX(false);
        ballParams.y = clampBallY(preferences.getInt(KEY_POSITION_Y, (safeTop + safeBottom - ballHeight) / 2));

        ball.setContentDescription(context.getString(R.string.text_floating_ball_menu));
        ball.setVisibility(temporarilyHidden ? View.INVISIBLE : View.VISIBLE);
        ball.setOnClickListener(this::onBallClick);
        ball.setOnTouchListener(this::handleBallTouch);
        menu.setTransitionListeners(() -> setTouchable(menu, menuParams, !temporarilyHidden), () -> {
            setNodeOverlayMenuExpanded(false);
            scheduleIdleHide();
        });
        menu.setOnOutsideTouch(this::collapse);

        manager.addView(menu, menuParams);
        manager.addView(ball, ballParams);
        if (Build.VERSION.SDK_INT >= 29) {
            // The exposed half of the ball can lie entirely inside Android's back
            // gesture strip. Reserve just the handle, not the rest of the edge.
            ball.setSystemGestureExclusionRects(Collections.singletonList(
                    new Rect(0, 0, ballWidth, ballHeight)));
        }
        context.getApplicationContext().registerComponentCallbacks(displayChanges);
        callbacksRegistered = true;
        scheduleIdleHide();
    }

    @Override protected View onCreateView(Context context) { return null; }

    @Override protected WindowManager.LayoutParams onCreateWindowLayoutParams() { return null; }

    private WindowManager.LayoutParams createParams(int width, int height, boolean touchable) {
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
        if (!touchable) flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        WindowManager.LayoutParams params = new WindowManager.LayoutParams(width, height,
                FloatyWindowManger.getWindowType(), flags, PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        if (Build.VERSION.SDK_INT >= 28) {
            params.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        if (Build.VERSION.SDK_INT >= 30) params.setFitInsetsTypes(0);
        return params;
    }

    private void updateDisplayBounds() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowMetrics metrics = getWindowManager().getCurrentWindowMetrics();
            Insets bars = metrics.getWindowInsets().getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            screenWidth = metrics.getBounds().width();
            safeTop = bars.top;
            safeBottom = Math.max(safeTop + 1, metrics.getBounds().height() - bars.bottom);
        } else {
            Point size = new Point();
            getWindowManager().getDefaultDisplay().getRealSize(size);
            screenWidth = size.x;
            safeTop = androidDimension("status_bar_height");
            safeBottom = Math.max(safeTop + 1, size.y - androidDimension("navigation_bar_height"));
        }
    }

    private int androidDimension(String name) {
        int id = context.getResources().getIdentifier(name, "dimen", "android");
        return id == 0 ? 0 : context.getResources().getDimensionPixelSize(id);
    }

    private void repositionForDisplay() {
        if (closed || ball == null) return;
        cancelBallAnimation();
        closeFanImmediately();
        pressed = dragging = false;
        ball.setPressed(false);
        updateDisplayBounds();
        updateBallPosition(dockX(false), clampBallY(ballParams.y));
        ball.setAlpha(1f);
        scheduleIdleHide();
    }

    public void setOnActionViewClickListener(View.OnClickListener listener) {
        ballClick = listener;
    }

    private void onBallClick(View view) {
        if (closed || temporarilyHidden) return;
        revealBall();
        if (ballClick != null) ballClick.onClick(view);
        else if (isExpanded()) collapse();
        else expand();
        scheduleIdleHide();
    }

    private boolean handleBallTouch(View view, MotionEvent event) {
        if (closed || temporarilyHidden) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                pressed = true;
                dragging = false;
                multiTouch = false;
                view.setPressed(true);
                main.removeCallbacks(hideWhenIdle);
                cancelBallAnimation();
                ball.setAlpha(1f);
                touchStartX = visibleBallX(ballParams.x);
                touchStartY = ballParams.y;
                rawStartX = event.getRawX();
                rawStartY = event.getRawY();
                return true;
            case MotionEvent.ACTION_MOVE:
                updateDrag(view, event);
                return true;
            case MotionEvent.ACTION_UP:
                // A fast drag can end beyond the last MOVE, or even deliver only DOWN/UP.
                updateDrag(view, event);
                boolean tap = pressed && !dragging && !multiTouch
                        && event.getEventTime() - event.getDownTime() < ViewConfiguration.getLongPressTimeout();
                finishTouch(view, tap);
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
                multiTouch = true;
                view.setPressed(false);
                return true;
            case MotionEvent.ACTION_CANCEL:
                finishTouch(view, false);
                return true;
            default:
                return true;
        }
    }

    private void updateDrag(View view, MotionEvent event) {
        if (!pressed || multiTouch) return;
        float dx = event.getRawX() - rawStartX;
        float dy = event.getRawY() - rawStartY;
        if (!dragging) {
            if (Math.abs(dx) <= touchSlop && Math.abs(dy) <= touchSlop) return;
            dragging = true;
            view.setPressed(false);
            closeFanImmediately();
        }
        updateBallPosition(visibleBallX(touchStartX + Math.round(dx)),
                clampBallY(touchStartY + Math.round(dy)));
    }

    private void finishTouch(View view, boolean tap) {
        if (!pressed) return;
        pressed = dragging = false;
        view.setPressed(false);
        if (tap) {
            view.performClick();
        } else if (!menu.isShowingFan()) {
            // A tool can require a fully visible ball, but must not delay edge docking.
            dockRight = RadialMenuGeometry.nearestEdgeIsRight(screenWidth, ballWidth, ballParams.x);
            animateDock(canHide(), RELEASE_SNAP_MS);
        }
    }

    public void expand() {
        if (closed || temporarilyHidden || ball == null || menu.isExpanded()) return;
        revealBall();
        boolean inwardRight = ballParams.x + ballWidth / 2 < screenWidth / 2;
        RadialMenuGeometry fan = RadialMenuGeometry.fit(screenWidth, safeTop, safeBottom,
                ballParams.x + ballWidth / 2, ballParams.y + ballHeight / 2, inwardRight,
                ballWidth, menu.getRadius(), menu.getArc(), menu.getChildCount());
        menuParams.x = fan.left;
        menuParams.y = fan.top;
        menuParams.width = fan.width;
        menuParams.height = fan.height;
        updateLayout(menu, menuParams);
        setNodeOverlayMenuExpanded(true);
        menu.expand(fan, ballWidth);
    }

    public void collapse() {
        if (menu == null || !menu.isExpanded()) return;
        setTouchable(menu, menuParams, false);
        menu.collapse();
    }

    public boolean isExpanded() { return menu != null && menu.isExpanded(); }

    public static boolean isNodeOverlayMenuExpanded() { return nodeOverlayMenuOwner.get() != null; }

    private void setNodeOverlayMenuExpanded(boolean expanded) {
        if (expanded) {
            boolean wasOpen = nodeOverlayMenuOwner.get() != null;
            nodeOverlayMenuOwner = new java.lang.ref.WeakReference<>(this);
            if (!wasOpen) setNodeOverlaysTouchable(false);
        } else if (nodeOverlayMenuOwner.get() == this) {
            nodeOverlayMenuOwner.clear();
            setNodeOverlaysTouchable(true);
        }
    }

    private void setNodeOverlaysTouchable(boolean touchable) {
        try {
            NodeUiRenderService.setOverlaysTouchable(context, touchable);
        } catch (SecurityException error) {
            Log.w(TAG, "Could not update Node overlay touch state", error);
        }
    }

    /**
     * Keeps the ball available while a tool is open. The returned release is safe to call
     * from a dismiss listener, an asynchronous callback, or both.
     */
    public Runnable holdOpen() {
        runOnMain(() -> {
            if (closed) return;
            toolHolds++;
            revealBall();
        });
        AtomicBoolean released = new AtomicBoolean();
        return () -> {
            if (!released.compareAndSet(false, true)) return;
            runOnMain(() -> {
                if (closed) return;
                toolHolds = Math.max(0, toolHolds - 1);
                scheduleIdleHide();
            });
        };
    }

    private void runOnMain(Runnable operation) {
        if (Looper.myLooper() == Looper.getMainLooper()) operation.run();
        else main.post(operation);
    }

    private boolean canHide() {
        return ball != null && !closed && !temporarilyHidden && !pressed && toolHolds == 0
                && !menu.isShowingFan();
    }

    private void scheduleIdleHide() {
        main.removeCallbacks(hideWhenIdle);
        if (canHide()) main.postDelayed(hideWhenIdle, HIDE_DELAY_MS);
    }

    private void revealBall() {
        main.removeCallbacks(hideWhenIdle);
        cancelBallAnimation();
        if (ball == null || temporarilyHidden) return;
        updateBallPosition(visibleBallX(ballParams.x), ballParams.y);
        ball.setAlpha(1f);
    }

    private void animateDock(boolean hidden, long duration) {
        cancelBallAnimation();
        int start = ballParams.x;
        int target = dockX(hidden);
        float startAlpha = ball.getAlpha();
        float targetAlpha = hidden ? HIDDEN_ALPHA : 1f;
        if (start == target && startAlpha == targetAlpha) return;
        if (!ValueAnimator.areAnimatorsEnabled()) {
            updateBallPosition(target, ballParams.y);
            ball.setAlpha(targetAlpha);
            return;
        }
        ballAnimator = ValueAnimator.ofFloat(0f, 1f);
        ballAnimator.setDuration(duration);
        ballAnimator.setInterpolator(new DecelerateInterpolator());
        ballAnimator.addUpdateListener(animation -> {
            float fraction = (float) animation.getAnimatedValue();
            updateBallPosition(Math.round(start + (target - start) * fraction), ballParams.y);
            ball.setAlpha(startAlpha + (targetAlpha - startAlpha) * fraction);
        });
        ballAnimator.start();
    }

    private void cancelBallAnimation() {
        if (ballAnimator == null) return;
        ballAnimator.removeAllUpdateListeners();
        ballAnimator.cancel();
        ballAnimator = null;
    }

    private int dockX(boolean hidden) {
        return RadialMenuGeometry.dockX(screenWidth, ballWidth, dockRight, hidden);
    }

    private int visibleBallX(int x) {
        return Math.max(0, Math.min(screenWidth - ballWidth, x));
    }

    private int clampBallY(int y) {
        return Math.max(safeTop, Math.min(safeBottom - ballHeight, y));
    }

    private void updateBallPosition(int x, int y) {
        if (ballParams.x == x && ballParams.y == y) return;
        ballParams.x = x;
        ballParams.y = y;
        updateLayout(ball, ballParams);
    }

    private void setTouchable(View view, WindowManager.LayoutParams params, boolean touchable) {
        int flag = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        int flags = touchable ? params.flags & ~flag : params.flags | flag;
        if (params.flags == flags) return;
        params.flags = flags;
        updateLayout(view, params);
    }

    private void updateLayout(View view, WindowManager.LayoutParams params) {
        if (!view.isAttachedToWindow()) return;
        try {
            getWindowManager().updateViewLayout(view, params);
        } catch (IllegalArgumentException error) {
            Log.d(TAG, "Overlay was detached while updating layout", error);
        }
    }

    private void closeFanImmediately() {
        if (menu == null) return;
        setTouchable(menu, menuParams, false);
        menu.collapseImmediately();
        setNodeOverlayMenuExpanded(false);
    }

    /** Keeps the windows attached while screenshots temporarily omit the menu. */
    public void setTemporarilyHidden(boolean hidden) {
        if (closed || temporarilyHidden == hidden) return;
        temporarilyHidden = hidden;
        if (ball == null) return;
        main.removeCallbacks(hideWhenIdle);
        cancelBallAnimation();
        pressed = dragging = false;
        ball.setPressed(false);
        closeFanImmediately();
        ball.setVisibility(hidden ? View.INVISIBLE : View.VISIBLE);
        setTouchable(ball, ballParams, !hidden);
        if (!hidden) {
            revealBall();
            scheduleIdleHide();
        }
    }

    @Override public void onServiceDestroy(FloatyService service) { close(); }

    public void setOnCloseListener(Runnable listener) { onClose = listener; }

    @Override public void close() {
        if (closed) return;
        closed = true;
        main.removeCallbacksAndMessages(null);
        cancelBallAnimation();
        closeFanImmediately();
        if (callbacksRegistered) {
            context.getApplicationContext().unregisterComponentCallbacks(displayChanges);
            callbacksRegistered = false;
        }
        removeViewSafely(menu);
        removeViewSafely(ball);
        FloatyService.removeWindow(this);
        if (ballParams != null) {
            try {
                PreferenceManager.getDefaultSharedPreferences(context).edit()
                        .putInt(KEY_POSITION_X, ballParams.x)
                        .putInt(KEY_POSITION_Y, ballParams.y)
                        .putBoolean(KEY_DOCK_RIGHT, dockRight)
                        .apply();
            } catch (RuntimeException error) {
                Log.w(TAG, "Could not save floating ball position", error);
            }
        }
        if (onClose != null) onClose.run();
    }

    private void removeViewSafely(View view) {
        if (view == null || view.getParent() == null) return;
        try {
            getWindowManager().removeViewImmediate(view);
        } catch (IllegalArgumentException error) {
            Log.d(TAG, "Overlay already detached", error);
        }
    }
}
