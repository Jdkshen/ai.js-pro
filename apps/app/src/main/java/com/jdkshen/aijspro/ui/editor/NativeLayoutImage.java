package com.jdkshen.aijspro.ui.editor;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;

/** The same resource snapshot and view tree feed the visual editor and the MCP PNG. */
public final class NativeLayoutImage {
    private static final AtomicBoolean busy=new AtomicBoolean();
    private NativeLayoutImage() {}
    static RectF bounds(View root,View view) {
        if(view==null || view.getWidth()==0 || view.getHeight()==0) return new RectF();
        RectF r=new RectF(0,0,view.getWidth(),view.getHeight());
        while (view!=root) {
            if(view.getVisibility()!=View.VISIBLE || !(view.getParent() instanceof View)) return new RectF();
            View p=(View)view.getParent();
            r.offset(view.getX()-p.getScrollX(),view.getY()-p.getScrollY());
            view=p;
        }
        return root.getVisibility()==View.VISIBLE?r:new RectF();
    }
    static void layout(View root,int width,int height) {
        root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));
        root.layout(0,0,width,height);
    }
    static void check(int w,int h) {
        if (w<240 || w>960 || h<240 || h>1200) throw new IllegalArgumentException("预览宽度 240–960 dp，高度 240–1200 dp");
    }
    public static JSONObject preview(Context ctx, File file, NativeLayoutDocument doc,int w,int h,boolean dark) {
        check(w,h);
        if(Looper.myLooper()==Looper.getMainLooper()) throw new IllegalArgumentException("请在后台调用原生预览");
        StudioBridge.enterPreview(busy);
        Bitmap[] result=new Bitmap[1];
        AtomicBoolean discarded=new AtomicBoolean();
        try {
            float scale=ctx.getResources().getDisplayMetrics().density;
            int width=Math.round(w*scale),height=Math.round(h*scale);
            StudioDevicePreview.checkSize(width,height,Runtime.getRuntime().maxMemory());
            NativeLayoutRenderer.Prepared ready=NativeLayoutRenderer.prepare(file,doc,w,h,dark);
            FutureTask<JSONObject> task=new FutureTask<>(()->{
                NativeLayoutRenderer.Result ui=NativeLayoutRenderer.render(ctx,ready);
                layout(ui.view,width,height);
                JSONArray nodes=new JSONArray();
                for(NativeLayoutDocument.Node node:doc.nodes) {
                    if(nodes.length()>=128) break;
                    RectF b=bounds(ui.view,ui.views.get(node.key));
                    nodes.put(obj("id",node.key,"x",Math.round(b.left/scale),"y",Math.round(b.top/scale),
                            "width",Math.round(b.width()/scale),"height",Math.round(b.height()/scale),"visible",!b.isEmpty()));
                }
                JSONObject response=obj("output","image","renderer","android-xml","width",width,"height",height,
                        "density",scale,"widthDp",w,"heightDp",h,"dark",dark,"mimeType","image/png","nodes",nodes,
                        "nodeCount",doc.nodes.size(),"nodesTruncated",nodes.length()<doc.nodes.size(),"coordinateUnit","dp",
                        "warnings",new JSONArray(ui.warnings));
                if(discarded.get()) return null;
                Bitmap image=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
                try {
                    image.setDensity(ctx.getResources().getDisplayMetrics().densityDpi);
                    Canvas canvas=new Canvas(image); canvas.drawColor(dark?0xff16191f:0xfffafafa);
                    ui.view.draw(canvas);
                    synchronized(result) { if (!discarded.get()) result[0]=image; }
                    return response;
                } finally { synchronized(result) { if(result[0]!=image && !image.isRecycled()) image.recycle(); } }
            });
            if(!new Handler(Looper.getMainLooper()).post(task)) throw new IllegalArgumentException("主线程不可用");
            JSONObject response;
            try { response=task.get(6,TimeUnit.SECONDS); }
            catch(TimeoutException timeout){task.cancel(false);throw new IllegalArgumentException("原生布局渲染超时，请简化布局");}
            File output=StudioDevicePreview.save(ctx.getCacheDir(),result[0]);
            return response.put("path",output.getAbsolutePath()).put("bytes",output.length());
        } catch(IllegalArgumentException e) { throw e; }
        catch(Exception e) {
            if(e instanceof InterruptedException) Thread.currentThread().interrupt();
            Throwable cause=e.getCause()==null?e:e.getCause();
            throw new IllegalArgumentException("布局预览失败，"+cause.getMessage(),cause);
        } finally {
            synchronized(result) { discarded.set(true); if(result[0]!=null) result[0].recycle(); }
            busy.set(false);
        }
    }
}
