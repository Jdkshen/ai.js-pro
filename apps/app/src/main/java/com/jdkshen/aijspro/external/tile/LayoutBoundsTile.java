package com.jdkshen.aijspro.external.tile;


import com.stardust.view.accessibility.NodeInfo;

import com.jdkshen.aijspro.ui.floating.FullScreenFloatyWindow;
import com.jdkshen.aijspro.ui.floating.layoutinspector.LayoutBoundsFloatyWindow;

public class LayoutBoundsTile extends LayoutInspectTileService {
    @Override
    protected FullScreenFloatyWindow onCreateWindow(NodeInfo capture) {
        return new LayoutBoundsFloatyWindow(capture) {
            @Override
            public void close() {
                super.close();
                inactive();
            }
        };
    }
}
