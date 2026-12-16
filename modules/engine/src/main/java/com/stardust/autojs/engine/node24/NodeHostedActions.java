package com.stardust.autojs.engine.node24;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.RectF;
import android.text.InputType;
import android.text.method.PasswordTransformationMethod;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.function.BooleanSupplier;
import java.util.ArrayDeque;
import java.util.ArrayList;

/** Runs on the Node UI thread against the actual hosted root. No display-wide input or capture. */
public final class NodeHostedActions {
    private NodeHostedActions() {}

    private static final class Entry {
        final View v;
        final int depth;
        Entry(View view,int d) { v=view; depth=d; }
    }

    static final class Tree {
        final JSONArray nodes=new JSONArray();
        final ArrayList<EditText> edits=new ArrayList<>();
        final ArrayList<View> ordered=new ArrayList<>();
        boolean truncated;
        Rect hit;
        TextView label;
    }

    static Tree scan(View root, String search) throws Exception {
        return scan(root,search,false);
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

    static Tree scan(View root, String search, boolean studio) throws Exception {
        Tree tree=new Tree();
        boolean exactLabel=false;
        ArrayDeque<Entry> stack=new ArrayDeque<>();
        stack.push(new Entry(root,0));
        int budget=4096, included=0;
        while (!stack.isEmpty()) {
            if (--budget<0 || included>=300) { tree.truncated=true; break; }
            Entry item=stack.pop();
            View v=item.v;
            if (v instanceof ViewGroup) {
                ViewGroup group=(ViewGroup)v;
                int count=Math.min(group.getChildCount(),Math.max(0,budget-stack.size()));
                if (count!=group.getChildCount()) tree.truncated=true;
                for (int i=count-1;i>=0;i--) stack.push(new Entry(group.getChildAt(i),item.depth+1));
                if (!v.isClickable() && v.getId()==View.NO_ID) continue;
            }
            included++;
            Rect bounds=new Rect(0,0,v.getWidth(),v.getHeight());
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
            if (search!=null) {
                if (!visible || !v.isEnabled() || !(v instanceof TextView)) continue;
                TextView label=(TextView)v;
                if (password(label)) continue;
                CharSequence value=label.getText();
                if (value==null) continue;
                String text=value.toString();
                boolean exact=text.equals(search);
                // A title and a button may use the same text (e.g. 手动关闭).
                // Prefer a clickable exact match while keeping the first plain
                // label as a fallback for parent or touch-only listeners.
                if ((exact && (!exactLabel || v.isClickable())) || (tree.hit==null && text.contains(search))) {
                    tree.hit=clip;
                    tree.label=label;
                    exactLabel=exact;
                    if (exact && v.isClickable()) return tree;
                }
                continue;
            }
            if (v!=root) toRoot(root,v,bounds);
            JSONObject n=new JSONObject().put("i",tree.nodes.length()).put("d",item.depth)
                    .put("cls",v.getClass().getSimpleName()).put("x",bounds.left).put("y",bounds.top)
                    .put("w",bounds.width()).put("h",bounds.height()).put("cx",bounds.centerX()).put("cy",bounds.centerY())
                    .put("vis",visible).put("click",v.isClickable()).put("en",v.isEnabled()).put("focus",v.isFocused());
            if (!studio) {
                // Raw x/y/w/h remain stable when a parent clips part of a row.
                // Keep the input index stable too, including invisible fields.
                n.put("visibleBounds", visible ? new JSONObject()
                        .put("left",clip.left).put("top",clip.top)
                        .put("right",clip.right).put("bottom",clip.bottom) : JSONObject.NULL);
                if (v instanceof EditText) n.put("editIndex",tree.edits.size());
            }
            if (v.getId()!=View.NO_ID) {
                try { n.put("id",v.getResources().getResourceEntryName(v.getId())); }
                catch (android.content.res.Resources.NotFoundException ignored) {
                    n.put("viewId",v.getId());
                    String name=com.stardust.autojs.core.ui.inflater.util.Ids.scriptIdName(v.getId());
                    if (name!=null) n.put("id",name);
                }
            }
            if (v instanceof EditText) tree.edits.add((EditText)v);
            if (studio && v instanceof EditText) {
                // The draft uses the hint as input.text. Never send the live value,
                // transformed display text or content description across this channel.
                n.put("isInput",true); // Also covers custom EditText subclasses.
                if (password(v)) n.put("password",true);
                CharSequence hint=((EditText)v).getHint();
                if (hint!=null && hint.length()>0 && hint.length()<=512) n.put("hint",hint.toString());
            } else if (v instanceof TextView && !password(v)
                    && !(studio && ((TextView)v).getEditableText()!=null)) {
                CharSequence value=((TextView)v).getText();
                if (value==null) value="";
                int cut=Math.min(40,value.length());
                if (cut<value.length() && Character.isLowSurrogate(value.charAt(cut))) cut--;
                n.put("text",value.subSequence(0,cut).toString()+(cut<value.length()?"…":""));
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
                Tree tree=scan(root,null);
                return out.put("nodes",tree.nodes).put("truncated",tree.truncated);
            }
            case "setText": {
                int i=params.optInt("index",0);
                ArrayList<EditText> inputs=scan(root,null).edits;
                if (i<0 || i>=inputs.size())
                    return out.put("code","NODE_NOT_FOUND").put("message","未找到对应 editIndex 的输入框");
                EditText target=inputs.get(i);
                if (!visibleBounds(root,target,new Rect()))
                    return out.put("code","NODE_NOT_VISIBLE").put("message","输入框不在可见区域，请先滚动后重新查询");
                if (!target.isEnabled())
                    return out.put("code","NODE_DISABLED").put("message","输入框已禁用");
                target.setText(params.getString("value"));
                target.setSelection(target.length());
                if (local && !password(target)) out.put("value",target.getText().toString());
                return out.put("index",i).put("length",target.length());
            }
            default: throw new IllegalArgumentException("不支持的节点操作");
        }
    }

    public static Bitmap capture(View root) {
        int w=root.getWidth(), h=root.getHeight();
        if (!root.isAttachedToWindow() || w<=0 || h<=0 || (long)w*h>8000000L)
            throw new IllegalStateException("托管内容不可截取或超过 800 万像素");
        Bitmap frame=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        try {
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
