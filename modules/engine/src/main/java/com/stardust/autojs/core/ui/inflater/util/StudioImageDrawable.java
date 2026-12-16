package com.stardust.autojs.core.ui.inflater.util;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.Resources;
import android.graphics.*;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.view.View;

import com.bumptech.glide.Glide;
import com.bumptech.glide.RequestManager;
import com.bumptech.glide.load.engine.DiskCacheStrategy;
import com.bumptech.glide.load.resource.bitmap.DownsampleStrategy;
import com.bumptech.glide.request.RequestOptions;
import com.bumptech.glide.request.target.SimpleTarget;
import com.bumptech.glide.request.transition.Transition;
import com.stardust.autojs.core.ui.inflater.ProjectResources;

import java.io.File;

/** A passive background, not a child. It cannot change hit testing, scroll children or intrinsic size. */
public final class StudioImageDrawable extends Drawable {
    private final Drawable fill;
    private final String mode;
    private final float radius;
    private final Path clip = new Path();
    private Drawable photo;
    private int alpha = 255;
    private ColorFilter filter;

    private StudioImageDrawable(Drawable fill, String mode, float radius) {
        this.fill=fill;
        this.mode=mode;
        this.radius=radius;
    }

    static Drawable parse(View view, String data, ProjectResources project, String cwd) {
        String[] fields = data.substring(StudioImageSpec.PREFIX.length()).split(":",3);
        if (fields.length!=3 || !StudioImageSpec.mode(fields[0])) throw StudioImageSpec.invalid();
        String source=StudioImageSpec.decode(fields[1]), background=fields[2];
        Drawable base=LinearGradientSpec.matches(background)
                ? LinearGradientSpec.parse(background).drawable(0)
                : new ColorDrawable(background.isEmpty() ? Color.TRANSPARENT : Color.parseColor(background));
        StudioImageDrawable result=new StudioImageDrawable(base,fields[0],0);
        if (!result.bind(view,source,project,cwd,false)) return base;
        return result;
    }

    /** The offscreen renderer accepts only application resources, never paths or project resources. */
    public static boolean decorate(View view, String source, String mode, float radius, boolean resourcesOnly) {
        if (!StudioImageSpec.valid(source) || !StudioImageSpec.mode(mode)) return false;
        Drawable base=view.getBackground();
        if (base==null) base=new ColorDrawable(Color.TRANSPARENT);
        StudioImageDrawable result=new StudioImageDrawable(base,mode,radius);
        if (!result.bind(view,source,null,null,resourcesOnly)) return false;
        view.setBackground(result);
        return true;
    }

    private boolean bind(View view, String source, ProjectResources project, String cwd, boolean resourcesOnly) {
        Context context=view.getContext();
        File file;
        if (StudioImageSpec.resource(source)) {
            Resources res=context.getResources();
            int id="ic_launcher".equals(source) ? context.getApplicationInfo().icon
                    : res.getIdentifier(source,"drawable",context.getPackageName());
            if (id==0) id=res.getIdentifier(source,"mipmap",context.getPackageName());
            if (id!=0) {
                try {
                    setPhoto(context.getDrawable(id));
                    return photo!=null;
                } catch (RuntimeException invalid) { return false; }
            }
            if (resourcesOnly || project==null) return false;
            file=project.fileOf(ProjectResources.TYPE_DRAWABLE,source);
            if (file==null) file=project.fileOf(ProjectResources.TYPE_MIPMAP,source);
            if (file==null || file.getName().endsWith(".xml")) return false;
        } else {
            if (resourcesOnly) return false;
            if (source.startsWith("/")) file=new File(source);
            else {
                File dir=project==null ? null : project.getResDir().getParentFile();
                if (dir==null && cwd!=null && !cwd.isEmpty()) dir=new File(cwd);
                if (dir==null) dir=activityDirectory(context);
                if (dir==null || !dir.isAbsolute()) return false;
                file=new File(dir,source);
            }
        }
        FileBinding pending=new FileBinding(file);
        view.addOnAttachStateChangeListener(pending);
        if (view.isAttachedToWindow()) view.post(() -> pending.onViewAttachedToWindow(view));
        return true;
    }

