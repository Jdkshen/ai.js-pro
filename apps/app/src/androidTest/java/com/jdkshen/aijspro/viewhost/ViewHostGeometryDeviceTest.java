package com.jdkshen.aijspro.viewhost;

import android.content.Context;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;

import static org.junit.Assert.*;

/** Real Android View hierarchy tests; no overlay, capture or accessibility permission is used. */
public class ViewHostGeometryDeviceTest {
    @Test public void resizeDoesNotDetachOrReplaceNaturalLayoutAndRestoresTheOriginalTransform() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
            CountingFrame original = new CountingFrame(context), wrapper = new CountingFrame(context);
            View content = new View(context);
            original.addView(content, new FrameLayout.LayoutParams(1080, 2400));
            content.setScaleX(1.25f); content.setScaleY(.75f);
            content.setPivotX(13); content.setPivotY(17); content.setTranslationX(19);
            int[] first = ViewHostGeometry.apply(content, wrapper, 1080, 2400, .5, .5, false);
            assertEquals(1200, first[0]);
            assertEquals(ViewHostGeometry.ATTACHED | ViewHostGeometry.DETACHED
                    | ViewHostGeometry.WRAPPER_LAYOUT_CHANGED, first[1]);
            assertEquals(1, original.removed); assertEquals(1, wrapper.added);
            ViewGroup.LayoutParams natural = content.getLayoutParams();
            int layouts = wrapper.layouts;
            int[] second = ViewHostGeometry.apply(content, wrapper, 1080, 2400, .5, .5, false);
            assertEquals(0, second[1]); assertEquals(layouts, wrapper.layouts);
            assertSame(natural, content.getLayoutParams());
            int[] third = ViewHostGeometry.apply(content, wrapper, 1080, 2400, .8, .2, true);
            assertEquals(480, third[0]); assertEquals(4, third[1]);
            assertEquals(1, wrapper.added); assertEquals(0, wrapper.removed);
            assertSame(natural, content.getLayoutParams());
            assertEquals(1080, natural.width); assertEquals(2400, natural.height);
            assertEquals(Gravity.TOP | Gravity.LEFT,
                    ((FrameLayout.LayoutParams) wrapper.getLayoutParams()).gravity);
            assertTrue(ViewHostGeometry.restoreTransforms(content));
            assertEquals(1.25f, content.getScaleX(), 0f); assertEquals(.75f, content.getScaleY(), 0f);
            assertEquals(13f, content.getPivotX(), 0f); assertEquals(17f, content.getPivotY(), 0f);
            assertEquals(19f, content.getTranslationX(), 0f);
            assertFalse(ViewHostGeometry.restoreTransforms(content));
        });
    }

    @Test public void anUnlaidOutImplicitPivotBecomesTopLeftThenReturnsToAutomaticCenter() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            if (Build.VERSION.SDK_INT < 28) return;
            Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
            View content = new View(context); FrameLayout wrapper = new FrameLayout(context);
            assertFalse(content.isPivotSet());
            ViewHostGeometry.apply(content, wrapper, 1000, 500, .5, .5, false);
            assertTrue(content.isPivotSet());
            content.layout(0, 0, 1000, 500);
            assertEquals(0f, content.getPivotX(), 0f); assertEquals(0f, content.getPivotY(), 0f);
            assertTrue(ViewHostGeometry.restoreTransforms(content));
            assertFalse(content.isPivotSet());
            content.layout(0, 0, 800, 400);
            assertEquals(400f, content.getPivotX(), 0f); assertEquals(200f, content.getPivotY(), 0f);
        });
    }

    @Test public void childOrderChangesPreserveParentsAndInvalidRequestsDoNotPartiallyMutate() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
            CountingFrame area = new CountingFrame(context);
            View one = new View(context), two = new View(context), three = new View(context);
            area.addView(one); area.addView(two); area.addView(three);
            ViewHostGeometry.syncChildren(area, new View[]{two, one, three});
            assertEquals(3, area.added); assertEquals(0, area.removed);
            assertSame(two, area.getChildAt(0)); assertSame(one, area.getChildAt(1));
            try { ViewHostGeometry.syncChildren(area, new View[]{one, one}); fail("duplicate accepted"); }
            catch (IllegalArgumentException expected) { }
            assertEquals(3, area.getChildCount()); assertEquals(0, area.removed);
            try { ViewHostGeometry.syncChildren(area, new View[]{area}); fail("cycle accepted"); }
            catch (IllegalArgumentException expected) { }
            assertEquals(3, area.getChildCount()); assertEquals(0, area.removed);
            ViewHostGeometry.syncChildren(area, new View[]{two, one});
            assertEquals(3, area.added); assertEquals(1, area.removed);
            assertSame(two, area.getChildAt(0)); assertSame(one, area.getChildAt(1));
        });
    }

    @Test public void rejectedParentChangeRollsBackAndInvalidGeometryDoesNotMoveThePage() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
            FrameLayout original = new FrameLayout(context);
            FrameLayout rejecting = new FrameLayout(context) {
                @Override public void addView(View view, int index, ViewGroup.LayoutParams params) {
                    throw new IllegalStateException("fixture rejects new child");
                }
            };
            View child = new View(context), sibling = new View(context);
            FrameLayout.LayoutParams originalLayout = new FrameLayout.LayoutParams(100, 200);
            original.addView(sibling); original.addView(child, originalLayout);
            try { ViewHostGeometry.apply(child, rejecting, 100, 200, .5, .5, false); fail("rejection hidden"); }
            catch (IllegalStateException expected) { }
            assertSame(original, child.getParent()); assertSame(child, original.getChildAt(1));
            assertSame(originalLayout, child.getLayoutParams());
            assertFalse(ViewHostGeometry.restoreTransforms(child));
            try { ViewHostGeometry.apply(child, new FrameLayout(context), 100, 200, Double.NaN, 1, false); fail("invalid scale accepted"); }
            catch (IllegalArgumentException expected) { }
            assertSame(original, child.getParent()); assertSame(originalLayout, child.getLayoutParams());
        });
    }

    @Test public void offThreadCallsAreRejectedBeforeViewAccess() {
        try { ViewHostGeometry.apply(null, null, 100, 200, 1, 1, false); fail("off-thread call accepted"); }
        catch (IllegalStateException expected) { assertTrue(expected.getMessage().contains("UI thread")); }
    }

    private static final class CountingFrame extends FrameLayout {
        int added, removed, layouts;
        CountingFrame(Context context) { super(context); }
        @Override public void onViewAdded(View child) { super.onViewAdded(child); added++; }
        @Override public void onViewRemoved(View child) { super.onViewRemoved(child); removed++; }
        @Override public void setLayoutParams(ViewGroup.LayoutParams params) { super.setLayoutParams(params); layouts++; }
    }
}
