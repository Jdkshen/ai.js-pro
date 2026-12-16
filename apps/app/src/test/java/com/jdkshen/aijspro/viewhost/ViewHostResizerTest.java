package com.jdkshen.aijspro.viewhost;

import org.junit.Test;
import static org.junit.Assert.*;

public class ViewHostResizerTest {
    @Test public void directDragsPreserveFingerDistance() {
        assertEquals(135, ViewHostResizer.widthDelta(135, 0, 1080, 2160));
        assertEquals(-135, ViewHostResizer.widthDelta(0, -270, 1080, 2160));
        assertEquals(135, ViewHostResizer.widthDelta(135, 270, 1080, 2160));
        assertEquals(0, ViewHostResizer.widthDelta(0, 0, 1080, 2160));
    }

    @Test public void crossingTheDiagonalDoesNotSwitchBetweenUnrelatedWidths() {
        for (int dx : new int[]{-300, -120, 120, 300}) {
            int a=ViewHostResizer.widthDelta(dx, dx-1, 1080, 2160);
            int b=ViewHostResizer.widthDelta(dx, dx+1, 1080, 2160);
            assertTrue(Math.abs(a-b)<=2);
            assertEquals(-a,ViewHostResizer.widthDelta(-dx,1-dx,1080,2160));
        }
    }

    @Test public void monotonicPathKeepsTheSameHeading() {
        for (int h : new int[]{480, 1080, 2248}) {
            for (float ratio : new float[]{0.1f,0.95f,1f,1.05f,2f}) {
                int last=0;
                for (int x=1;x<=720;x++) {
                    int delta=ViewHostResizer.widthDelta(x,x*ratio,1080,h);
                    assertTrue(delta>=last);
                    last=delta;
                }
            }
        }
    }
}
