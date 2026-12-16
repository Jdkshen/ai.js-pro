package com.stardust.autojs.core.ui.inflater.util;

import android.content.Context;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.util.Base64;
import android.view.View;
import android.widget.ImageView;

import androidx.annotation.Keep;

import com.stardust.autojs.core.ui.inflater.ImageLoader;
import com.stardust.autojs.core.ui.inflater.ProjectResources;

import java.io.File;
import java.net.URL;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Created by Stardust on 2017/11/3.
 */

public class Drawables {

    private static final Pattern DATA_PATTERN = Pattern.compile("data:(\\w+/\\w+);base64,(.+)");
    private static volatile ImageLoader sDefaultImageLoader = new DefaultImageLoader();
    private ImageLoader mImageLoader = sDefaultImageLoader;
    private ProjectResources mProjectResources;

    /** Pro scripts call the original Kotlin-style Drawables.Companion from gallery callbacks. */
    @Keep public static final ImageLoaderAccess Companion = new ImageLoaderAccess();

    @Keep
    public static final class ImageLoaderAccess {
        private ImageLoaderAccess() {}

        public ImageLoader getDefaultImageLoader() {
            return Drawables.getDefaultImageLoader();
        }

        public void setDefaultImageLoader(ImageLoader loader) {
            Drawables.setDefaultImageLoader(loader);
        }
    }

    /**
     * 工程模式（{@code project.json} 的 {@code androidResources}）的资源表；普通脚本为 {@code null}。
     */
    public void setProjectResources(com.stardust.autojs.core.ui.inflater.ProjectResources projectResources) {
        mProjectResources = projectResources;
    }

    public com.stardust.autojs.core.ui.inflater.ProjectResources getProjectResources() {
        return mProjectResources;
    }
    public static void setDefaultImageLoader(ImageLoader defaultImageLoader) {
        if (defaultImageLoader == null)
            throw new NullPointerException();
        sDefaultImageLoader = defaultImageLoader;
    }

    public static ImageLoader getDefaultImageLoader() {
        return sDefaultImageLoader;
    }

    public Drawable parse(Context context, String value) {
        if (LinearGradientSpec.matches(value)) return LinearGradientSpec.parse(value).drawable(0);
        Resources resources = context.getResources();
        if (value.startsWith("@color/") || value.startsWith("@android:color/") || value.startsWith("#")) {
            return new ColorDrawable(Colors.parse(context, value));
        }
        if (value.startsWith("?")) {
            return loadAttrResources(context, value);
        }
        if (value.startsWith("file://")) {
            return decodeImage(value.substring(7));
        }
        return loadDrawableResources(context, value);
    }

    public Drawable loadDrawableResources(Context context, String value) {
        // 布局里写的是 @drawable/x / @mipmap/x，查表要用不带前缀的名字（以前整个字符串丢给
        // getIdentifier，app 自带的图一定找不到）。包名要试 app 与工程资源包两个，见 ResIds。
        String name = ProjectResources.nameOfReference(value);
        int resId = ResIds.of(context, name, "drawable");
        if (resId == 0) {
            Drawable projectDrawable = loadProjectDrawable(name);
            if (projectDrawable != null) {
                return projectDrawable;
            }
            throw new Resources.NotFoundException("drawable not found: " + value);
        }
        return context.getResources().getDrawable(resId);
    }

    /**
     * 工程 {@code res/} 里的 drawable。
     *
     * <p>布局里的引用在 inflate 前已经被改写成 {@code file://} 路径（见
     * {@link ProjectResources#resolveReference}），这里只是兑底：脚本里动态写 {@code "@drawable/x"}
     * 或 {@code "x"} 时也能取到。
     */
    private Drawable loadProjectDrawable(String name) {
        if (mProjectResources == null || name == null) {
            return null;
        }
        String bareName = ProjectResources.stripExtension(name);
        File file = mProjectResources.fileOf(ProjectResources.TYPE_DRAWABLE, bareName);
        if (file == null) {
            file = mProjectResources.fileOf(ProjectResources.TYPE_MIPMAP, bareName);
        }
        if (file == null) {
            return null;
        }
        if (file.getName().toLowerCase().endsWith(".xml")) {
            return ProjectResources.createXmlDrawable(file);
        }
        return new BitmapDrawable(BitmapFactory.decodeFile(file.getAbsolutePath()));
    }