    private static File activityDirectory(Context context) {
        for (int i=0; i<16 && context instanceof ContextWrapper; i++) {
            if (context instanceof Activity) {
                android.content.Intent intent=((Activity)context).getIntent();
                String project=intent==null ? null : intent.getStringExtra("projectDir");
                if (project!=null && !project.isEmpty()) return new File(project);
                break;
            }
            context=((ContextWrapper)context).getBaseContext();
        }
        return null;
    }

    // Request a bounded bitmap only after layout. On detach, remove the drawable's reference
    // before Glide recycles its pooled bitmap. A re-attached tab starts a fresh request.
    private final class FileBinding implements View.OnAttachStateChangeListener {
        private final File file;
        private SimpleTarget<Bitmap> target;
        private RequestManager manager;
        FileBinding(File file) { this.file=file; }
        @Override public void onViewAttachedToWindow(View v) { v.post(() -> load(v)); }
        private void load(View v) {
            if (target!=null || !v.isAttachedToWindow()) return;
            if (v.getBackground()!=StudioImageDrawable.this) {
                v.removeOnAttachStateChangeListener(this);
                return;
            }
            // Paths are passed to Glide as File, never as its URI/string model.
            manager=Glide.with(v.getContext().getApplicationContext());
            int w=v.getWidth(), h=v.getHeight();
            int edge=Math.min(1024, Math.max(128, Math.max(w,h)));
            target=new SimpleTarget<Bitmap>(edge,edge) {
                @Override public void onResourceReady(Bitmap bitmap, Transition<? super Bitmap> transition) {
                    if (this==target && v.getBackground()==StudioImageDrawable.this)
                        setPhoto(new BitmapDrawable(v.getResources(),bitmap));
                }
                @Override public void onLoadCleared(Drawable placeholder) {
                    if (this==target) setPhoto(null);
                }
            };
            manager.asBitmap().load(file).apply(new RequestOptions()
                    .diskCacheStrategy(DiskCacheStrategy.NONE).skipMemoryCache(true)
                    .dontTransform().downsample(DownsampleStrategy.AT_MOST)).into(target);
        }
        @Override public void onViewDetachedFromWindow(View v) {
            if (target==null) return;
            setPhoto(null);
            manager.clear(target);
            target=null;
            manager=null;
        }
    }

    private void setPhoto(Drawable value) {
        photo=value;
        if (value!=null) {
            value.setAlpha(alpha);
            value.setColorFilter(filter);
        }
        onBoundsChange(getBounds());
        invalidateSelf();
    }

    @Override protected void onBoundsChange(Rect bounds) {
        fill.setBounds(bounds);
        clip.rewind();
        if (radius>0) clip.addRoundRect(bounds.left,bounds.top,bounds.right,bounds.bottom,
                radius,radius,Path.Direction.CW);
        if (photo!=null) {
            float[] xywh=StudioImageSpec.rect(bounds.width(),bounds.height(),
                    photo.getIntrinsicWidth(),photo.getIntrinsicHeight(),mode);
            photo.setBounds(bounds.left+Math.round(xywh[0]),bounds.top+Math.round(xywh[1]),
                    bounds.left+Math.round(xywh[0]+xywh[2]),bounds.top+Math.round(xywh[1]+xywh[3]));
        }
    }
    @Override public void draw(Canvas canvas) {
        int save=canvas.save();
        if (radius>0) canvas.clipPath(clip);
        else canvas.clipRect(getBounds());
        fill.draw(canvas);
        if (photo!=null) photo.draw(canvas);
        canvas.restoreToCount(save);
    }
    @Override public void getOutline(Outline outline) { outline.setRoundRect(getBounds(),radius); }
    @Override public void setAlpha(int value) {
        alpha=value;
        fill.setAlpha(value);
        if (photo!=null) photo.setAlpha(value);
        invalidateSelf();
    }
    @Override public void setColorFilter(ColorFilter value) {
        filter=value;
        fill.setColorFilter(value);
        if (photo!=null) photo.setColorFilter(value);
        invalidateSelf();
    }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
