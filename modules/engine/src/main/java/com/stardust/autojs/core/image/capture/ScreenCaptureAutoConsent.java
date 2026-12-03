// SPDX-License-Identifier: MIT
package com.stardust.autojs.core.image.capture;

/**
 * Compatibility entry points for older capture callers.
 * System permission dialogs are always confirmed by the user. No node inspection, polling,
 * gesture dispatch or coordinate clicks are performed here.
 */
public final class ScreenCaptureAutoConsent {
    private ScreenCaptureAutoConsent() { }
    public static void arm() { }
    public static void disarm() { }
}
