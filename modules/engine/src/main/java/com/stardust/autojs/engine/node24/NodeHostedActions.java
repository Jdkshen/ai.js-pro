package com.stardust.autojs.engine.node24;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Build;
import android.text.InputType;
import android.text.method.PasswordTransformationMethod;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import com.stardust.autojs.core.ui.widget.JsEditText;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import com.stardust.autojs.core.ui.inflater.util.Ids;

import java.util.function.BooleanSupplier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** Runs on the Node UI thread against the actual hosted root. No display-wide input or capture. */
public final class NodeHostedActions {
    private NodeHostedActions() {}

    static final class Entry {
        final View v;
        final int depth;
        int editIndex;
        Rect clip;
        Entry(View view,int d) { v=view; depth=d; }
    }

    /** Pre-order traversal of this root only. Output pagination is independent of the safety cap. */
    static final class Cursor {
        private final ArrayDeque<Entry> stack = new ArrayDeque<>();
        private int budget = ViewHostSelection.MAX_SCAN;
        boolean truncated;

        Cursor(View root) { stack.push(new Entry(root, 0)); }

        Entry next() {
            Entry entry = stack.poll();
            if (entry == null) return null;
            budget--;
            if (entry.v instanceof ViewGroup) {
                ViewGroup group = (ViewGroup) entry.v;
                int count = Math.min(group.getChildCount(), budget - stack.size());
                if (count < group.getChildCount()) truncated = true;
                for (int i = count - 1; i >= 0; i--) stack.push(new Entry(group.getChildAt(i), entry.depth + 1));
            }
            return entry;
        }
    }

    static final class Tree {
        final JSONArray nodes=new JSONArray();
        final ArrayList<EditText> edits=new ArrayList<>();
        final ArrayList<View> ordered=new ArrayList<>();
        boolean truncated, scanTruncated;
        int total;
    }

    static Tree scan(View root, JSONObject params) throws Exception {
        return scan(root,params,false);
    }

    static String idName(View view) {
        int id = view.getId();
        if (id == View.NO_ID) return null;
        String name = Ids.scriptIdName(id);
        if (name != null) return name;
        try { return view.getResources().getResourceEntryName(id); }
        catch (android.content.res.Resources.NotFoundException ignored) { return null; }
    }

    static boolean matchesId(View view, Object id) {
        if (view.getId() == View.NO_ID) return false;
        if (id instanceof Number) return view.getId() == ((Number) id).longValue();
        return id instanceof String && Ids.parseIdName((String) id).equals(idName(view));
    }

    static JSONObject boundsJson(Rect rect) throws Exception {
        return new JSONObject().put("left", rect.left).put("top", rect.top)
                .put("right", rect.right).put("bottom", rect.bottom);
    }

    static JSONObject selectorError(String code, List<View> matches, View root) throws Exception {
        JSONObject result = new JSONObject().put("code", code);
        switch (code) {
            case "NODE_DISABLED": return result.put("message","匹配的控件已禁用");
            case "NODE_NOT_VISIBLE": return result.put("message","匹配的控件不在当前视口，请先滚动");
            case "NODE_AMBIGUOUS":
                JSONArray candidates = new JSONArray();
                for (int i = 0; i < Math.min(matches.size(), ViewHostSelection.MAX_CANDIDATES); i++) {
                    View view = matches.get(i);
                    Rect clip = new Rect();
                    JSONObject n = new JSONObject().put("occurrence", i + 1);
                    if (view.getId() != View.NO_ID) n.put("id", idName(view)).put("viewId", view.getId());
                    if (visibleBounds(root, view, clip)) n.put("visibleBounds", boundsJson(clip));
                    candidates.put(n);
                }
                return result.put("message","匹配到多个控件，请指定控件 id 或点击序号 occurrence")
                        .put("candidateCount",matches.size()).put("candidates", candidates);
            case "NODE_SCAN_LIMIT": return result.put("message","控件树超出扫描上限，无法确认唯一目标");
            default: return result.put("message","未找到匹配的控件或序号");
        }
    }

    /** An overlapping sibling can live outside the page, so map both views to the same window. */
    static JSONObject hitSummary(View root, View top) throws Exception {
        String cls = top.getClass().getSimpleName();
        JSONObject summary = new JSONObject().put("cls", cls.isEmpty() ? top.getClass().getName() : cls);
        if (top.getId() != View.NO_ID) summary.put("id", idName(top)).put("viewId", top.getId());
        if (top instanceof TextView && !(top instanceof EditText) && !password(top)) {
            summary.put("text", shortText((TextView) top));
        }
        Matrix inverse = new Matrix();
        if (toWindow(root).invert(inverse)) {
            Matrix relative = new Matrix();
            relative.setConcat(inverse, toWindow(top));
            RectF bounds = new RectF(0, 0, top.getWidth(), top.getHeight());
            relative.mapRect(bounds);
            Rect rounded = new Rect();
            bounds.round(rounded);
            summary.put("bounds", boundsJson(rounded));
        }
        return summary;
    }

