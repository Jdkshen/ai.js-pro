package com.stardust.autojs.engine.node24;

import java.util.ArrayList;
import java.util.List;

/** Presentation order and matching policy independent of Android or the selected engine. */
final class ViewHostSelection<T> {
    static final int MAX_SCAN = 4096;
    static final int MAX_PAGE = 300;
    static final int MAX_CANDIDATES = 8;

    /** Keep small unpaged responses in their original order. Paging never affects editIndex. */
    static <T> List<T> order(String scope, int limit, List<T> all, List<T> visible, List<T> hidden) {
        if ("visible".equals(scope)) return visible;
        if ("all".equals(scope) || all.size() <= limit) return all;
        List<T> ordered = new ArrayList<>(all.size());
        ordered.addAll(visible);
        ordered.addAll(hidden);
        return ordered;
    }

    private int rank;
    private boolean disabled;
    final List<T> matches = new ArrayList<>();

    // Exact beats substring even when off-screen. A disabled exact button should
    // not turn into a click on a similarly named label or a substring match.
    void add(T candidate, boolean exact, boolean clickable, boolean visible, boolean enabled) {
        int priority = (exact ? 3 : 1) + (clickable ? 1 : 0);
        if (priority < rank) return;
        if (priority > rank) {
            matches.clear();
            disabled = false;
            rank = priority;
        }
        if (!visible) return;
        if (enabled) matches.add(candidate);
        else disabled = true;
    }

    String error(int occurrence) {
        if (rank == 0) return "NODE_NOT_FOUND";
        if (matches.isEmpty()) return disabled ? "NODE_DISABLED" : "NODE_NOT_VISIBLE";
        if (occurrence > matches.size()) return "NODE_NOT_FOUND";
        if (occurrence == 0 && matches.size() > 1) return "NODE_AMBIGUOUS";
        return null;
    }
}
