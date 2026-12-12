package com.stardust.autojs.core.ui.inflater.util;

import android.os.Build;
import android.view.View;

import androidx.annotation.RequiresApi;

public final class ScrollbarCompat {

    private ScrollbarCompat() {
    }

    public static void setFadingEnabled(View view, boolean fade) {
        if (!fade && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            initializeDrawable(view);
        }
        view.setScrollbarFadingEnabled(fade);
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private static void initializeDrawable(View view) {
        try {
            if (view.getVerticalScrollbarTrackDrawable() != null) {
                return;
            }
        } catch (NullPointerException uninitializedScrollbar) {
            // Android can have a scroll cache without a drawable, and the getter dereferences it.
        }
        // The setter initializes the shared drawable without changing the existing thumb or track.
        view.setVerticalScrollbarTrackDrawable(null);
    }
}
