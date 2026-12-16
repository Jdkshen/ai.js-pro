package com.stardust.autojs.engine.node24;

import android.app.Activity;
import android.content.Context;
import android.graphics.Point;
import android.graphics.Rect;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ListView;
import android.widget.TextView;

import androidx.test.InstrumentationRegistry;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.FutureTask;

import static org.junit.Assert.*;

/** Real Android Looper and listener dispatch. Only the window attachment is simulated. */
public class ViewHostTapDeviceTest {
    private static final class Root extends FrameLayout {
        final List<String> calls = new ArrayList<>();
        final TextView label;
        Root(Context context) {
            super(context);
            label = new TextView(context) {
                @Override public boolean isShown() { return true; }
                @Override public boolean getGlobalVisibleRect(Rect out, Point offset) {
                    // Android transforms the offset along with the global rect.
                    float sx = Root.this.getScaleX(), sy = Root.this.getScaleY();
                    out.set(0, 0, Math.round(getWidth() * sx), Math.round(getHeight() * sy));
                    if (offset != null) offset.set(Math.round(-getScrollX() * sx), Math.round(-getScrollY() * sy));
                    return true;
                }
            };
            label.setText("tap");
            addView(label, new FrameLayout.LayoutParams(80, 40));
            layout(0, 0, 300, 240);
            label.layout(20, 40, 100, 80);
            setOnClickListener(v -> calls.add("parent"));
        }
        @Override public boolean isAttachedToWindow() { return true; }
        @Override public boolean isShown() { return true; }
        @Override public boolean getGlobalVisibleRect(Rect out, Point offset) {
            out.set(0, 0, getWidth(), getHeight());
            if (offset != null) offset.set(0, 0);
            return true;
        }
        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            calls.add(event.getActionMasked()+":"+(int)event.getX()+":"+(int)event.getY());
            return true;
        }
    }

    private static Root runOnUi(java.util.concurrent.Callable<Root> work) throws Exception {
        FutureTask<Root> task = new FutureTask<>(work);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(task);
        Root root = task.get();
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        return root;
    }

    private static Root listPage(boolean inlineAction) {
        Context context = InstrumentationRegistry.getTargetContext();
        Root root = new Root(context);
        root.removeView(root.label);
        FrameLayout row = new FrameLayout(context);
        row.addView(root.label, new FrameLayout.LayoutParams(160, 60));
        if (inlineAction) root.label.setOnClickListener(v -> root.calls.add("inline"));
        ListView list = new ListView(context) {
            @Override public boolean performClick() {
                root.calls.add("list");
                return true;
            }
        };
        list.setClickable(true);
        list.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return 1; }
            @Override public Object getItem(int position) { return "tap"; }
            @Override public long getItemId(int position) { return position; }
            @Override public View getView(int position, View convertView, ViewGroup parent) { return row; }
        });
        root.addView(list, new FrameLayout.LayoutParams(260, 180));
        list.measure(View.MeasureSpec.makeMeasureSpec(260, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(180, View.MeasureSpec.EXACTLY));
        list.layout(10, 20, 270, 200);
        assertSame(list, row.getParent());
        assertTrue(list.isClickable());
        return root;
    }

    @Test public void listItemLabelDispatchesTouchAtRowInsteadOfClickingList() throws Exception {
        Point center = new Point();
        Root page = runOnUi(() -> {
            Root root = listPage(false);
            View row = (View) root.label.getParent();
            View list = (View) row.getParent();
            center.set(list.getLeft() + row.getLeft() + root.label.getLeft() + root.label.getWidth() / 2,
                    list.getTop() + row.getTop() + root.label.getTop() + root.label.getHeight() / 2);
            JSONObject r = ViewHostTap.post(root, null, new JSONObject().put("text", "tap"),
                    SystemClock.elapsedRealtime() + 2000, () -> true);
            assertEquals("touch", r.getString("dispatch"));
            return root;
        });
        String xy = ":" + center.x + ":" + center.y;
        assertEquals(Arrays.asList("0" + xy, "1" + xy), page.calls);
    }

    @Test public void listItemInlineActionKeepsItsOwnClickListener() throws Exception {
        Root page = runOnUi(() -> {
            Root root = listPage(true);
            JSONObject r = ViewHostTap.post(root, null, new JSONObject().put("text", "tap"),
                    SystemClock.elapsedRealtime() + 2000, () -> true);
            assertEquals("performClick", r.getString("dispatch"));
            return root;
        });
        assertEquals(Arrays.asList("inline"), page.calls);
    }

    @Test public void standaloneButtonClicksOnceWithoutTouchOrParentClick() throws Exception {
        Root page = runOnUi(() -> {
            Root root = new Root(InstrumentationRegistry.getTargetContext());
            Button button = new Button(root.getContext()) {
                @Override public boolean isShown() { return true; }
                @Override public boolean getGlobalVisibleRect(Rect out, Point offset) {
                    out.set(0, 0, getWidth(), getHeight());
                    if (offset != null) offset.set(-getScrollX(), -getScrollY());
                    return true;
                }
            };
            button.setText("OK");
            button.setOnClickListener(v -> root.calls.add("button"));
            root.addView(button);
            button.layout(20, 100, 220, 180);
            JSONObject r = ViewHostTap.post(root, null, new JSONObject().put("text", "OK"),
                    SystemClock.elapsedRealtime() + 2000, () -> true);
            assertEquals("performClick", r.getString("dispatch"));
            return root;
        });
        assertEquals(Arrays.asList("button"), page.calls);
    }

    @Test public void centeredButtonTextScrollDoesNotMoveTheClickOutsideTheWindow() throws Exception {
        Root page = runOnUi(() -> {
            Root root = new Root(InstrumentationRegistry.getTargetContext());
            root.label.scrollTo(524222, 0);
            JSONObject r = ViewHostTap.post(root, null, new JSONObject().put("text","tap"),
                    SystemClock.elapsedRealtime()+2000, () -> true);
            assertEquals(60, r.getInt("x"));
            assertEquals(60, r.getInt("y"));
            return root;
        });
        assertEquals(Arrays.asList("parent"), page.calls);
    }

    @Test public void scaledDialogKeepsCenteredOkInNaturalCoordinates() throws Exception {
        Root page = runOnUi(() -> {
            Root root = new Root(InstrumentationRegistry.getTargetContext());
            root.setScaleX(0.5f);
            root.setScaleY(0.375f);
            root.label.setText("OK");
            root.label.scrollTo(524222, 0);
            root.label.setOnClickListener(v -> root.calls.add("OK"));
            assertTrue(NodeHostedActions.scan(root,null).nodes.getJSONObject(1).getBoolean("vis"));
            JSONObject result = ViewHostTap.post(root, null, new JSONObject().put("text", "OK"),
                    SystemClock.elapsedRealtime() + 2000, () -> true);
            assertEquals("performClick", result.getString("dispatch"));
            assertEquals(60, result.getInt("x"));
            assertEquals(60, result.getInt("y"));
            return root;
        });
        assertEquals(Arrays.asList("OK"), page.calls);
    }

    @Test public void scrolledAncestorClipsBeforeScalingAndMovingCancelsQueuedHit() throws Exception {
        Root page = runOnUi(() -> {
            Root root = new Root(InstrumentationRegistry.getTargetContext());
            FrameLayout parent = new FrameLayout(root.getContext());
            root.removeView(root.label);
            root.addView(parent);
            parent.addView(root.label);
            parent.layout(20, 10, 140, 110);
            parent.setPadding(12, 0, 0, 0);
            parent.setClipToPadding(true);
            parent.setTranslationX(10f);
            parent.setPivotX(0);
            parent.setScaleX(0.5f);
            root.label.layout(20, 40, 100, 80);
            parent.scrollTo(50, 0);
            JSONObject params = new JSONObject().put("text", "tap");
            long end = SystemClock.elapsedRealtime() + 2000;
            JSONObject result = ViewHostTap.post(root, null, params, end, () -> true);
            // x:[20,100] -> scroll [-30,50] -> clip [12,50] -> scale & offset [36,55].
            assertEquals(45, result.getInt("x"));
            assertEquals(70, result.getInt("y"));
            JSONObject row = NodeHostedActions.perform(root,"query",new JSONObject())
                    .getJSONArray("nodes").getJSONObject(1);
            assertTrue(row.getBoolean("vis"));
            assertEquals(15, row.getInt("x"));
            assertEquals(36, row.getJSONObject("visibleBounds").getInt("left"));
            assertEquals(55, row.getJSONObject("visibleBounds").getInt("right"));
            parent.scrollTo(150, 0);
            JSONObject hidden = new JSONObject(NodeHostedActions.performLocal(root,"query","{}"))
                    .getJSONArray("nodes").getJSONObject(1);
            assertFalse(hidden.getBoolean("vis"));
            assertTrue(hidden.has("visibleBounds") && hidden.isNull("visibleBounds"));
            assertEquals("NODE_NOT_FOUND", ViewHostTap.post(root, null, params, end, () -> true).getString("code"));
            parent.scrollTo(0, 0);
            parent.setClipBounds(new Rect(80, 0, 110, 90));
            // Still partially visible, but no longer under the queued point.
            assertNotNull(NodeHostedActions.scan(root, "tap").label);
            return root;
        });
        assertTrue(page.calls.isEmpty());
    }

    @Test public void scrolledEditorsKeepTheirIndexesAndRejectInvisibleWrites() throws Exception {
        runOnUi(() -> {
            Root root = new Root(InstrumentationRegistry.getTargetContext());
            root.removeAllViews();
            for (int i=0; i<2; ++i) {
                EditText input = new EditText(root.getContext()) {
                    @Override public boolean isShown() { return true; }
                    @Override public boolean getGlobalVisibleRect(Rect out, Point offset) {
                        out.set(0, 0, getWidth(), getHeight());
                        if (offset != null) offset.set(0, 0);
                        return true;
                    }
                };
                root.addView(input);
                input.layout(20, i*90, 100, i*90+60);
            }
            root.scrollTo(0, 90);
            JSONObject tree = new JSONObject(NodeHostedActions.performLocal(root,"query","{}"));
            assertEquals(0,tree.getJSONArray("nodes").getJSONObject(1).getInt("editIndex"));
            assertEquals(1,tree.getJSONArray("nodes").getJSONObject(2).getInt("editIndex"));
            JSONObject p = new JSONObject().put("index",0).put("value","new");
            assertEquals("NODE_NOT_VISIBLE",NodeHostedActions.perform(root,"setText",p).getString("code"));
            assertEquals("",((EditText)root.getChildAt(0)).getText().toString());
            assertEquals("",((EditText)root.getChildAt(1)).getText().toString());
            NodeHostedActions.performLocal(root,"setText",p.put("index",1).toString());
            assertEquals("new",((EditText)root.getChildAt(1)).getText().toString());
            return root;
        });
    }

    @Test public void clicksParentOfLabelOnlyAfterReturningReceipt() throws Exception {
        Root page = runOnUi(() -> {
            Root root = new Root(InstrumentationRegistry.getTargetContext());
            JSONObject r = ViewHostTap.post(root, null, new JSONObject().put("text","tap"),
                    SystemClock.elapsedRealtime()+2000, () -> true);
            assertTrue(r.getBoolean("queued"));
            assertEquals("performClick", r.getString("dispatch"));
            assertEquals(60, r.getInt("x"));
            assertEquals(60, r.getInt("y"));
            assertTrue(root.calls.isEmpty());
            return root;
        });
        assertEquals(Arrays.asList("parent"), page.calls);
    }

    @Test public void staleSessionRecycledRowAndExpiredDeadlineDoNotClick() throws Exception {
        Root page = runOnUi(() -> {
            Root root = new Root(InstrumentationRegistry.getTargetContext());
            JSONObject params = new JSONObject().put("text","tap");
            long end = SystemClock.elapsedRealtime()+2000;
            boolean[] current = {true};
            assertTrue(ViewHostTap.post(root, null, new JSONObject().put("x",4).put("y",7),
                    end, () -> current[0]).getBoolean("queued"));
            current[0] = false;
            assertTrue(ViewHostTap.post(root, null, params, end, () -> true).getBoolean("queued"));
            root.label.setText("replacement");
            assertEquals("NODE_NOT_FOUND", ViewHostTap.post(root, null, params, end, () -> true).getString("code"));
            assertEquals("REQUEST_EXPIRED", ViewHostTap.post(root, null, params, 0, () -> true).getString("code"));
            return root;
        });
        assertTrue(page.calls.isEmpty());
    }

    @Test public void coordinatesUseOriginalRootPixelsAndOneDownUpPair() throws Exception {
        Root page = runOnUi(() -> {
            Root root = new Root(InstrumentationRegistry.getTargetContext());
            JSONObject p = new JSONObject().put("x",31).put("y",52);
            long end = SystemClock.elapsedRealtime()+2000;
            assertEquals("touch", ViewHostTap.post(root, null, p, end, () -> true).getString("dispatch"));
            assertEquals("INVALID_ARGUMENT", ViewHostTap.post(root, null, p.put("x",300), end, () -> true).getString("code"));
            assertTrue(root.calls.isEmpty());
            return root;
        });
        assertEquals(Arrays.asList("0:31:52","1:31:52"), page.calls);
    }

    @Test public void detachedNodeOwnerCannotReceiveQueuedTapButPlainActivityStillCan() throws Exception {
        Root page = runOnUi(() -> {
            Root root = new Root(InstrumentationRegistry.getTargetContext());
            Activity owner = new Activity();
            long end = SystemClock.elapsedRealtime() + 2000;
            JSONObject p = new JSONObject().put("text", "tap");
            assertEquals("TARGET_GONE", ViewHostTap.post(root, owner, p, end,
                    () -> NodeUiLocalSession.ownsHostedActivity(owner, "stale-ticket")).getString("code"));
            assertTrue(ViewHostTap.post(root, owner, p, end, () -> true).getBoolean("queued"));
            return root;
        });
        assertEquals(Arrays.asList("parent"), page.calls);
    }
}
