package com.stardust.autojs.engine.node24;

import android.app.AlertDialog;
import android.content.Context;
import android.view.ContextThemeWrapper;
import android.view.KeyEvent;
import android.widget.ArrayAdapter;
import android.widget.FrameLayout;
import android.widget.Spinner;

import androidx.test.InstrumentationRegistry;

import com.stardust.autojs.core.ui.widget.JsSpinner;
import com.stardust.autojs.execution.HostedSpinnerDialog;

import org.junit.Test;
import java.util.concurrent.FutureTask;
import static org.junit.Assert.*;

/** Actual AlertController content. Only the outer window attachment is simulated. */
public class NodeHostedSpinnerDeviceTest {
    @Test public void applicationThemedPopupStaysWithItsTopDialog() throws Exception {
        FutureTask<Void> task = new FutureTask<>(() -> {
            Context context = new ContextThemeWrapper(InstrumentationRegistry.getTargetContext(),
                    android.R.style.Theme_Material_Light_NoActionBar);
            FrameLayout plane = new FrameLayout(context) {
                @Override public boolean isAttachedToWindow() { return true; }
                @Override public boolean isShown() { return true; }
            };
            JsSpinner picker = new JsSpinner(context, Spinner.MODE_DROPDOWN) {
                @Override public boolean isShown() { return true; }
            };
            picker.setAdapter(new ArrayAdapter<>(context, android.R.layout.simple_spinner_dropdown_item,
                    new String[]{"A", "B", "C"}));
            assertNull(HostedSpinnerDialog.performClick(picker));
            AlertDialog dialog = new AlertDialog.Builder(context).setView(picker).create();
            dialog.create();
            NodeHostedDialogLayer layer = new NodeHostedDialogLayer(dialog, false, false, null,
                    () -> fail("Back should affect only the dropdown"));
            layer.attachTo(plane);
            assertTrue(picker.performClick());
            HostedSpinnerDialog first = HostedSpinnerDialog.top(plane);
            assertNotNull(first);
            assertFalse(picker.performClick());
            assertEquals(2, plane.getChildCount());
            first.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK));
            first.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
            assertNull(HostedSpinnerDialog.top(plane));
            assertEquals(1, plane.getChildCount());
            assertTrue(picker.performClick());
            layer.detach();
            assertEquals(0, plane.getChildCount());
            assertFalse(picker.performClick());
            return null;
        });
        InstrumentationRegistry.getInstrumentation().runOnMainSync(task);
        task.get();
    }
}
