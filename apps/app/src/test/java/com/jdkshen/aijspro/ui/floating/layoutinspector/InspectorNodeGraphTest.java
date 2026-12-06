package com.jdkshen.aijspro.ui.floating.layoutinspector;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class InspectorNodeGraphTest {
    @Test public void initiallyOpensSelectedPathAndUsesOriginalNodeIdentity() {
        Node selected = new Node("duplicate");
        Node other = new Node("duplicate");
        Node branch = new Node("branch", selected);
        Node anotherBranch = new Node("other branch", other);
        Node root = new Node("root", branch, anotherBranch);
        InspectorNodeGraph<Node> graph = graph(root, selected);

        assertEquals(Arrays.asList(graph.card(root), graph.card(branch), graph.card(selected),
                graph.card(anotherBranch)), graph.cards());
        assertSame(selected, graph.selection());
        assertSame(graph.card(branch), graph.card(selected).parent);
        assertSame(branch, graph.card(selected).parent.node);
        assertSame(graph.card(other), graph.cardById(graph.card(other).id));
        assertFalse(graph.card(other).visible());

        graph.toggle(graph.card(anotherBranch));
        assertTrue(graph.card(other).visible());
        assertSame(other, graph.card(other).node);
        assertSame(selected, graph.selection());
    }

    @Test public void depthsAdvanceRightWhileCompactRowsCenterParents() {
        Node first = new Node("first");
        Node middle = new Node("middle");
        Node last = new Node("last");
        Node other = new Node("other");
        Node top = new Node("top branch", first, middle, last);
        Node bottom = new Node("bottom branch", other);
        Node root = new Node("root", top, bottom);
        InspectorNodeGraph<Node> graph = graph(root, first);
        InspectorNodeGraph.Card<Node> rootCard = graph.card(root);
        InspectorNodeGraph.Card<Node> topCard = graph.card(top);
        InspectorNodeGraph.Card<Node> bottomCard = graph.card(bottom);
        InspectorNodeGraph.Card<Node> firstCard = graph.card(first);
        InspectorNodeGraph.Card<Node> middleCard = graph.card(middle);
        InspectorNodeGraph.Card<Node> lastCard = graph.card(last);
        InspectorNodeGraph.Card<Node> otherCard = graph.card(other);

        graph.toggle(bottomCard);
        assertEquals(topCard.x(), bottomCard.x(), 0f);
        assertEquals(firstCard.x(), otherCard.x(), 0f);
        assertEquals(210f, topCard.x() - rootCard.x(), 0f);
        assertEquals(210f, firstCard.x() - topCard.x(), 0f);
        assertEquals(76f, middleCard.y() - firstCard.y(), 0f);
        assertEquals(76f, lastCard.y() - middleCard.y(), 0f);
        assertEquals(76f, otherCard.y() - lastCard.y(), 0f);
        assertEquals((firstCard.y() + lastCard.y()) / 2f, topCard.y(), 0f);
        assertEquals(otherCard.y(), bottomCard.y(), 0f);
        assertEquals((topCard.y() + bottomCard.y()) / 2f, rootCard.y(), 0f);

        float topY = topCard.y();
        graph.move(lastCard, -50f, 25f);
        graph.toggle(bottomCard);
        graph.toggle(bottomCard);
        assertEquals(topY, topCard.y(), 0f);
        assertEquals(-50f, lastCard.x(), 0f);
        assertEquals(25f, lastCard.y(), 0f);
        graph.resetPositions();
        assertEquals((firstCard.y() + lastCard.y()) / 2f, topCard.y(), 0f);
    }

    @Test public void draggingMovesOnlyTheCardAndKeepsItsOriginalEdges() {
        Node leaf = new Node("leaf");
        Node branch = new Node("branch", leaf);
        Node root = new Node("root", branch);
        InspectorNodeGraph<Node> graph = graph(root, leaf);
        InspectorNodeGraph.Card<Node> parent = graph.card(branch);
        InspectorNodeGraph.Card<Node> child = graph.card(leaf);
        float parentX = parent.x();
        float parentY = parent.y();

        graph.move(child, -40f, 200f);
        assertEquals(-40f, child.x(), 0f);
        assertEquals(200f, child.y(), 0f);
        assertEquals(parentX, parent.x(), 0f);
        assertEquals(parentY, parent.y(), 0f);
        assertSame(parent, child.parent);
        assertEquals(Arrays.asList(leaf), branch.children);
        assertSame(leaf, graph.selection());
    }

    @Test public void filterAndBranchCollapseKeepMovedPositionsAndRestoreTheirProjection() {
        Node match = new Node("hit");
        Node unrelated = new Node("other");
        Node branch = new Node("branch", match);
        Node root = new Node("root", unrelated, branch);
        InspectorNodeGraph<Node> graph = graph(root, null);
        InspectorNodeGraph.Card<Node> rootCard = graph.card(root);
        InspectorNodeGraph.Card<Node> branchCard = graph.card(branch);
        InspectorNodeGraph.Card<Node> matchCard = graph.card(match);
        graph.move(branchCard, 170f, 350f);

        InspectorHierarchyFilter<Node> filter = InspectorHierarchyFilter.build(
                root, node -> node.children, node -> node == match);
        graph.setFilter(filter);
        assertEquals(Arrays.asList(rootCard, branchCard, matchCard), graph.cards());
        assertFalse(graph.card(unrelated).visible());
        assertEquals(170f, branchCard.x(), 0f);
        graph.move(matchCard, 220f, 520f);
        graph.toggle(branchCard);
        assertFalse(matchCard.visible());
        graph.toggle(branchCard);
        assertEquals(520f, matchCard.y(), 0f);

        graph.setFilter(null);
        assertEquals(Arrays.asList(rootCard, graph.card(unrelated), branchCard), graph.cards());
        assertFalse(matchCard.visible());
        graph.select(match);
        assertTrue(matchCard.visible());
        assertEquals(520f, matchCard.y(), 0f);
        assertEquals(350f, branchCard.y(), 0f);
        assertSame(branchCard, matchCard.parent);
    }

    @Test public void resetRestoresLayoutAndSnapshotReplacementRejectsOldCard() {
        Node first = new Node("first");
        Node root = new Node("root", first);
        InspectorNodeGraph<Node> graph = graph(root, first);
        InspectorNodeGraph.Card<Node> firstCard = graph.card(first);
        float expectedX = firstCard.x();
        float expectedY = firstCard.y();
        graph.move(firstCard, 240f, 420f);
        graph.setRoot(root, first);
        assertSame(firstCard, graph.card(first));
        assertEquals(240f, firstCard.x(), 0f);
        graph.resetPositions();
        assertEquals(expectedX, firstCard.x(), 0f);
        assertEquals(expectedY, firstCard.y(), 0f);

        Node replacement = new Node("first");
        graph.setRoot(new Node("root", replacement), replacement);
        graph.move(firstCard, 30f, 70f);
        assertNull(graph.card(first));
        assertEquals(expectedX, firstCard.x(), 0f);
        assertEquals(expectedX, graph.card(replacement).x(), 0f);
        assertSame(replacement, graph.selection());
    }

    @Test public void traversesDeepSelectedBranchesWithoutRecursiveCalls() {
        Node leaf = new Node("leaf");
        Node root = leaf;
        for (int i = 0; i < 12000; i++) root = new Node("parent", root);

        InspectorNodeGraph<Node> graph = graph(root, leaf);

        assertEquals(12001, graph.cards().size());
        assertSame(leaf, graph.cards().get(12000).node);
        assertTrue(graph.card(leaf).visible());
        assertEquals(12000, graph.card(leaf).depth);
    }

    private static InspectorNodeGraph<Node> graph(Node root, Node selected) {
        InspectorNodeGraph<Node> graph = new InspectorNodeGraph<>(node -> node.children);
        graph.setRoot(root, selected);
        return graph;
    }

    private static final class Node {
        final String name;
        final List<Node> children;

        Node(String name, Node... children) {
            this.name = name;
            this.children = Arrays.asList(children);
        }

        @Override public boolean equals(Object other) {
            return other instanceof Node && name.equals(((Node) other).name);
        }

        @Override public int hashCode() {
            return name.hashCode();
        }
    }
}
