package org.aijsprobe.vdworker;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

/** Runs in the same plugin process as WorkerService, not in AI.js Pro. */
public final class PluginActivity extends Activity {
    private static final AtomicReference<Ticket> pending = new AtomicReference<>();
    private Ticket owner;

    static final class Ticket {
        final int target;
        final CountDownLatch ready = new CountDownLatch(1), destroyed = new CountDownLatch(1);
        volatile PluginActivity activity;
        int task = -1, screen = -1, width, height;
        boolean root;

        Ticket(int target) { this.target = target; }

        void finishOwned() {
            PluginActivity page = activity;
            if (page == null || page.owner != this || page.getTaskId() != task || !root
                    || !page.isTaskRoot() || page.getWindowManager().getDefaultDisplay().getDisplayId() != target)
                return;
            page.finishAndRemoveTask();
        }
    }

    static Ticket request(int id) {
        Ticket value = new Ticket(id);
        if (!pending.compareAndSet(null, value)) throw new IllegalStateException("Page launch already pending");
        return value;
    }

    static void expire(Ticket ticket) { pending.compareAndSet(ticket, null); }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        owner = pending.getAndSet(null);
        int id = getWindowManager().getDefaultDisplay().getDisplayId();
        if (owner == null || owner.target != id || id <= 0) {
            finish();
            return;
        }
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER);
        panel.setBackgroundColor(Color.rgb(21, 32, 51));
        TextView title = label("独立插件进程", 25, 0xFFFFFFFF);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        panel.addView(title);
        TextView details = label("虚拟屏 " + id + "   ·   任务 " + getTaskId(), 17, 0xFF9FE6DE);
        panel.addView(details);
        panel.addView(label("org.aijsprobe.vdworker:worker", 13, 0xFFB8C6DC));
        Button done = new Button(this);
        done.setText("关闭测试页");
        done.setOnClickListener(v -> owner.finishOwned());
        panel.addView(done);
        setContentView(panel);
        panel.getViewTreeObserver().addOnPreDrawListener(() -> {
            if (owner.ready.getCount() != 0 && panel.getDisplay() != null && panel.getWidth() > 0) {
                owner.screen = panel.getDisplay().getDisplayId();
                owner.task = getTaskId();
                owner.root = isTaskRoot();
                owner.width = panel.getWidth();
                owner.height = panel.getHeight();
                owner.activity = this;
                owner.ready.countDown();
            }
            return true;
        });
    }

    private TextView label(String value, int size, int color) {
        TextView label = new TextView(this);
        label.setText(value);
        label.setTextSize(size);
        label.setTextColor(color);
        label.setGravity(Gravity.CENTER);
        int pad = Math.round(8 * getResources().getDisplayMetrics().density);
        label.setPadding(pad, pad, pad, pad);
        return label;
    }

    @Override protected void onDestroy() {
        if (owner != null && owner.activity == this) {
            owner.activity = null;
            owner.destroyed.countDown();
        }
        super.onDestroy();
    }
}
