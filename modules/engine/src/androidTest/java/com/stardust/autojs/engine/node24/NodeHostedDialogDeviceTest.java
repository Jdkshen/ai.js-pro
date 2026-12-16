package com.stardust.autojs.engine.node24;

import android.content.Context;
import android.view.ContextThemeWrapper;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;

import androidx.test.InstrumentationRegistry;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;

import static org.junit.Assert.*;

/** Real framework dialogs. These tests do not start an Activity or grant overlay permission. */
public class NodeHostedDialogDeviceTest {
    private static void onMain(Callable<Void> work) throws Exception {
        FutureTask<Void> task = new FutureTask<>(work);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(task);
        task.get();
    }

    private static Context theme() {
        return new ContextThemeWrapper(InstrumentationRegistry.getTargetContext(),
                android.R.style.Theme_Material_Light_NoActionBar);
    }

    private static final class Modal {
        final ArrayList<String> replies = new ArrayList<>();
        final NodeDialogSurface surface;

        Modal(Context context) {
            surface = new NodeDialogSurface(context, replies::add, this::finish, null);
        }

        void finish() { surface.close(); }
    }

    @Test public void pendingInputJoinsItsPlaneAndReportsTypedTextOnlyOnce() throws Exception {
        onMain(() -> {
            Context ctx = theme();
            FrameLayout plane = new FrameLayout(ctx);
            View page = new View(ctx);
            plane.addView(page);
            Modal input = new Modal(ctx);
            input.surface.openHosted(new JSONObject().put("dialogType", "input")
                    .put("windowType", "overlay").put("inputPrefill", "before"), null);
            assertEquals(1, plane.getChildCount());
            input.surface.attachTo(plane);
            input.surface.attachTo(plane);
            assertEquals(2, plane.getChildCount());
            int w = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY);
            int h = View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY);
            plane.measure(w, h);
            plane.layout(0, 0, 1080, 1920);
            View card = input.surface.root();
            assertTrue(card.getWidth() > 0 && card.getWidth() < plane.getWidth());
            assertTrue(card.getHeight() > 0 && card.getHeight() < plane.getHeight());
            NodeHostedActions.Tree tree = NodeHostedActions.scan(card, null);
            assertEquals("before", tree.edits.get(0).getText().toString());
            tree.edits.get(0).setText("after");
            assertTrue(card.findViewById(android.R.id.button1).performClick());
            input.surface.close();
            assertEquals(1, input.replies.size());
            assertEquals("after", new JSONObject(input.replies.get(0)).getString("value"));
            assertEquals(1, plane.getChildCount());
            assertSame(page, plane.getChildAt(0));
            return null;
        });
    }

    @Test public void hidingTabParksEditorWithoutLosingTextOrBlockingReselection() throws Exception {
        onMain(() -> {
            Context ctx = theme();
            FrameLayout plane = new FrameLayout(ctx);
            android.widget.EditText field = new android.widget.EditText(ctx);
            plane.addView(field);
            int size = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY);
            plane.measure(size, size);
            plane.layout(0, 0, 1080, 1080);
            assertTrue(field.requestFocus());
            field.setText("keep");
            NodeHostedWindow.parkEditor(plane);
            assertSame(plane, plane.findFocus());
            assertEquals("keep", field.getText().toString());
            assertTrue(field.requestFocus());

            Modal input = new Modal(ctx);
            input.surface.openHosted(new JSONObject().put("dialogType", "input")
                    .put("inputPrefill", "before"), plane);
            plane.measure(size, size);
            plane.layout(0, 0, 1080, 1080);
            android.widget.EditText edit = NodeHostedActions.scan(input.surface.root(), null).edits.get(0);
            assertTrue(edit.requestFocus());
            NodeHostedWindow.parkEditor(plane);
            assertSame(plane.getChildAt(1), plane.findFocus());
            assertTrue(input.replies.isEmpty());
            assertEquals("before", edit.getText().toString());
            assertTrue(edit.requestFocus());
            input.surface.close();
            return null;
        });
    }

    @Test public void dismissDoesNotLeaveFocusOnAnUnderlyingEditor() throws Exception {
        onMain(() -> {
            Context ctx = theme();
            FrameLayout plane = new FrameLayout(ctx);
            android.widget.EditText editor = new android.widget.EditText(ctx);
            plane.addView(editor);
            Modal modal = new Modal(ctx);
            modal.surface.openHosted(new JSONObject().put("cancelable", true), plane);
            int size = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY);
            plane.measure(size, size);
            plane.layout(0, 0, 1080, 1080);
            View mask = plane.getChildAt(1);
            assertTrue(mask.requestFocus());
            assertTrue(mask.performClick());
            assertEquals(1, modal.replies.size());
            assertEquals(1, plane.getChildCount());
            assertSame(plane, plane.findFocus());
            assertTrue(editor.requestFocus());
            assertTrue(editor.isFocused());
            return null;
        });
    }

    @Test public void cancelAndCloseAreConfinedToTheOwningLayer() throws Exception {
        onMain(() -> {
            Context ctx = theme();
            FrameLayout plane = new FrameLayout(ctx);
            FrameLayout other = new FrameLayout(ctx);
            Modal lower = new Modal(ctx), upper = new Modal(ctx), unrelated = new Modal(ctx);
            lower.surface.openHosted(new JSONObject().put("cancelable", false), plane);
            upper.surface.openHosted(new JSONObject().put("dialogType", "confirm"), plane);
            unrelated.surface.openHosted(new JSONObject(), other);
            assertEquals(2, plane.getChildCount());
            assertTrue(plane.getChildAt(1).performClick());
            assertTrue(new JSONObject(upper.replies.get(0)).getBoolean("canceled"));
            assertEquals(1, plane.getChildCount());
            plane.getChildAt(0).dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK));
            assertTrue(lower.replies.isEmpty());
            lower.surface.close();
            assertEquals(0, plane.getChildCount());
            assertEquals(1, other.getChildCount());
            assertTrue(unrelated.replies.isEmpty());
            unrelated.surface.close();
            assertEquals(0, other.getChildCount());
            return null;
        });
    }
}