    private static Matrix toWindow(View view) {
        Matrix transform = new Matrix();
        for (View v = view; v.getParent() instanceof ViewGroup; ) {
            ViewGroup parent = (ViewGroup) v.getParent();
            transform.postConcat(v.getMatrix());
            transform.postTranslate(v.getLeft() - parent.getScrollX(), v.getTop() - parent.getScrollY());
            v = parent;
        }
        return transform;
    }

    private static String shortText(TextView view) {
        CharSequence value = view.getText();
        if (value == null) return "";
        int cut = Math.min(40, value.length());
        if (cut < value.length() && Character.isLowSurrogate(value.charAt(cut))) cut--;
        return value.subSequence(0, cut).toString() + (cut < value.length() ? "…" : "");
    }

    static boolean password(View view) {
        if (!(view instanceof TextView)) return false;
        TextView text=(TextView)view;
        if (text.getTransformationMethod() instanceof PasswordTransformationMethod) return true;
        int type=text.getInputType();
        int variation=type & InputType.TYPE_MASK_VARIATION;
        if ((type & InputType.TYPE_MASK_CLASS)==InputType.TYPE_CLASS_NUMBER)
            return variation==InputType.TYPE_NUMBER_VARIATION_PASSWORD;
        return (type & InputType.TYPE_MASK_CLASS)==InputType.TYPE_CLASS_TEXT
                && (variation==InputType.TYPE_TEXT_VARIATION_PASSWORD
                || variation==InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                || variation==InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD);
    }

    // offsetDescendantRectToMyCoords ignores View transforms. Apply the child
    // matrices (including translation) but deliberately exclude the host's zoom.
    private static void toRoot(View root, View child, Rect area) {
        RectF rect=new RectF(area);
        for (View v=child; v!=root; ) {
            View parent=(View)v.getParent();
            if (!v.getMatrix().isIdentity()) v.getMatrix().mapRect(rect);
            rect.offset(v.getLeft()-parent.getScrollX(),v.getTop()-parent.getScrollY());
            v=parent;
        }
        rect.round(area);
    }

    /** Natural pixels of the interactive root. A scaled host also transforms
     * getLocalVisibleRect's scroll offset. Subtracting an unscaled TextView
     * scrollX there can move a perfectly visible centered button off the page. */
    static boolean visibleBounds(View root, View child, Rect out) {
        // Honor the system's visibility check, but compute geometry in the
        // unscaled page. The child's own scroll moves content, not its viewport.
        if (!child.isShown() || !child.getLocalVisibleRect(out)) return false;
        RectF area = new RectF(0, 0, child.getWidth(), child.getHeight());
        for (View v = child; ; ) {
            if (v.getAlpha() <= 0 || v.getVisibility() != View.VISIBLE || area.isEmpty()) return false;
            if (v.getClipBounds(out) && !area.intersect(out.left, out.top, out.right, out.bottom)) return false;
            if (v == root) break;
            if (!(v.getParent() instanceof ViewGroup)) return false;
            ViewGroup parent = (ViewGroup) v.getParent();
            if (!v.getMatrix().isIdentity()) v.getMatrix().mapRect(area);
            area.offset(v.getLeft() - parent.getScrollX(), v.getTop() - parent.getScrollY());
            int w = parent.getWidth(), h = parent.getHeight();
            if (parent.getClipChildren() && !area.intersect(0, 0, w, h)) return false;
            if (parent.getClipToPadding() && (parent.getPaddingLeft() | parent.getPaddingTop()
                            | parent.getPaddingRight() | parent.getPaddingBottom()) != 0) {
                if (!area.intersect(parent.getPaddingLeft(), parent.getPaddingTop(),
                        w - parent.getPaddingRight(), h - parent.getPaddingBottom())) return false;
            }
            v = parent;
        }
        if (!area.intersect(0, 0, root.getWidth(), root.getHeight())) return false;
        area.roundOut(out);
        return !out.isEmpty();
    }

