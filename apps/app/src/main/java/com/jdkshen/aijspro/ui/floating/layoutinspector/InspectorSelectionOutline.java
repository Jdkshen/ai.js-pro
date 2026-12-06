package com.jdkshen.aijspro.ui.floating.layoutinspector;

import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.hardware.input.InputManager;
import android.os.Build;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

import com.jdkshen.aijspro.ui.floating.FloatingUiStyle;
import com.jdkshen.aijspro.ui.floating.FloatyWindowManger;

/** A touch-through selection border in screen coordinates, independent of the hierarchy position. */
final class InspectorSelectionOutline {
    private static final String TAG = "InspectorHierarchy";
    private final WindowManager windowManager;
    private final View view;
    private final WindowManager.LayoutParams layout;
    private final Rect bounds = new Rect();
    private boolean attached;
    private boolean suppressed;

    InspectorSelectionOutline(Context context, WindowManager windowManager, int color) {
        this.windowManager = windowManager;
        view = new View(context);
        GradientDrawable border = new GradientDrawable();
        border.setColor(Color.TRANSPARENT);
        border.setStroke(FloatingUiStyle.dp(context, 2), color);
        view.setBackground(border);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        view.setVisibility(View.GONE);
        layout = new WindowManager.LayoutParams(
                1, 1, FloatyWindowManger.getWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        layout.gravity = Gravity.TOP | Gravity.LEFT;
        layout.setTitle("AI.js Pro inspector outline");
        // Android 12 limits the opacity of untrusted overlays that allow touches through.
        layout.alpha = 0.72f;
        if (Build.VERSION.SDK_INT >= 31) {
            InputManager input = context.getSystemService(InputManager.class);
            if (input != null) layout.alpha = Math.min(layout.alpha, input.getMaximumObscuringOpacityForTouch());
        }
        try {
            windowManager.addView(view, layout);
            attached = true;
        } catch (RuntimeException error) {
            Log.w(TAG, "Unable to show selection outline", error);
        }
    }

    void setBounds(Rect requested) {
        if (!attached) return;
        if (requested == null || requested.isEmpty()) {
            bounds.setEmpty();
        } else if (!bounds.equals(requested)) {
            layout.x = requested.left;
            layout.y = requested.top;
            layout.width = requested.width();
            layout.height = requested.height();
            try {
                windowManager.updateViewLayout(view, layout);
                bounds.set(requested);
            } catch (RuntimeException error) {
                bounds.setEmpty();
                Log.w(TAG, "Unable to move selection outline", error);
            }
        }
        updateVisibility();
    }

    void setSuppressed(boolean suppressed) {
        this.suppressed = suppressed;
        updateVisibility();
    }

    private void updateVisibility() {
        view.setVisibility(!suppressed && !bounds.isEmpty() ? View.VISIBLE : View.GONE);
    }

    void close() {
        if (!attached) return;
        attached = false;
        try {
            windowManager.removeViewImmediate(view);
        } catch (IllegalArgumentException error) {
            Log.w(TAG, "Selection outline already removed", error);
        }
    }
}
