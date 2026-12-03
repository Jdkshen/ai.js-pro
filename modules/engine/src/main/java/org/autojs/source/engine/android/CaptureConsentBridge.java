// SPDX-License-Identifier: MIT
package org.autojs.source.engine.android;

import android.content.Context;

/** Legacy bridge retained for binary compatibility; system capture consent is manual. */
public final class CaptureConsentBridge {
    public static final String ACTION = "org.autojs.source.engine.CAPTURE_AUTO_CONSENT";
    public static final String EXTRA_ARM = "arm";
    private CaptureConsentBridge() { }
    public static void arm(Context context) { }
    public static void disarm(Context context) { }
}
