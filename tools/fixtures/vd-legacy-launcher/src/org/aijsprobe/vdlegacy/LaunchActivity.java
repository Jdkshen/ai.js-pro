package org.aijsprobe.vdlegacy;

import android.app.Activity;
import android.app.Application;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Process;
import android.view.Gravity;
import android.view.View;
import android.widget.TextView;

/** A plain launcher in a different application/UID. It knows no target display ID. */
public final class LaunchActivity extends Activity {
    private ReceiptProvider.Ticket ticket;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ticket = ReceiptProvider.claim(this);
        if (ticket == null) {
            finish();
            return;
        }
        TextView content = new TextView(this);
        content.setText("Legacy SDK\n" + Application.getProcessName());
        content.setGravity(Gravity.CENTER);
        content.setTextSize(18);
        content.setTextColor(Color.WHITE);
        content.setBackgroundColor(0xff233652);
        setContentView(content);
        View decor = getWindow().getDecorView();
        decor.getViewTreeObserver().addOnPreDrawListener(() -> {
            if (ticket.drawn.getCount() != 0 && decor.isAttachedToWindow()
                    && decor.getDisplay() != null && decor.getWidth() > 0 && decor.getHeight() > 0) {
                Bundle result = ticket.result;
                result.putInt("activityDisplay", decor.getDisplay().getDisplayId());
                result.putInt("workerPid", Process.myPid());
                result.putInt("workerUid", Process.myUid());
                result.putString("workerProcess", Application.getProcessName());
                result.putInt("task", getTaskId());
                result.putBoolean("isTaskRoot", isTaskRoot());
                result.putInt("width", decor.getWidth());
                result.putInt("height", decor.getHeight());
                ticket.drawn.countDown();
            }
            return true;
        });
        // A test interruption must not leave the probe page behind.
        decor.postDelayed(this::finishProbe, 12000);
    }

    void finishProbe() {
        if (isFinishing() || isDestroyed()) return;
        if (isTaskRoot()) finishAndRemoveTask();
        else finish();
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (ticket != null) ticket.destroyed.countDown();
    }
}
