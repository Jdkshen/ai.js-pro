package com.jdkshen.aijspro.ui.explorer;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.bumptech.glide.Glide;
import com.bumptech.glide.load.DataSource;
import com.bumptech.glide.load.engine.GlideException;
import com.bumptech.glide.request.RequestListener;
import com.bumptech.glide.request.RequestOptions;
import com.bumptech.glide.request.target.Target;
import com.bumptech.glide.signature.ObjectKey;
import com.jdkshen.aijspro.theme.AijsSystemBars;
import com.jdkshen.aijspro.theme.AppThemePalette;
import com.jdkshen.aijspro.theme.AppThemeRepository;

import android.graphics.drawable.Drawable;

import java.io.File;
import java.io.IOException;
import java.util.Locale;

/** Displays a local raster image without depending on an external viewer. */
public final class ImagePreviewActivity extends AppCompatActivity {

    private static final String EXTRA_PATH = "image_path";

    private TextView title;
    private TextView error;
    private ImageView image;
    private ProgressBar loading;

    public static boolean supports(String name) {
        if (name == null) return false;
        int dot = name.lastIndexOf('.');
        if (dot < 0) return false;
        switch (name.substring(dot + 1).toLowerCase(Locale.ROOT)) {
            case "png":
            case "jpg":
            case "jpeg":
            case "webp":
            case "gif":
            case "bmp":
                return true;
            default:
                return false;
        }
    }

    public static void open(Context context, File file) throws IOException {
        File source = readableImage(file);
        Intent intent = new Intent(context, ImagePreviewActivity.class)
                .putExtra(EXTRA_PATH, source.getPath());
        while (context instanceof ContextWrapper && !(context instanceof Activity)) {
            Context base = ((ContextWrapper) context).getBaseContext();
            if (base == null || base == context) break;
            context = base;
        }
        if (!(context instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
    }

    private static File readableImage(File file) throws IOException {
        File source = file.getCanonicalFile();
        if (!source.isFile() || !source.canRead()) {
            throw new IOException("图片不存在或无法读取");
        }
        if (!supports(source.getName())) {
            throw new IOException("此图片格式暂不支持预览");
        }
        return source;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        AppThemePalette palette = AppThemeRepository.get(this).getPalette();
        AijsSystemBars.apply(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(palette.surfacePrimary);
        setContentView(root);

        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = new TextView(this);
        back.setText("返回");
        back.setTextSize(15);
        back.setGravity(Gravity.CENTER);
        back.setTextColor(palette.accent);
        back.setFocusable(true);
        back.setOnClickListener(view -> finish());
        toolbar.addView(back, new LinearLayout.LayoutParams(dp(56), LinearLayout.LayoutParams.MATCH_PARENT));
        title = new TextView(this);
        title.setTextSize(16);
        title.setTextColor(palette.textPrimary);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        title.setPaddingRelative(dp(4), 0, dp(16), 0);
        toolbar.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1));
        root.addView(toolbar, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52)));

        FrameLayout content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        content.addView(image, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        loading = new ProgressBar(this);
        content.addView(loading, new FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER));

        error = new TextView(this);
        error.setTextSize(15);
        error.setGravity(Gravity.CENTER);
        error.setTextColor(palette.textPrimary);
        error.setPadding(dp(24), 0, dp(24), 0);
        error.setVisibility(View.GONE);
        content.addView(error, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        showImage(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        showImage(intent);
    }

    private void showImage(Intent intent) {
        Glide.with(this).clear(image);
        image.setImageDrawable(null);
        error.setVisibility(View.GONE);
        loading.setVisibility(View.VISIBLE);

        String path = intent.getStringExtra(EXTRA_PATH);
        if (TextUtils.isEmpty(path)) {
            showError("图片路径无效");
            return;
        }

        File requested = new File(path);
        title.setText(requested.getName());
        image.setContentDescription(requested.getName());
        final File source;
        try {
            source = readableImage(requested);
        } catch (IOException exception) {
            showError(exception.getMessage());
            return;
        }

        RequestOptions options = new RequestOptions()
                .fitCenter()
                .signature(new ObjectKey(source.lastModified() + ":" + source.length()));
        Glide.with(this)
                .load(source)
                .apply(options)
                .listener(new RequestListener<Drawable>() {
                    @Override
                    public boolean onLoadFailed(GlideException exception, Object model,
                                                Target<Drawable> target, boolean isFirstResource) {
                        showError("图片无法预览，文件可能已损坏");
                        return true;
                    }

                    @Override
                    public boolean onResourceReady(Drawable resource, Object model,
                                                   Target<Drawable> target, DataSource dataSource,
                                                   boolean isFirstResource) {
                        loading.setVisibility(View.GONE);
                        return false;
                    }
                })
                .into(image);
    }

    private void showError(String message) {
        loading.setVisibility(View.GONE);
        error.setText(message);
        error.setVisibility(View.VISIBLE);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