    static Tree scan(View root, JSONObject params, boolean studio) throws Exception {
        Tree tree=new Tree();
        String scope = studio ? "all" : params == null ? "auto" : params.optString("scope","auto");
        int offset = studio || params == null ? 0 : params.optInt("offset", 0);
        int limit = studio || params == null ? ViewHostSelection.MAX_PAGE
                : params.optInt("limit",ViewHostSelection.MAX_PAGE);
        if (offset < 0 || offset >= ViewHostSelection.MAX_SCAN || limit < 1 || limit > ViewHostSelection.MAX_PAGE
                || !("auto".equals(scope) || "visible".equals(scope) || "all".equals(scope)))
            throw new IllegalArgumentException("无效的查询范围或分页参数");
        List<Entry> all = new ArrayList<>(), shown = new ArrayList<>(), hidden = new ArrayList<>();
        Cursor cursor = new Cursor(root);
        for (Entry item; (item = cursor.next()) != null; ) {
            if (studio && all.size() >= limit) { tree.truncated=true; break; }
            View v=item.v;
            if (v instanceof ViewGroup && !v.isClickable() && v.getId()==View.NO_ID
                    && (studio || !ViewHostScroll.container(v))) continue;
            if (v instanceof EditText) {
                item.editIndex = tree.edits.size();
                tree.edits.add((EditText)v);
            }
            Rect clip=new Rect();
            boolean visible;
            if (studio) {
                // Studio imports use the original document visibility convention.
                visible=v.isShown() && v.getAlpha()>0f && v.getLocalVisibleRect(clip);
                if (visible) {
                    clip.offset(-v.getScrollX(), -v.getScrollY());
                    if (v!=root) toRoot(root,v,clip);
                    visible=clip.intersect(0,0,root.getWidth(),root.getHeight());
                }
            } else {
                visible=visibleBounds(root,v,clip);
            }
            if (visible) item.clip = clip;
            all.add(item);
            (visible ? shown : hidden).add(item);
        }
        List<Entry> rows = ViewHostSelection.order(scope, limit, all, shown, hidden);
        tree.total = rows.size();
        tree.scanTruncated = cursor.truncated;
        tree.truncated |= cursor.truncated || offset + limit < rows.size();
        for (int i = offset; i < Math.min(offset + limit, rows.size()); i++) {
            Entry item = rows.get(i);
            View v = item.v;
            boolean visible = item.clip != null;
            Rect bounds=new Rect(0,0,v.getWidth(),v.getHeight());
            if (v!=root) toRoot(root,v,bounds);
            JSONObject n=new JSONObject().put("i",i).put("d",item.depth)
                    .put("cls",v.getClass().getSimpleName()).put("x",bounds.left).put("y",bounds.top)
                    .put("w",bounds.width()).put("h",bounds.height()).put("cx",bounds.centerX()).put("cy",bounds.centerY())
                    .put("vis",visible).put("click",v.isClickable()).put("en",v.isEnabled()).put("focus",v.isFocused());
            if (!studio) {
                // Raw x/y/w/h remain stable when a parent clips part of a row.
                // Keep the input index stable too, including invisible fields.
                n.put("visibleBounds", visible ? boundsJson(item.clip) : JSONObject.NULL);
                if (v instanceof EditText) n.put("editIndex",item.editIndex);
                if (ViewHostScroll.container(v)) n.put("scrollable",true);
            }
            if (v.getId()!=View.NO_ID) {
                try { n.put("id",v.getResources().getResourceEntryName(v.getId())); }
                catch (android.content.res.Resources.NotFoundException ignored) {
                    n.put("viewId",v.getId());
                    String name=com.stardust.autojs.core.ui.inflater.util.Ids.scriptIdName(v.getId());
                    if (name!=null) n.put("id",name);
                }
            }
            if (studio && v instanceof EditText) {
                // The draft uses the hint as input.text. Never send the live value,
                // transformed display text or content description across this channel.
                n.put("isInput",true); // Also covers custom EditText subclasses.
                if (password(v)) n.put("password",true);
                CharSequence hint=((EditText)v).getHint();
                if (hint!=null && hint.length()>0 && hint.length()<=512) n.put("hint",hint.toString());
            } else if (v instanceof TextView && !password(v)
                    && !(studio && ((TextView)v).getEditableText()!=null)) {
                n.put("text", shortText((TextView) v));
            }
            if (studio) tree.ordered.add(designSurface(root,v,n.optString("id")));
            tree.nodes.put(n);
        }
        return tree;
    }

    // Studio wraps rounded elements in an anonymous CardView. Moving just the inner
    // label leaves the background behind and clips the hit area to the old bounds.
    private static View designSurface(View root,View child,String id) {
        if (id.startsWith("studio_") && child.getParent() instanceof androidx.cardview.widget.CardView) {
            ViewGroup shell=(ViewGroup)child.getParent();
            if (shell!=root && shell.getId()==View.NO_ID && !shell.isClickable() && shell.getChildCount()==1
                    && shell.getWidth()==child.getWidth() && shell.getHeight()==child.getHeight()
                    && child.getLeft()==0 && child.getTop()==0) return shell;
        }
        return child;
    }

