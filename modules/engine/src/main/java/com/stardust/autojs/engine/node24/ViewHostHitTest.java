package com.stardust.autojs.engine.node24;

import android.graphics.Matrix;
import android.graphics.Rect;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.function.IntFunction;
import java.util.function.ToDoubleFunction;

/** Resolve a selector's actual receiver without dispatching a speculative touch to business code. */
final class ViewHostHitTest {
    private static final int MAX_DEPTH = 128;
    private final Rect clip = new Rect();
    private final Matrix inverse = new Matrix();
    private final float[] xy = new float[2];
    private final boolean realWindow;
    private final float windowX, windowY;
    private int budget = ViewHostSelection.MAX_SCAN;
    private boolean incomplete;

    private ViewHostHitTest(View window, float x, float y) {
        realWindow = window.getWindowToken() != null;
        windowX = x;
        windowY = y;
    }

    /** Coordinates arrive in natural content pixels. Include host scaling only above the surface. */
    static View resolveTouchTarget(View surface, int x, int y) {
        View window = surface.getRootView();
        float[] point = {x, y};
        int depth = 0;
        for (View v = surface; v != window; ) {
            if (++depth > MAX_DEPTH || !(v.getParent() instanceof ViewGroup)) return null;
            ViewGroup parent = (ViewGroup) v.getParent();
            if (!v.getMatrix().isIdentity()) v.getMatrix().mapPoints(point);
            point[0] += v.getLeft() - parent.getScrollX();
            point[1] += v.getTop() - parent.getScrollY();
            v = parent;
        }
        if (!window.isAttachedToWindow()) return null;
        ViewHostHitTest hit = new ViewHostHitTest(window, point[0], point[1]);
        return hit.visit(window, point[0], point[1], 0);
    }

    static boolean receivesTouch(View v) {
        // AdapterView may consume a row click without an ordinary OnClickListener.
        return v.isClickable() || v.isLongClickable() || v.hasOnClickListeners() || v instanceof AdapterView<?>;
    }

    private View visit(View v, float x, float y, int depth) {
        if (--budget < 0 || depth > MAX_DEPTH) {
            incomplete = true;
            return null;
        }
        if (v.getVisibility() != View.VISIBLE || v.getAlpha() <= 0 || !v.isEnabled()
                || (realWindow && !v.isAttachedToWindow())
                || !inside(x, y, 0, 0, v.getWidth(), v.getHeight())) return null;
        if (v.getClipBounds(clip) && !inside(x, y, clip.left, clip.top, clip.right, clip.bottom)) return null;
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            if (!group.getClipToPadding() || inside(x, y, group.getPaddingLeft(), group.getPaddingTop(),
                    group.getWidth() - group.getPaddingRight(), group.getHeight() - group.getPaddingBottom())) {
                int count = group.getChildCount();
                if (count > budget) {
                    incomplete = true;
                    return null;
                }
                View[] order = drawingOrder(group, count);
                if (order == null) {
                    incomplete = true;
                    return null;
                }
                for (int i = count - 1; i >= 0; --i) {
                    View child = order[i];
                    float cx = x + group.getScrollX() - child.getLeft();
                    float cy = y + group.getScrollY() - child.getTop();
                    if (!child.getMatrix().isIdentity()) {
                        if (!child.getMatrix().invert(inverse)) continue;
                        xy[0] = cx;
                        xy[1] = cy;
                        inverse.mapPoints(xy);
                        cx = xy[0];
                        cy = xy[1];
                    }
                    View target = visit(child, cx, cy, depth + 1);
                    if (incomplete || target != null) return target;
                }
            }
        }
        if (!receivesTouch(v)) return null;
        if (realWindow && (!v.getGlobalVisibleRect(clip)
                || !inside(windowX, windowY, clip.left, clip.top, clip.right, clip.bottom))) return null;
        return v;
    }

    static boolean inside(float x, float y, int left, int top, int right, int bottom) {
        return x >= left && y >= top && x < right && y < bottom;
    }

    // Android's Z sort is stable: for equal elevations the custom drawing order wins.
    private static View[] drawingOrder(ViewGroup group, int count) {
        try {
            Order custom = null;
            if (count > 1 && DrawingMethods.enabled(group)) {
                if (Build.VERSION.SDK_INT >= 29) custom = group::getChildDrawingOrder;
                else custom = i -> DrawingMethods.index(group, count, i);
            }
            View[] children = new View[count];
            return orderChildren(children, group::getChildAt, custom, View::getZ) ? children : null;
        } catch (ReflectiveOperationException | RuntimeException unsupportedOrder) {
            // Never guess an order or deliver through a layer we could not inspect.
            return null;
        }
    }

    interface Order { int index(int position) throws ReflectiveOperationException; }

    static <T> boolean orderChildren(T[] children, IntFunction<T> at, Order custom,
            ToDoubleFunction<T> elevation) throws ReflectiveOperationException {
        boolean[] seen = custom == null ? null : new boolean[children.length];
        boolean sort = false;
        for (int i = 0; i < children.length; i++) {
            int index = custom == null ? i : custom.index(i);
            if (seen != null) {
                if (index < 0 || index >= children.length || seen[index]) return false;
                seen[index] = true;
            }
            T child = at.apply(index);
            if (child == null) return false;
            children[i] = child;
            if (elevation.applyAsDouble(child) != 0) sort = true;
        }
        if (sort) Arrays.sort(children, java.util.Comparator.comparingDouble(elevation));
        return true;
    }

    /** Both methods are protected SDK APIs. Before API 29 there is no public order accessor. */
    private static final class DrawingMethods {
        private static final Method ENABLED = method("isChildrenDrawingOrderEnabled");
        private static final Method ORDER = method("getChildDrawingOrder", int.class, int.class);

        private static Method method(String name, Class<?>... types) {
            try {
                Method method = ViewGroup.class.getDeclaredMethod(name, types);
                method.setAccessible(true);
                return method;
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                return null;
            }
        }

        static boolean enabled(ViewGroup group) throws ReflectiveOperationException {
            if (ENABLED == null) throw new IllegalAccessException("Cannot inspect child order");
            return Boolean.TRUE.equals(ENABLED.invoke(group));
        }

        static int index(ViewGroup group, int count, int index) throws ReflectiveOperationException {
            if (ORDER == null) throw new IllegalAccessException("Cannot inspect child order");
            return (Integer) ORDER.invoke(group, count, index);
        }
    }
}
