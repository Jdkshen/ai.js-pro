package com.jdkshen.aijspro.vd;

import android.view.MotionEvent;

/** FLT-04/05: shared rules for manual pointer snapshots and display-space coordinates. */
final class VdTouchRules {
    static final int MAX_POINTERS = VdTouchQueue.MAX_POINTERS;
    private VdTouchRules() {}

    /** Null when every (x,y) pair is inside the attached display, else a readable error. */
    static String coordinateError(VdSize size, int... xy) {
        if (size == null) return "ERR VD_DISPLAY_CHANGED";
        for (int i = 0; i + 1 < xy.length; i += 2) {
            if (xy[i] < 0 || xy[i] >= size.getWidth() || xy[i + 1] < 0 || xy[i + 1] >= size.getHeight())
                return "ERR VD_INVALID_COORDINATE";
        }
        return null;
    }

    /** Validates one complete manual touch snapshot before any MotionEvent is built. */
    static String snapshotError(VdSize size, int action, int actionIndex,
                                int[] ids, int[] xs, int[] ys) {
        if (ids == null || xs == null || ys == null) return "ERR VD_INVALID_TOUCH";
        int count = ids.length;
        if (count < 1 || count > MAX_POINTERS || xs.length != count || ys.length != count)
            return "ERR VD_INVALID_TOUCH";
        if (action == VdTouchQueue.DOWN || action == VdTouchQueue.UP) {
            if (count != 1) return "ERR VD_INVALID_TOUCH";
        } else if (action == VdTouchQueue.POINTER_DOWN || action == VdTouchQueue.POINTER_UP) {
            if (count < 2 || actionIndex < 0 || actionIndex >= count) return "ERR VD_INVALID_TOUCH";
        } else if (action != VdTouchQueue.MOVE && action != VdTouchQueue.CANCEL) {
            return "ERR VD_INVALID_TOUCH";
        }
        for (int i = 0; i < count; i++) {
            if (ids[i] < 0) return "ERR VD_INVALID_TOUCH";
            for (int j = 0; j < i; j++) if (ids[j] == ids[i]) return "ERR VD_INVALID_TOUCH";
            String invalid = coordinateError(size, xs[i], ys[i]);
            if (invalid != null) return invalid;
        }
        return null;
    }

    /** VdTouchQueue action -> MotionEvent action, including the pointer index for pointer edges. */
    static int motionAction(int action, int actionIndex) {
        switch (action) {
            case VdTouchQueue.DOWN: return MotionEvent.ACTION_DOWN;
            case VdTouchQueue.POINTER_DOWN: return MotionEvent.ACTION_POINTER_DOWN
                    | (actionIndex << MotionEvent.ACTION_POINTER_INDEX_SHIFT);
            case VdTouchQueue.MOVE: return MotionEvent.ACTION_MOVE;
            case VdTouchQueue.POINTER_UP: return MotionEvent.ACTION_POINTER_UP
                    | (actionIndex << MotionEvent.ACTION_POINTER_INDEX_SHIFT);
            case VdTouchQueue.UP: return MotionEvent.ACTION_UP;
            case VdTouchQueue.CANCEL: return MotionEvent.ACTION_CANCEL;
            default: throw new IllegalArgumentException("VD_INVALID_TOUCH_ACTION");
        }
    }
}
