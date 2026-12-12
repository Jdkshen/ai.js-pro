package com.jdkshen.aijspro.ui.floating.layoutinspector;

import android.content.Context;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

@RunWith(AndroidJUnit4.class)
public class InspectorControlsRowTest {
    @Test
    public void narrowPanelStacksControlsAndListUsesOneRow() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
            LinearLayout actions = actions(context);
            InspectorControlsRow row = new InspectorControlsRow(context, new View(context), actions,
                    108, 192, 48, 48);
            measure(row, 280);
            assertEquals(LinearLayout.VERTICAL, row.getOrientation());
            assertEquals(96, row.getMeasuredHeight());
            assertEquals(48, row.getChildAt(1).getTop());
            assertEquals(48, actions.getChildAt(3).getWidth());
            assertEquals(280, row.getChildAt(1).getRight());

            measure(row, 360);
            assertEquals(LinearLayout.HORIZONTAL, row.getOrientation());
            assertEquals(48, row.getMeasuredHeight());
            assertEquals(360, row.getChildAt(1).getRight());

            row.setActionsVisible(false);
            measure(row, 280);
            assertEquals(LinearLayout.HORIZONTAL, row.getOrientation());
            assertEquals(48, row.getMeasuredHeight());
            assertEquals(View.GONE, row.getChildAt(1).getVisibility());
        });
    }

    @Test
    public void veryNarrowPanelKeepsAllActionTargetsScrollable() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
            LinearLayout actions = actions(context);
            InspectorControlsRow row = new InspectorControlsRow(context, new View(context), actions,
                    108, 192, 48, 48);
            measure(row, 160);
            HorizontalScrollView toolbar = (HorizontalScrollView) row.getChildAt(1);
            assertEquals(160, toolbar.getWidth());
            assertEquals(192, actions.getWidth());
            assertTrue(toolbar.canScrollHorizontally(1));
            toolbar.scrollTo(32, 0);
            assertEquals(32, toolbar.getScrollX());
        });
    }

    private LinearLayout actions(Context context) {
        LinearLayout actions = new LinearLayout(context);
        for (int index = 0; index < 4; index++) {
            actions.addView(new View(context), new LinearLayout.LayoutParams(48, 48));
        }
        return actions;
    }

    private void measure(View row, int width) {
        row.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(256, View.MeasureSpec.AT_MOST));
        row.layout(0, 0, width, row.getMeasuredHeight());
    }
}
