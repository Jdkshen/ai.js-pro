package com.stardust.autojs.core.ui.inflater;

import com.stardust.autojs.core.ui.inflater.util.Ids;
import org.junit.Test;
import static org.junit.Assert.*;

public class StudioScriptIdsTest {
    @Test public void roundTripDoesNotAllocateForUnknownResourceIds() {
        int id=Ids.parse("@+id/runningTitle");
        assertEquals("runningTitle",Ids.scriptIdName(id));
        assertEquals(id,Ids.parse("@id/runningTitle"));
        assertEquals(id,Ids.parse("runningTitle"));
        assertNull(Ids.scriptIdName(-1));
        assertNull(Ids.scriptIdName(Integer.MIN_VALUE));
        assertNull(Ids.scriptIdName(0x7f010002));
    }
}
