package com.jdkshen.aijspro.ui.floating.layoutinspector;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/** The editable positions of a read-only snapshot. All positions use canvas dp. */
final class InspectorNodeGraph<T> {
    private static final float MARGIN = 16f;
    private static final float COLUMN_STEP = 210f;
    private static final float ROW_STEP = 76f;

    static final class Card<T> {
        final int id;
        final T node;
        final Card<T> parent;
        final int depth;
        private final List<Card<T>> children = new ArrayList<>();
        private float x;
        private float y;
        private float firstChildY;
        private float lastChildY;
        private boolean moved;
        private boolean visible;
        private boolean hasChildren;
        private boolean expanded;

        private Card(int id, T node, Card<T> parent) {
            this.id = id;
            this.node = node;
            this.parent = parent;
            depth = parent == null ? 0 : parent.depth + 1;
        }

        float x() { return x; }
        float y() { return y; }
        boolean visible() { return visible; }
        boolean hasChildren() { return hasChildren; }
        boolean expanded() { return expanded; }
    }

    private final Function<T, List<T>> readChildren;
    private final IdentityHashMap<T, Card<T>> byNode = new IdentityHashMap<>();
    private final List<Card<T>> indexed = new ArrayList<>();
    private final List<Card<T>> visible = new ArrayList<>();
    private final List<Card<T>> visibleCards = Collections.unmodifiableList(visible);
    private final Set<Card<T>> expanded = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Card<T>> filteredCollapsed = Collections.newSetFromMap(new IdentityHashMap<>());
    private T root;
    private T selected;
    private InspectorHierarchyFilter<T> filter;

    InspectorNodeGraph(Function<T, List<T>> readChildren) {
        this.readChildren = readChildren;
    }

    void setRoot(T root, T selected) {
        if (this.root == root) {
            select(selected);
            return;
        }
        this.root = root;
        filter = null;
        expanded.clear();
        filteredCollapsed.clear();
        byNode.clear();
        indexed.clear();
        if (root != null) {
            Card<T> rootCard = addCard(root, null);
            expanded.add(rootCard);
            for (int i = 0; i < indexed.size(); i++) {
                Card<T> parent = indexed.get(i);
                for (T node : readChildren.apply(parent.node)) {
                    if (node != null && !byNode.containsKey(node)) {
                        parent.children.add(addCard(node, parent));
                    }
                }
            }
        }
        this.selected = byNode.containsKey(selected) ? selected : null;
        openAncestors(byNode.get(this.selected));
        layoutCards();
    }

    void setFilter(InspectorHierarchyFilter<T> filter) {
        if (this.filter == filter) return;
        this.filter = filter;
        filteredCollapsed.clear();
        layoutCards();
    }

    void select(T node) {
        if (node != null && !byNode.containsKey(node)) return;
        if (selected == node) return;
        selected = node;
        if (openAncestors(byNode.get(node))) layoutCards();
    }

    T selection() {
        return selected;
    }

    List<Card<T>> cards() {
        return visibleCards;
    }

    Card<T> card(T node) {
        return byNode.get(node);
    }

    Card<T> cardById(int id) {
        return id > 0 && id <= indexed.size() ? indexed.get(id - 1) : null;
    }

    void toggle(Card<T> card) {
        if (!isVisible(card) || !card.hasChildren) return;
        if (filter == null) {
            if (!expanded.remove(card)) expanded.add(card);
        } else {
            if (!filteredCollapsed.remove(card)) filteredCollapsed.add(card);
        }
        layoutCards();
    }

    void move(Card<T> card, float x, float y) {
        if (!isVisible(card) || Float.isNaN(x) || Float.isNaN(y)
                || Float.isInfinite(x) || Float.isInfinite(y)) return;
        if (card.x == x && card.y == y) return;
        card.moved = true;
        card.x = x;
        card.y = y;
    }

    void resetPositions() {
        for (Card<T> card : indexed) card.moved = false;
        layoutCards();
    }

    private Card<T> addCard(T node, Card<T> parent) {
        Card<T> card = new Card<>(indexed.size() + 1, node, parent);
        byNode.put(node, card);
        indexed.add(card);
        return card;
    }

    private boolean isVisible(Card<T> card) {
        return card != null && card.visible && byNode.get(card.node) == card;
    }

    private boolean openAncestors(Card<T> card) {
        boolean changed = false;
        for (Card<T> parent = card == null ? null : card.parent; parent != null; parent = parent.parent) {
            boolean expandedParent = expanded.add(parent);
            boolean uncollapsedParent = filteredCollapsed.remove(parent);
            changed = expandedParent || uncollapsedParent || changed;
        }
        return changed;
    }

    private void layoutCards() {
        for (Card<T> card : visible) card.visible = false;
        visible.clear();
        if (root == null || (filter != null && !filter.shows(root))) return;
        ArrayDeque<Card<T>> pending = new ArrayDeque<>();
        pending.push(byNode.get(root));
        while (!pending.isEmpty()) {
            Card<T> card = pending.pop();
            card.visible = true;
            card.lastChildY = Float.NaN;
            visible.add(card);
            if (filter == null) {
                card.hasChildren = !card.children.isEmpty();
                card.expanded = card.hasChildren && expanded.contains(card);
                if (card.expanded) {
                    for (int i = card.children.size() - 1; i >= 0; i--) pending.push(card.children.get(i));
                }
            } else {
                List<T> children = filter.children(card.node);
                card.hasChildren = !children.isEmpty();
                card.expanded = card.hasChildren && !filteredCollapsed.contains(card);
                if (card.expanded) {
                    for (int i = children.size() - 1; i >= 0; i--) {
                        Card<T> child = byNode.get(children.get(i));
                        if (child != null && child.parent == card) pending.push(child);
                    }
                }
            }
        }
        positionVisibleCards();
    }

    private void positionVisibleCards() {
        float nextLeafY = 0f;
        // Each visible subtree occupies consecutive leaf slots. Reverse preorder
        // places descendants first without recursion, even for very deep snapshots.
        for (int i = visible.size() - 1; i >= 0; i--) {
            Card<T> card = visible.get(i);
            float layoutY;
            if (Float.isNaN(card.lastChildY)) {
                layoutY = nextLeafY;
                nextLeafY -= ROW_STEP;
            } else {
                layoutY = (card.firstChildY + card.lastChildY) / 2f;
            }
            Card<T> parent = card.parent;
            if (parent != null) {
                if (Float.isNaN(parent.lastChildY)) parent.lastChildY = layoutY;
                parent.firstChildY = layoutY;
            }
            if (!card.moved) {
                card.x = MARGIN + card.depth * COLUMN_STEP;
                card.y = layoutY;
            }
        }
        float offset = MARGIN - (nextLeafY + ROW_STEP);
        for (Card<T> card : visible) {
            if (!card.moved) card.y += offset;
        }
    }
}
