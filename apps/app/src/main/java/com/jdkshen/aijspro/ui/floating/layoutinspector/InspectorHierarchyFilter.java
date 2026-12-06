package com.jdkshen.aijspro.ui.floating.layoutinspector;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/** Filters a snapshot while retaining the original node objects and their ancestor paths. */
final class InspectorHierarchyFilter<T> {
    private final IdentityHashMap<T, List<T>> visibleChildren = new IdentityHashMap<>();
    private final Set<T> matches = Collections.newSetFromMap(new IdentityHashMap<>());
    private final int total;

    private InspectorHierarchyFilter(int total) {
        this.total = total;
    }

    static <T> InspectorHierarchyFilter<T> build(T root, Function<T, List<T>> children, Predicate<T> match) {
        ArrayList<T> nodes = new ArrayList<>();
        IdentityHashMap<T, T> parents = new IdentityHashMap<>();
        nodes.add(root);
        parents.put(root, null);
        for (int i = 0; i < nodes.size(); i++) {
            if (Thread.currentThread().isInterrupted()) return null;
            T parent = nodes.get(i);
            for (T child : children.apply(parent)) {
                if (child != null && !parents.containsKey(child)) {
                    nodes.add(child);
                    parents.put(child, parent);
                }
            }
        }

        InspectorHierarchyFilter<T> result = new InspectorHierarchyFilter<>(nodes.size());
        if (match == null) return result;
        Set<T> visible = Collections.newSetFromMap(new IdentityHashMap<>());
        for (T node : nodes) {
            if (Thread.currentThread().isInterrupted()) return null;
            if (!match.test(node)) continue;
            result.matches.add(node);
            for (T ancestor = node; ancestor != null && visible.add(ancestor); ancestor = parents.get(ancestor)) {
                // An already visible ancestor has its entire parent path.
            }
        }
        for (T node : nodes) {
            if (Thread.currentThread().isInterrupted()) return null;
            if (!visible.contains(node)) continue;
            result.visibleChildren.put(node, new ArrayList<>());
            T parent = parents.get(node);
            if (parent != null) result.visibleChildren.get(parent).add(node);
        }
        return result;
    }

    static boolean contains(String field, String lowerQuery) {
        return field != null && field.toLowerCase(Locale.ROOT).contains(lowerQuery);
    }

    int total() { return total; }
    int matchCount() { return matches.size(); }
    boolean matches(T node) { return matches.contains(node); }
    boolean shows(T node) { return visibleChildren.containsKey(node); }

    List<T> children(T node) {
        List<T> children = visibleChildren.get(node);
        return children == null ? Collections.emptyList() : children;
    }
}
