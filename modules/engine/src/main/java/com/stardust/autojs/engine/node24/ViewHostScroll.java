package com.stardust.autojs.engine.node24;

import android.graphics.Rect;
import android.view.View;
import android.webkit.WebView;
import android.widget.AbsListView;
import android.widget.ScrollView;

import androidx.core.widget.NestedScrollView;
import androidx.recyclerview.widget.RecyclerView;

import org.json.JSONObject;

/** Synchronous scroll of a visible, attached container inside the requested page or modal. */
final class ViewHostScroll {
    private ViewHostScroll() {}

    static boolean container(View v) {
        return v instanceof ScrollView || v instanceof NestedScrollView
                || v instanceof AbsListView || v instanceof RecyclerView || v instanceof WebView;
    }

    static JSONObject perform(View root, JSONObject params, JSONObject out) throws Exception {
        int dy = params.getInt("dy");
        if (dy == 0 || dy < -1_000_000 || dy > 1_000_000)
            return out.put("code","INVALID_ARGUMENT").put("message","dy 必须为非零像素，绝对值不超过 1000000");
        Object id = params.opt("id");
        ViewHostSelection<View> candidates = new ViewHostSelection<>();
        NodeHostedActions.Cursor cursor = new NodeHostedActions.Cursor(root);
        for (NodeHostedActions.Entry item; (item = cursor.next()) != null;) {
            View v = item.v;
            if (id != null && !NodeHostedActions.matchesId(v, id)) continue;
            if (!container(v)) continue;
            // An empty inner list should not compete with its scrolling parent.
            if (id == null && !v.canScrollVertically(1) && !v.canScrollVertically(-1)) continue;
            candidates.add(v, true, true, NodeHostedActions.visibleBounds(root, v, new Rect()), v.isEnabled());
        }
        String code = cursor.truncated ? "NODE_SCAN_LIMIT" : candidates.error(0);
        if (code != null) {
            JSONObject failure = NodeHostedActions.selectorError(code, candidates.matches, root);
            if ("NODE_AMBIGUOUS".equals(code)) failure.put("message","多个可见滚动容器，请指定控件 id");
            if ("NODE_NOT_FOUND".equals(code)) failure.put("message","没有匹配的垂直滚动容器");
            return failure;
        }
        View target = candidates.matches.get(0);
        Rect clip = new Rect();
        if (!target.isEnabled() || !NodeHostedActions.visibleBounds(root, target, clip))
            return out.put("code","NODE_NOT_VISIBLE").put("message","滚动容器已失效，请重新查询");

        if (target.getId() != View.NO_ID)
            out.put("id", NodeHostedActions.idName(target)).put("viewId", target.getId());
        boolean canMove = target.canScrollVertically(Integer.signum(dy));
        boolean moved;
        if (target instanceof RecyclerView) {
            // RecyclerView recycles rows instead of moving View.scrollY. Use
            // its consumed delta, not the requested amount or a posted guess.
            RecyclerView list = (RecyclerView)target;
            if (list.isComputingLayout() || list.isLayoutSuppressed())
                return out.put("code","VIEW_NOT_READY").put("message","列表正在布局，请稍后重试");
            int before = list.computeVerticalScrollOffset();
            int[] consumed = {0};
            RecyclerView.OnScrollListener listener = new RecyclerView.OnScrollListener() {
                @Override public void onScrolled(RecyclerView rv, int dx, int dy) { consumed[0] += dy; }
            };
            if (canMove) {
                list.addOnScrollListener(listener);
                try { list.scrollBy(0, dy); }
                finally { list.removeOnScrollListener(listener); }
            }
            moved = consumed[0] != 0;
            out.put("consumedDy",consumed[0]).put("offsetType","scrollbar")
                    .put("beforeY",before).put("afterY",list.computeVerticalScrollOffset());
        } else if (target instanceof AbsListView) {
            AbsListView list = (AbsListView)target;
            int position = list.getFirstVisiblePosition(), top = firstTop(list);
            if (canMove) list.scrollListBy(dy);
            moved = position != list.getFirstVisiblePosition() || top != firstTop(list);
            out.put("offsetType","firstChildTop").put("beforePosition",position)
                    .put("afterPosition",list.getFirstVisiblePosition())
                    .put("beforeY",top).put("afterY",firstTop(list));
        } else {
            int before = target.getScrollY();
            if (canMove) target.scrollBy(0,dy);
            int after = target.getScrollY();
            moved = before != after;
            out.put("offsetType","scrollY").put("beforeY",before).put("afterY",after)
                    .put("consumedDy",after - before);
        }
        return out.put("scrolled",moved).put("dy",dy).put("visibleBounds",NodeHostedActions.boundsJson(clip))
                .put("canScrollUp",target.canScrollVertically(-1)).put("canScrollDown",target.canScrollVertically(1));
    }

    private static int firstTop(AbsListView list) {
        return list.getChildCount() == 0 ? 0 : list.getChildAt(0).getTop();
    }
}
