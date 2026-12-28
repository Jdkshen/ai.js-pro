package com.stardust.autojs.engine.node24;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

public class ViewHostSelectionTest {
    @Test public void viewportFirstOnlyWhenThePageWouldOverflow() {
        List<Integer> all = new ArrayList<>();
        for (int i = 1; i <= 316; i++) all.add(i);
        List<Integer> visible = all.subList(309,316), hidden = all.subList(0,309);
        List<Integer> results = ViewHostSelection.order("auto",300,all,visible,hidden);
        assertEquals(visible,results.subList(0,7));
        assertEquals(hidden,results.subList(7,316));
        assertEquals(Integer.valueOf(316),results.get(6));
        assertEquals(visible,ViewHostSelection.order("visible",300,all,visible,hidden));
        assertEquals(all,ViewHostSelection.order("all",300,all,visible,hidden));
        assertEquals(Arrays.asList(1,2), ViewHostSelection.order("auto",2,Arrays.asList(1,2),
                Collections.singletonList(2),Collections.singletonList(1)));
    }

    @Test public void duplicateButtonsRequireExplicitOccurrenceAndKeepDfsOrder() {
        ViewHostSelection<String> buttons = new ViewHostSelection<>();
        buttons.add("old", true, true, false, true);
        buttons.add("disabled", true, true, true, false);
        buttons.add("one", true, true, true, true);
        buttons.add("two", true, true, true, true);
        assertEquals("NODE_AMBIGUOUS",buttons.error(0));
        assertNull(buttons.error(1));
        assertNull(buttons.error(2));
        assertEquals(Arrays.asList("one","two"),buttons.matches);
        assertEquals("NODE_NOT_FOUND",buttons.error(3));
    }

    @Test public void exactButtonOutranksTitleAndPartialMatchWithoutRetargeting() {
        ViewHostSelection<String> buttons = new ViewHostSelection<>();
        assertEquals("NODE_NOT_FOUND",buttons.error(0));
        buttons.add("save copy", false, true, true, true);
        buttons.add("title", true, false, true, true);
        buttons.add("hidden", true, true, false, true);
        assertEquals("NODE_NOT_VISIBLE",buttons.error(0));
        buttons.add("disabled", true, true, true, false);
        assertEquals("NODE_DISABLED",buttons.error(0));
        buttons.add("save", true, true, true, true);
        buttons.add("subtitle", true, false, true, true);
        assertNull(buttons.error(0));
        assertEquals(Collections.singletonList("save"),buttons.matches);
    }
}
