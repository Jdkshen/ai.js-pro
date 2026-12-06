package com.jdkshen.aijspro.ui.floating.layoutinspector;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class InspectorHierarchyFilterTest {
    @Test public void keepsOnlyMatchesAndTheirAncestorPathsInTreeOrder() {
        Node first = new Node("android.widget.TextView");
        Node unrelated = new Node("ImageView");
        Node second = new Node("TextView");
        Node branch = new Node("FrameLayout", first, unrelated, second);
        Node root = new Node("Root", new Node("Other"), branch);

        InspectorHierarchyFilter<Node> result = InspectorHierarchyFilter.build(root, node -> node.children,
                node -> InspectorHierarchyFilter.contains(node.name, "textview"));

        assertEquals(6, result.total());
        assertEquals(2, result.matchCount());
        assertEquals(Arrays.asList(branch), result.children(root));
        assertEquals(Arrays.asList(first, second), result.children(branch));
        assertSame(second, result.children(branch).get(1));
        assertTrue(result.shows(branch));
        assertFalse(result.matches(branch));
        assertFalse(result.shows(unrelated));
    }

    @Test public void keepsDistinctMatchingInstancesWithIdenticalLabels() {
        Node first = new Node("重复节点");
        Node second = new Node("重复节点");
        Node root = new Node("Root", first, second);
        InspectorHierarchyFilter<Node> result = InspectorHierarchyFilter.build(root, node -> node.children,
                node -> InspectorHierarchyFilter.contains(node.name, "重复"));

        assertEquals(2, result.matchCount());
        assertTrue(result.matches(first));
        assertTrue(result.matches(second));
        assertSame(first, result.children(root).get(0));
        assertSame(second, result.children(root).get(1));
    }

    @Test public void zeroMatchesHidesTheRootAndStillReportsTotal() {
        Node root = new Node("Root", new Node("TextView"));
        InspectorHierarchyFilter<Node> result = InspectorHierarchyFilter.build(root, node -> node.children,
                node -> false);

        assertEquals(2, result.total());
        assertEquals(0, result.matchCount());
        assertFalse(result.shows(root));
        assertTrue(result.children(root).isEmpty());
    }

    @Test public void interruptedScanReleasesWorkWithoutPublishingPartialResults() {
        Node root = new Node("Root");
        Thread.currentThread().interrupt();
        try {
            assertNull(InspectorHierarchyFilter.build(root, node -> node.children, node -> true));
        } finally {
            Thread.interrupted();
        }
    }

    private static final class Node {
        final String name;
        final List<Node> children;

        Node(String name, Node... children) {
            this.name = name;
            this.children = Arrays.asList(children);
        }
    }
}
