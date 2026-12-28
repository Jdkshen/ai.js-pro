package com.jdkshen.aijspro.ui.floating.layoutinspector;

import com.jdkshen.aijspro.autojs.AutoJs;
import android.graphics.Rect;
import com.jdkshen.aijspro.vd.VdInspectionTarget;
import com.stardust.view.accessibility.LayoutInspector;
import com.stardust.view.accessibility.NodeInfo;
import java.util.*;

final class InspectorSession {
    NodeInfo root, selected;
    VdInspectionTarget target;

    Rect bounds(NodeInfo node) {
        Rect src = node.getBoundsInScreen();
        if (target == null) return new Rect(src);
        if (!node.getVisibleToUser()) return new Rect();
        return new Rect(target.xEdge(src.left), target.yEdge(src.top),
                target.xEdge(src.right), target.yEdge(src.bottom));
    }
    String source = "当前页面快照";
    final List<LayoutInspector.CapturedWindow> windows = new ArrayList<>();
    final List<NodeInfo> nodes = new ArrayList<>(), matches = new ArrayList<>();
    final IdentityHashMap<NodeInfo, Integer> indices = new IdentityHashMap<>();
    String query = "";
    String hierarchyQuery = "";
    boolean hierarchyDiagram = true;
    InspectorNodeGraph<NodeInfo> hierarchyGraph;
    boolean matchCase, searchOpen;
    int matchIndex = -1;
    float searchX = -1, searchY = -1;
    int hierarchyBarX = -1, hierarchyBarY = -1;
    Set<String> properties;
    InspectorSession(NodeInfo root) {
        this.root = root;
        if (!InspectorProcessBridge.isRendererProcess(com.stardust.app.GlobalAppContext.get())) {
            LayoutInspector inspector = AutoJs.getInstance().getLayoutInspector();
            if (inspector.getCapture() == root) windows.addAll(inspector.getCapturedWindows());
        }
        indexRoot();
    }
    InspectorSession(NodeInfo root, List<LayoutInspector.CapturedWindow> windows) {
        this.root = root;
        this.windows.addAll(windows);
        indexRoot();
    }
    void indexRoot() {
        nodes.clear(); indices.clear(); matches.clear(); matchIndex = -1;
        ArrayDeque<NodeInfo> queue = new ArrayDeque<>(); queue.add(root);
        while (!queue.isEmpty()) {
            NodeInfo node = queue.removeFirst();
            if (indices.containsKey(node)) continue;
            indices.put(node, nodes.size()); nodes.add(node); queue.addAll(node.getChildren());
        }
    }
}
