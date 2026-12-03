// SPDX-License-Identifier: MIT
package com.stardust.autojs.core.image.capture;

import android.content.Intent;
import android.media.projection.MediaProjectionManager;

/**
 * MediaProjection 授权 Intent 工厂。
 *
 * <p>保留系统默认授权选择：Android 14+ 可由用户选择单应用或整个屏幕，旧系统保持整屏。
 * 单应用只捕获用户选中的窗口，不会跟随脚本切换到其他应用；跨应用自动化应由用户选择整屏。
 */
public final class ScreenCaptureIntents {

    private ScreenCaptureIntents() {
    }

    public static Intent create(MediaProjectionManager manager) {
        // Equivalent to createConfigForUserChoice() on API 34+, without a new API dependency.
        return manager.createScreenCaptureIntent();
    }

    /** A temporary consent task must never reuse or foreground the app's existing UI task. */
    public static int requestActivityFlags() {
        return Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS | Intent.FLAG_ACTIVITY_NO_ANIMATION;
    }

    /** Only remove a task created exclusively for this request; leave existing UI tasks intact. */
    public static boolean shouldRemoveRequestTask(boolean isTaskRoot, int intentFlags) {
        int dedicated = Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK;
        return isTaskRoot && (intentFlags & dedicated) == dedicated;
    }
}
