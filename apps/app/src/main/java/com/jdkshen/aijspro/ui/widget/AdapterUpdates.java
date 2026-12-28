package com.jdkshen.aijspro.ui.widget;

import androidx.recyclerview.widget.RecyclerView;

/** For positional lists without stable IDs. Call immediately after replacing the data. */
public final class AdapterUpdates {
    private AdapterUpdates() {}

    public static void replace(RecyclerView.Adapter<?> adapter, int previousCount) {
        int count = adapter.getItemCount();
        int shared = Math.min(previousCount, count);
        if (shared > 0) adapter.notifyItemRangeChanged(0, shared);
        if (previousCount > count) adapter.notifyItemRangeRemoved(count, previousCount - count);
        if (count > previousCount) adapter.notifyItemRangeInserted(previousCount, count - previousCount);
    }
}