    /** Rhino and QuickJS use the same traversal, clipping and edit ordering as the Node slots. */
    @androidx.annotation.Keep
    public static String performLocal(View root, String action, String paramsJson) throws Exception {
        return perform(root,action,new JSONObject(paramsJson),true).toString();
    }

    public static JSONObject perform(View root,String action,JSONObject params) throws Exception {
        return perform(root,action,params,false);
    }

    private static JSONObject perform(View root,String action,JSONObject params,boolean local) throws Exception {
        if (!root.isAttachedToWindow() || root.getWidth()<=0 || root.getHeight()<=0)
            throw new IllegalStateException("托管内容尚未完成布局");
        JSONObject out=new JSONObject().put("coordinateSpace","natural_view_pixels");
        switch (action) {
            case "query": {
                Tree tree=scan(root,params);
                int offset=params.optInt("offset",0), next=offset+tree.nodes.length();
                return out.put("nodes",tree.nodes).put("truncated",tree.truncated)
                        .put("scope",params.optString("scope","auto")).put("total",tree.total)
                        .put("scanTruncated",tree.scanTruncated).put("offset",offset)
                        .put("limit",params.optInt("limit",ViewHostSelection.MAX_PAGE))
                        .put("nextOffset",next<tree.total?next:JSONObject.NULL);
            }
            case "scroll": return ViewHostScroll.perform(root,params,out);
            case "setText": {
                int i=params.optInt("index",0);
                // Count all inputs in DFS order, without materializing a page of text.
                Cursor cursor=new Cursor(root);
                EditText target=null;
                int index=0;
                for (Entry item; (item=cursor.next())!=null; ) {
                    if (item.v instanceof EditText && index++==i) {
                        target=(EditText)item.v;
                        break;
                    }
                }
                if (target==null)
                    return out.put("code","NODE_NOT_FOUND").put("message","未找到对应 editIndex 的输入框");
                if (!visibleBounds(root,target,new Rect()))
                    return out.put("code","NODE_NOT_VISIBLE").put("message","输入框不在可见区域，请先滚动后重新查询");
                if (!target.isEnabled())
                    return out.put("code","NODE_DISABLED").put("message","输入框已禁用");
                String policy=params.optString("autofill","suppress");
                if (!policy.equals("suppress") && !policy.equals("preserve"))
                    throw new IllegalArgumentException("autofill 仅支持 suppress 或 preserve");
                boolean secret = password(target);
                writeText(target,params.getString("value"),policy.equals("suppress"));
                if (local && !secret && !password(target)) out.put("value",target.getText().toString());
                return out.put("index",i).put("length",target.length()).put("autofill",policy);
            }
            default: throw new IllegalArgumentException("不支持的节点操作");
        }
    }

    // AutofillManager can synchronously wait for a remote session on setText.
    // Only suppress the target, never the Activity or other fields. Do not
    // weaken an existing exclusion of this view and its descendants.
    static void writeText(EditText field, String value, boolean suppress) {
        if (Build.VERSION.SDK_INT >= 26 && suppress) {
            if (field instanceof JsEditText) {
                ((JsEditText) field).setHostedText(value);
                return;
            }
            int previous = field.getImportantForAutofill();
            boolean change = previous != View.IMPORTANT_FOR_AUTOFILL_NO
                    && previous != View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS;
            if (change) field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
            try {
                field.setText(value);
                field.setSelection(field.length());
            } finally {
                if (change) field.setImportantForAutofill(previous);
            }
        } else {
            field.setText(value);
            field.setSelection(field.length());
        }
    }

    public static Bitmap capture(View root) {
        return capture(root, android.graphics.Color.TRANSPARENT);
    }

    static Bitmap capture(View root, int background) {
        int w=root.getWidth(), h=root.getHeight();
        if (!root.isAttachedToWindow() || w<=0 || h<=0 || (long)w*h>8000000L)
            throw new IllegalStateException("托管内容不可截取或超过 800 万像素");
        Bitmap frame=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        try {
            if (background != android.graphics.Color.TRANSPARENT) frame.eraseColor(background);
            root.draw(new Canvas(frame));
            return frame;
        } catch (RuntimeException | Error e) { frame.recycle(); throw e; }
    }

    /** Destination was resolved under the MCP workspace. Never overwrite an existing snapshot. */
    static JSONObject writePng(Bitmap frame,JSONObject params,BooleanSupplier current) throws Exception {
        try {
            String path = params.getString("path");
            long bytes = ViewHostPng.write(frame, path, false, current);
            return new JSONObject().put("path",path).put("bytes",bytes)
                    .put("w",frame.getWidth()).put("h",frame.getHeight()).put("whole",false).put("full",false);
        } finally { frame.recycle(); }
    }
}