    public Drawable loadAttrResources(Context context, String value) {
        int[] attr = {Dimensions.resolveAttr(context, value)};
        TypedArray ta = context.obtainStyledAttributes(attr);
        Drawable drawable = ta.getDrawable(0 /* index */);
        ta.recycle();
        return drawable;
    }

    public Drawable decodeImage(String path) {
        if (path != null && path.toLowerCase().endsWith(".xml")) {
            // 工程 res 下的 xml drawable（<shape> 等）：真资源要 aapt2，这里走手写的子集。
            Drawable drawable = ProjectResources.createXmlDrawable(new File(path));
            if (drawable != null) {
                return drawable;
            }
        }
        return new BitmapDrawable(BitmapFactory.decodeFile(path));
    }

    public interface WorkingDirectory { String get(); }
    private WorkingDirectory workingDirectory;
    public void setWorkingDirectory(WorkingDirectory directory) { workingDirectory = directory; }

    public Drawable parse(View view, String name) {
        if (name != null && name.startsWith(StudioImageSpec.PREFIX)) {
            String cwd = null;
            if (workingDirectory != null) try { cwd = workingDirectory.get(); }
            catch (RuntimeException stopped) { /* Disposed runtimes have no working directory. */ }
            return StudioImageDrawable.parse(view, name, mProjectResources, cwd);
        }
        return parse(view.getContext(), name);
    }

    public void loadInto(ImageView view, Uri uri) {
        mImageLoader.loadInto(view, uri);
    }

    public void loadIntoBackground(View view, Uri uri) {
        mImageLoader.loadIntoBackground(view, uri);
    }

    public <V extends ImageView> void setupWithImage(V view, String value) {
        if (value.startsWith("http://") || value.startsWith("https://")) {
            loadInto(view, Uri.parse(value));
        } else if (value.startsWith("data:")) {
            loadDataInto(view, value);
        } else {
            view.setImageDrawable(parse(view, value));
        }
    }

    private void loadDataInto(ImageView view, String data) {
        Bitmap bitmap = loadBase64Data(data);
        view.setImageBitmap(bitmap);
    }

    public static Bitmap loadBase64Data(String data) {
        Matcher matcher = DATA_PATTERN.matcher(data);
        String base64;
        if (!matcher.matches() || matcher.groupCount() != 2) {
            base64 = data;
        } else {
            String mimeType = matcher.group(1);
            base64 = matcher.group(2);
        }
        byte[] bytes = Base64.decode(base64, Base64.DEFAULT);
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
    }

    public void setupWithViewBackground(View view, String value) {
        if (value.startsWith("http://") || value.startsWith("https://")) {
            loadIntoBackground(view, Uri.parse(value));
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
                view.setBackground(parse(view, value));
            } else {
                view.setBackgroundDrawable(parse(view, value));
            }
        }
    }

    public void setImageLoader(ImageLoader imageLoader) {
        mImageLoader = imageLoader;
    }

    public ImageLoader getImageLoader() {
        return mImageLoader;
    }

    private static class DefaultImageLoader implements ImageLoader {

        @Override
        public void loadInto(final ImageView view, Uri uri) {
            load(view, uri, view::setImageDrawable);
        }

        @Override
        public void loadIntoBackground(final View view, Uri uri) {
            load(view, uri, view::setBackground);
        }

        @Override
        public Drawable load(View view, Uri uri) {
            try {
                URL url = new URL(uri.toString());
                Bitmap bmp = BitmapFactory.decodeStream(url.openConnection().getInputStream());
                return new BitmapDrawable(view.getResources(), bmp);
            } catch (Exception e) {
                return null;
            }
        }

        @Override
        public void load(View view, Uri uri, final DrawableCallback callback) {
            load(view, uri, (BitmapCallback) bitmap -> callback.onLoaded(new BitmapDrawable(view.getResources(), bitmap)));
        }

        @Override
        public void load(final View view, final Uri uri, final BitmapCallback callback) {
            new Thread(() -> {
                try {
                    URL url = new URL(uri.toString());
                    final Bitmap bmp = BitmapFactory.decodeStream(url.openConnection().getInputStream());
                    view.post(() -> callback.onLoaded(bmp));
                } catch (Exception e) {
                    // task-134：裸 printStackTrace 在 release 里只进 stdout ⇒ 改 Log.w，保留异常链（不改控制流）。
                    android.util.Log.w("Drawables", "public void load(final View view, final  failed", e);
                }
            }).start();
        }
    }
}

