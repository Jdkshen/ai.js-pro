package com.stardust.autojs.execution;

import android.os.Build;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;

/** Normally the IME consumes Back before dispatchKeyEvent. Some overlay and
 * embedded windows receive it directly. Consume a single key pair only when
 * the current editor has an actually visible IME, never just because of focus. */
public final class HostedDialogBack {
    private boolean hidingIme;

    /** Removing the focused modal lets Android pick a random EditText on the
     * page and reopen the keyboard. Transfer focus while it is still attached.
     * Both kinds of parent are host-owned, never a script's layout. */
    public static void beforeDetach(View modal) {
        if (!modal.hasFocus() || !(modal.getParent() instanceof ViewGroup)) return;
        ViewGroup plane = (ViewGroup) modal.getParent();
        for (int i = plane.getChildCount() - 1; i >= 0; --i) {
            View peer = plane.getChildAt(i);
            if (peer != modal && peer.getClass() == modal.getClass() && peer.isShown()
                    && peer.requestFocus()) return;
        }
        plane.setFocusableInTouchMode(true);
        plane.requestFocus();
    }

    public boolean consume(View modal, KeyEvent event) {
        if (event.getKeyCode() != KeyEvent.KEYCODE_BACK || Build.VERSION.SDK_INT < 30) return false;
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            hidingIme = false;
            View field = modal.findFocus();
            if (field == null || !field.onCheckIsTextEditor() || !field.hasWindowFocus()) return false;
            WindowInsets insets = field.getRootWindowInsets();
            WindowInsetsController controller = field.getWindowInsetsController();
            if (controller != null && insets != null && insets.isVisible(WindowInsets.Type.ime())) {
                hidingIme = true;
                controller.hide(WindowInsets.Type.ime());
            }
        }
        if (!hidingIme) return false;
        if (event.getAction() == KeyEvent.ACTION_UP) hidingIme = false;
        return true;
    }
}
