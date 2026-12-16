package com.jdkshen.aijspro.ui.editor;

import android.content.Context;
import android.graphics.*;
import android.view.*;
import com.jdkshen.aijspro.theme.AppThemePalette;
import org.json.JSONObject;

final class NativeLayoutCanvas extends View {
    interface Listener {
        void select(String id);
        void edit(String id, JSONObject attrs);
        void info(String message);
        void inspect();
    }
    private final Listener listener;
    private final AppThemePalette colors;
    private final Paint brush=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float dp;
    private final int slop;
    private final ScaleGestureDetector scaling;
    private NativeLayoutRenderer.Result scene;
    private NativeLayoutDocument document;
    private String selected;
    private int width,height;
    private boolean dark,panning,resizing,multitouch,moved;
    private float zoom=1,panX,panY,x0,y0,lastX,lastY,dx,dy;
    private RectF target=new RectF();
    private long lastTap;
    private String lastNode;
    NativeLayoutCanvas(Context ctx,AppThemePalette palette,Listener callback) {
        super(ctx);listener=callback;colors=palette;
        dp=getResources().getDisplayMetrics().density;
        slop=ViewConfiguration.get(ctx).getScaledTouchSlop();
        setContentDescription("Android 布局画布，点击选中，双击修改，双指缩放");
        scaling=new ScaleGestureDetector(ctx,new ScaleGestureDetector.SimpleOnScaleGestureListener(){
            @Override public boolean onScale(ScaleGestureDetector event){
                float next=Math.max(.5f,Math.min(5f,zoom*event.getScaleFactor()));
                float fx=event.getFocusX()-getWidth()/2f, fy=event.getFocusY()-getHeight()/2f;
                panX=fx-(fx-panX)*next/zoom;panY=fy-(fy-panY)*next/zoom;zoom=next;
                invalidate();return true;
            }
        });
    }
    void show(NativeLayoutDocument doc,NativeLayoutRenderer.Result rendered,int w,int h,boolean night) {
        int pw=Math.round(w*dp),ph=Math.round(h*dp);
        NativeLayoutImage.layout(rendered.view,pw,ph);
        if(width!=pw||height!=ph)reset();
        width=pw;height=ph;dark=night;document=doc;scene=rendered;
        dx=dy=0;invalidate();
    }
    void reset(){zoom=1;panX=panY=0;invalidate();}
    void select(String key){selected=key;invalidate();}
    private float scale(){return zoom*Math.max(.04f,Math.min((getWidth()-28*dp)/width,(getHeight()-24*dp)/height));}
    private float left(){return (getWidth()-width*scale())/2+panX;}
    private float top(){return (getHeight()-height*scale())/2+panY;}
    private RectF rect(String id) {
        RectF r=NativeLayoutImage.bounds(scene.view,scene.views.get(id));
        float s=scale();r.set(r.left*s,r.top*s,r.right*s,r.bottom*s);r.offset(left(),top());return r;
    }
    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);c.drawColor(colors.surfaceSecondary);
        brush.setColor(colors.textSecondary);brush.setAlpha(52);brush.setStyle(Paint.Style.FILL);
        for(float y=10*dp;y<getHeight();y+=16*dp) for(float x=10*dp;x<getWidth();x+=16*dp)c.drawCircle(x,y,dp*.7f,brush);
        if(scene==null)return;
        int saved=c.save();
        try {
            c.translate(left(),top());c.scale(scale(),scale());
            c.clipRect(0,0,width,height);c.drawColor(dark?0xff16191f:0xfffafafa);scene.view.draw(c);
        } catch(RuntimeException e) {
            scene=null;post(()->listener.info("绘制失败，"+e.getMessage()));return;
        } finally {c.restoreToCount(saved);}
        RectF r=rect(selected);
        if(r.isEmpty()) return;
        if(resizing) {r.right=Math.max(r.left+dp,r.right+dx);r.bottom=Math.max(r.top+dp,r.bottom+dy);}
        else r.offset(dx,dy);
        brush.setColor(colors.accent);brush.setStyle(Paint.Style.STROKE);brush.setStrokeWidth(1.8f*dp);
        c.drawRoundRect(r,3*dp,3*dp,brush);
        if(!document.root.key.equals(selected)) {
            brush.setStyle(Paint.Style.FILL);
            c.drawCircle(r.right,r.bottom,6*dp,brush);
            brush.setColor(colors.surfacePrimary);c.drawCircle(r.right,r.bottom,3*dp,brush);
        }
    }
    @Override public boolean onTouchEvent(MotionEvent ev){
        if(scene==null)return false;
        float x=ev.getX(), y=ev.getY();
        int action=ev.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){multitouch=false;moved=false;dx=dy=0;getParent().requestDisallowInterceptTouchEvent(true);}
        if(ev.getPointerCount()>1){multitouch=true;dx=dy=0;invalidate();}
        scaling.onTouchEvent(ev);
        if(action==MotionEvent.ACTION_CANCEL || action==MotionEvent.ACTION_UP)getParent().requestDisallowInterceptTouchEvent(false);
        if(multitouch)return true;
        switch(action){
            case MotionEvent.ACTION_DOWN:
                x0=lastX=x;y0=lastY=y;
                target=rect(selected);
                resizing=!target.isEmpty() && !document.root.key.equals(selected)
                        && Math.hypot(target.right-x,target.bottom-y)<14*dp;
                panning=false;
                if(!resizing){
                    String hit=null;
                    for(int i=document.nodes.size()-1;i>=0;i--){
                        String k=document.nodes.get(i).key;
                        if(rect(k).contains(x,y)){hit=k;break;}
                    }
                    panning=hit==null || hit.equals(document.root.key);
                    if(hit!=null){listener.select(hit);target=rect(hit);}
                }
                return true;
            case MotionEvent.ACTION_MOVE:
                if(!moved && Math.hypot(x-x0,y-y0)<=slop)return true;
                moved=true;
                if(panning){panX+=x-lastX;panY+=y-lastY;}
                else {dx=x-x0;dy=y-y0;}
                lastX=x;lastY=y;invalidate();return true;
            case MotionEvent.ACTION_UP:
                if(!moved) {
                    if(ev.getEventTime()-lastTap<350 && selected!=null && selected.equals(lastNode))listener.inspect();
                    lastTap=ev.getEventTime();lastNode=selected;performClick();
                } else if(!panning) {
                    float factor=dp*scale();
                    try {
                        NativeLayoutDocument.Node node=document.find(selected);
                        if(node!=null && node.parent!=null) {
                            RectF parent=rect(node.parent.key);
                            JSONObject attrs=NativeLayoutDrag.patch(node,Math.round(dx/factor),Math.round(dy/factor),
                                Math.round(target.width()/factor),Math.round(target.height()/factor),
                                Math.round(parent.width()/factor),Math.round(parent.height()/factor),resizing);
                            listener.edit(selected,attrs);
                        }
                    } catch(IllegalArgumentException e){listener.info(e.getMessage());}
                }
                break;
        }
        dx=dy=0;invalidate();return true;
    }
    @Override public boolean performClick(){super.performClick();return true;}
}
