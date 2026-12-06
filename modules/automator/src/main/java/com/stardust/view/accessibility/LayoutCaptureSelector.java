package com.stardust.view.accessibility;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Chooses a foreground application or interactive system window. */
public final class LayoutCaptureSelector {
    private LayoutCaptureSelector() {}

    public interface Readable<T> {
        boolean isReadable(T root);
    }

    public static final class Window<T> {
        public final T root;
        public final int id;
        public final boolean application, active, focused;
        public final int layer;
        private final boolean interactiveSystem;

        public Window(T root, int id, boolean application, boolean active, boolean focused, int layer) {
            this(root, id, application, active, focused, layer, false);
        }

        public Window(T root, int id, boolean application, boolean active, boolean focused, int layer,
                      boolean interactiveSystem) {
            this.root = root;
            this.id = id;
            this.application = application;
            this.active = active;
            this.focused = focused;
            this.layer = layer;
            this.interactiveSystem = interactiveSystem;
        }

        public boolean isEligible() { return application || interactiveSystem; }
    }

    public static <T> T select(List<Window<T>> windows, T activeRoot, int activeId) {
        return select(windows, activeRoot, activeId, root -> root != null);
    }

    public static <T> T select(List<Window<T>> windows, T activeRoot, int activeId, Readable<T> readable) {
        ArrayList<Window<T>> ordered = new ArrayList<>(windows.size());
        boolean activeWindowKnown = false;
        for (Window<T> window : windows) {
            if (window.id == activeId) {
                activeWindowKnown = true;
                if (window.isEligible() && activeRoot != null && readable.isReadable(activeRoot)) return activeRoot;
            }
            if (window.isEligible() && window.root != null) ordered.add(window);
        }
        // Readability may require a bounded node traversal. Try the best-ranked window first.
        Collections.sort(ordered, (a, b) -> compare(b, a));
        for (Window<T> window : ordered) if (readable.isReadable(window.root)) return window.root;
        // Some ROMs do not expose getWindows(); an unknown active root is still usable.
        return !activeWindowKnown && activeRoot != null && readable.isReadable(activeRoot) ? activeRoot : null;
    }

    private static int compare(Window<?> a, Window<?> b) {
        if (a.active != b.active) return a.active ? 1 : -1;
        if (a.focused != b.focused) return a.focused ? 1 : -1;
        return Integer.compare(a.layer, b.layer);
    }
}
