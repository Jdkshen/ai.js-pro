package com.jdkshen.aijspro.viewhost;

import android.graphics.Outline;
import android.os.Build;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;
import android.widget.FrameLayout;

import androidx.annotation.Keep;

import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.ViewModelStoreOwner;
import androidx.lifecycle.ViewTreeLifecycleOwner;
import androidx.lifecycle.ViewTreeViewModelStoreOwner;
import androidx.savedstate.SavedStateRegistryOwner;
import androidx.savedstate.ViewTreeSavedStateRegistryOwner;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.WeakHashMap;

/**
 * Process-local, UI-thread geometry operations for the built-in viewhost service.
 * View discovery, ownership and restoration of the original parent/layout parameters
 * remain with the service. No cross-process View references are accepted or retained.
 */
@Keep
public final class ViewHostGeometry {
    public static final int ATTACHED = 1;
    public static final int DETACHED = 2;
    public static final int WRAPPER_LAYOUT_CHANGED = 4;
    // View measured dimensions reserve their upper eight bits for state flags.
    private static final int MAX_LAYOUT_SIZE = 0x00ffffff;
    private static final WeakHashMap<View, OriginalTransform> originals = new WeakHashMap<>();

    private ViewHostGeometry() { }

    // The framework background provider can read empty drawable bounds while a
    // newly attached overlay is INVISIBLE. Use measured geometry independent of
    // background draw timing. The Node SurfaceView has its own compositor layer.
    public static void clipChrome(View root, float radius) {
        requireMainThread();
        root.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                int w = view.getWidth(), h = view.getHeight();
                if (w > 0 && h > 0) outline.setRoundRect(0, 0, w, h, radius);
                else outline.setEmpty();
            }
        });
        root.setClipToOutline(true);
    }

    // Inspect the tree locally. Returning a few names avoids wrapping each View and
    // java.lang.Class in Rhino on the UI thread during the initial attach.
    public static String[] inspectHierarchy(View root) {
        requireMainThread();
        ArrayList<String> hits = new ArrayList<>();
        inspect(root, 0, hits);
        return hits.toArray(new String[0]);
    }

    static String riskPrefix(String name) {
        if (name.contains("androidx.compose") || name.contains("ComposeView")) return "C:";
        if (name.startsWith("androidx.recyclerview.") || name.startsWith("androidx.viewpager")
                || name.startsWith("androidx.fragment.app.FragmentContainerView")
                || name.startsWith("androidx.appcompat.widget.Toolbar")
                || name.startsWith("com.google.android.material.appbar.MaterialToolbar")) return "A:";
        return null;
    }

    private static boolean inspect(View view, int depth, ArrayList<String> hits) {
        if (view == null || depth > 18) return false;
        String name = view.getClass().getName();
        String prefix = riskPrefix(name);
        if ("C:".equals(prefix)) {
            hits.add(prefix + name);
            return true;
        }
        // Bound diagnostics, but keep looking for Compose behind the ninth AndroidX view.
        if (prefix != null && hits.size() < 9) hits.add(prefix + name);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0, count = group.getChildCount(); i < count; i++) {
                if (inspect(group.getChildAt(i), depth + 1, hits)) return true;
            }
        }
        return false;
    }

    public static boolean supportsOwners(Object activity) {
        return activity instanceof LifecycleOwner && activity instanceof ViewModelStoreOwner
                && activity instanceof SavedStateRegistryOwner;
    }

    // Set owners on the host wrapper only. Never overwrite a script's own view tags.
    public static void bindOwners(View wrapper, Object activity) {
        requireMainThread();
        if (!supportsOwners(activity)) throw new IllegalArgumentException("Missing ViewTree owners");
        ViewTreeLifecycleOwner.set(wrapper, (LifecycleOwner) activity);
        ViewTreeViewModelStoreOwner.set(wrapper, (ViewModelStoreOwner) activity);
        ViewTreeSavedStateRegistryOwner.set(wrapper, (SavedStateRegistryOwner) activity);
    }

    /**
     * Keep the content at its natural size, transform its RenderNode and size only
     * the wrapper to the transformed bounds. Returns {heightPx, changeFlags}.
     * Repeated scaling never removes/re-adds an already hosted content View.
     */
    public static int[] apply(View content, FrameLayout wrapper, int naturalWidth,
                              int naturalHeight, double scaleX, double scaleY,
                              boolean stretch) {
        requireMainThread();
        long dimensions = scaledDimensions(naturalWidth, naturalHeight, scaleX, scaleY);
        requireContent(content, wrapper);
        if (wrapper.getParent() != null && !(wrapper.getParent() instanceof FrameLayout)) {
            throw new IllegalArgumentException("viewhost wrapper requires a FrameLayout parent");
        }
        ViewParent previousParent = content.getParent();
        if (previousParent != null && !(previousParent instanceof ViewGroup)) {
            throw new IllegalArgumentException("a window root cannot be reparented by viewhost");
        }

        boolean remembered = !originals.containsKey(content);
        if (remembered) originals.put(content, new OriginalTransform(content));
        int flags = 0;
        if (previousParent != wrapper) {
            ViewGroup previousGroup = (ViewGroup) previousParent;
            int previousIndex = previousGroup == null ? -1 : previousGroup.indexOfChild(content);
            ViewGroup.LayoutParams previousLayout = content.getLayoutParams();
            try {
                if (previousGroup != null) previousGroup.removeView(content);
                wrapper.addView(content, new FrameLayout.LayoutParams(naturalWidth, naturalHeight));
            } catch (RuntimeException failure) {
                // A custom parent may reject addView. Restore the original placement,
                // never leave a detached page solely because the new parent rejected it.
                try {
                    if (content.getParent() == wrapper) wrapper.removeView(content);
                    if (content.getParent() == null && previousGroup != null) {
                        previousGroup.addView(content,
                                Math.max(0, Math.min(previousIndex, previousGroup.getChildCount())), previousLayout);
                    } else if (content.getParent() == null && previousLayout != null) {
                        content.setLayoutParams(previousLayout);
                    }
                } catch (RuntimeException rollback) { failure.addSuppressed(rollback); }
                if (remembered) originals.remove(content);
                throw failure;
            }
            flags |= ATTACHED;
            if (previousGroup != null) flags |= DETACHED;
        } else {
            ViewGroup.LayoutParams layout = content.getLayoutParams();
            if (!(layout instanceof FrameLayout.LayoutParams)
                    || layout.width != naturalWidth || layout.height != naturalHeight) {
                content.setLayoutParams(new FrameLayout.LayoutParams(naturalWidth, naturalHeight));
            }
        }

        // A not-yet-laid-out implicit center also reports zero. It must become
        // explicit now, otherwise its first layout changes the pivot under us.
        boolean implicitPivot = Build.VERSION.SDK_INT < 28 || !content.isPivotSet();
        if (implicitPivot || content.getPivotX() != 0f) content.setPivotX(0f);
        if (implicitPivot || content.getPivotY() != 0f) content.setPivotY(0f);
        float sx = (float) scaleX, sy = (float) scaleY;
        if (content.getScaleX() != sx) content.setScaleX(sx);
        if (content.getScaleY() != sy) content.setScaleY(sy);
        if (wrapper.getMinimumWidth() != 0) wrapper.setMinimumWidth(0);
        if (wrapper.getMinimumHeight() != 0) wrapper.setMinimumHeight(0);
        int width = (int) (dimensions >>> 32), height = (int) dimensions;
        int gravity = stretch ? Gravity.TOP | Gravity.LEFT : Gravity.CENTER;
        ViewGroup.LayoutParams layout = wrapper.getLayoutParams();
        if (!(layout instanceof FrameLayout.LayoutParams)
                || layout.width != width || layout.height != height
                || ((FrameLayout.LayoutParams) layout).gravity != gravity) {
            FrameLayout.LayoutParams next = new FrameLayout.LayoutParams(width, height);
            next.gravity = gravity;
            wrapper.setLayoutParams(next);
            flags |= WRAPPER_LAYOUT_CHANGED;
        }
        return new int[]{height, flags};
    }

    /** Only membership changes cause add/remove; ordering uses bringChildToFront. */
    public static void syncChildren(FrameLayout area, View[] wanted) {
        requireMainThread();
        if (area == null || wanted == null) throw new IllegalArgumentException("area and children are required");
        IdentityHashMap<View, Boolean> membership = new IdentityHashMap<>(wanted.length);
        // Validate the complete request before modifying any parent. In particular,
        // duplicates and parent cycles must not leave a partially rebuilt host area.
        for (View child : wanted) {
            requireContent(child, area);
            if (membership.put(child, Boolean.TRUE) != null) {
                throw new IllegalArgumentException("duplicate viewhost child");
            }
            if (child.getParent() != null && !(child.getParent() instanceof ViewGroup)) {
                throw new IllegalArgumentException("a window root cannot be reparented by viewhost");
            }
        }
        for (int index = area.getChildCount() - 1; index >= 0; index--) {
            View child = area.getChildAt(index);
            if (!membership.containsKey(child)) area.removeViewAt(index);
        }
        for (View child : wanted) {
            ViewParent parent = child.getParent();
            if (parent != area) {
                if (parent != null) ((ViewGroup) parent).removeView(child);
                area.addView(child);
            }
        }
        boolean ordered = true;
        for (int index = 0; index < wanted.length; index++) {
            if (area.getChildAt(index) != wanted[index]) { ordered = false; break; }
        }
        if (!ordered) for (View child : wanted) area.bringChildToFront(child);
    }

    /** Restore exactly the pre-host transform, including an implicit center pivot on API 28+. */
    public static boolean restoreTransforms(View content) {
        requireMainThread();
        if (content == null) return false;
        OriginalTransform original = originals.get(content);
        if (original == null) return false;
        content.setScaleX(original.scaleX);
        content.setScaleY(original.scaleY);
        if (Build.VERSION.SDK_INT >= 28 && !original.explicitPivot) content.resetPivot();
        else {
            // API 26/27 expose pivot values but have no public implicit-pivot reset.
            content.setPivotX(original.pivotX);
            content.setPivotY(original.pivotY);
        }
        originals.remove(content);
        return true;
    }

    private static void requireMainThread() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            throw new IllegalStateException("viewhost geometry must run on the process UI thread");
        }
    }

    private static void requireContent(View content, ViewGroup destination) {
        if (content == null || destination == null) throw new IllegalArgumentException("content and wrapper are required");
        for (ViewParent ancestor = destination; ancestor != null; ancestor = ancestor.getParent()) {
            if (ancestor == content) throw new IllegalArgumentException("viewhost cannot create a parent cycle");
        }
    }

    // A packed result avoids a second allocation in each geometry application.
    static long scaledDimensions(int width, int height, double sx, double sy) {
        if (width <= 0 || height <= 0 || width > MAX_LAYOUT_SIZE || height > MAX_LAYOUT_SIZE
                || !validScale(sx) || !validScale(sy)) {
            throw new IllegalArgumentException("viewhost requires positive natural dimensions and finite positive scales");
        }
        double scaledWidth = width * sx, scaledHeight = height * sy;
        if (scaledWidth > MAX_LAYOUT_SIZE || scaledHeight > MAX_LAYOUT_SIZE) {
            throw new IllegalArgumentException("viewhost scaled dimensions exceed Android layout bounds");
        }
        long w = Math.max(1L, Math.round(scaledWidth));
        long h = Math.max(1L, Math.round(scaledHeight));
        return (w << 32) | h;
    }

    private static boolean validScale(double value) {
        return !Double.isNaN(value) && !Double.isInfinite(value)
                && value > 0 && (float) value > 0 && !Float.isInfinite((float) value);
    }

    private static final class OriginalTransform {
        final float scaleX, scaleY, pivotX, pivotY;
        final boolean explicitPivot;
        OriginalTransform(View view) {
            explicitPivot = Build.VERSION.SDK_INT < 28 || view.isPivotSet();
            scaleX = view.getScaleX(); scaleY = view.getScaleY();
            pivotX = view.getPivotX(); pivotY = view.getPivotY();
        }
    }
}
