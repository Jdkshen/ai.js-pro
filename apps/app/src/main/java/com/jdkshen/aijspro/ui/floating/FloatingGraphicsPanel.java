package com.jdkshen.aijspro.ui.floating;

import com.jdkshen.aijspro.R;
import android.app.Dialog;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.jdkshen.aijspro.theme.AppThemePalette;
import com.jdkshen.aijspro.flutterpoc.scriptproc.AutomationHostClient;
import com.jdkshen.aijspro.tool.AccessibilityServiceTool;
import com.stardust.app.DialogUtils;
import com.stardust.autojs.core.image.capture.AccessibilityScreenCapturer;
import com.stardust.util.ClipboardUtil;

import org.autojs.source.engine.android.RawScreenshotFormat;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** A single floating capture workspace shared by the real screen's pixel and region tools. */
final class FloatingGraphicsPanel {
    private static final String TAG = "FloatingGraphicsPanel";
    private static final String ALBUM = "AI.js Pro";
    private static final int CAPTURE_TIMEOUT_MS = 2500;
    private static final long MAX_RAW_FRAME_BYTES = 64L * 1024 * 1024;
    // Give WindowManager time to submit the frame with the tool and ball both hidden.
    private static final int CAPTURE_SETTLE_MS = 80;

    private final Context context;
    private final Runnable onClosed;
    private final AppThemePalette colors;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "floating-graphics");
        thread.setDaemon(true);
        return thread;
    });
    private final Runnable startCapture = this::submitCapture;
    private Dialog dialog;
    private FloatingCaptureView preview;
    private View swatch;
    private GradientDrawable swatchBackground;
    private TextView pixelTab, regionTab, details, captureButton, previewButton, primaryButton;
    private boolean choosingRegion, closed, capturing, saving, needsPermission;
    private int suppressionToken;
    private float visibleAlpha;
    private int visibleFlags;
    private boolean dialogSuppressed;
    private Future<?> captureTask;
    private String message;

    FloatingGraphicsPanel(Context context, Runnable onClosed) {
        this.context = FloatingUiStyle.context(context);
        this.colors = FloatingUiStyle.palette(this.context);
        this.onClosed = onClosed;
    }

    /** Main thread. The first capture happens before attaching the tool window. */
    void open() {
        if (closed || dialog != null) return;
        buildDialog();
        capture();
    }

    /** Main thread. Also terminates a pending capture before letting the owner resume its idle timer. */
    void close() {
        if (closed) return;
        closed = true;
        if (captureConsent != null) captureConsent.cancel();
        main.removeCallbacks(startCapture);
        if (captureTask != null) captureTask.cancel(true);
        worker.shutdown();
        try {
            if (preview != null) preview.setFrame(null);
            if (dialog != null && dialog.isShowing()) dialog.dismiss();
        } finally {
            try { restoreMenu(); }
            finally { onClosed.run(); }
        }
    }

    private com.stardust.autojs.core.accessibility.AccessibilityRequest.Session captureConsent;

    private void capture() {
        if (closed || capturing || saving) return;
        if (Build.VERSION.SDK_INT < 30) {
            message = "图色截图需要 Android 11 或更高版本";
            refresh();
            showDialog();
            return;
        }
        if (captureConsent != null) return;
        if (!AccessibilityServiceTool.isConnected(context)) {
            captureConsent = com.jdkshen.aijspro.tool.AccessibilityConsentHost.forTool(context,
                    "悬浮窗图色截图", () -> {
                        captureConsent = null;
                        if (!closed) captureAfterConsent();
                    }, this::close);
            return;
        }
        captureAfterConsent();
    }

    private void captureAfterConsent() {
        needsPermission = false;
        capturing = true;
        message = null;
        refresh();
        try {
            suppressionToken = FloatyWindowManger.acquireCircularMenuSuppression();
            if (dialog.isShowing()) {
                // Keep the same attached window. Alpha and input are restored after the frame returns.
                Window window = dialog.getWindow();
                WindowManager.LayoutParams attrs = window.getAttributes();
                visibleAlpha = attrs.alpha;
                visibleFlags = attrs.flags;
                attrs.alpha = 0;
                attrs.flags = (attrs.flags & ~WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
                dialogSuppressed = true;
                window.setAttributes(attrs);
            }
            main.postDelayed(startCapture, CAPTURE_SETTLE_MS);
        } catch (RuntimeException error) {
            completeCapture(null, error);
        }
    }

    private void submitCapture() {
        if (closed) return;
        captureTask = worker.submit(() -> {
            Bitmap frame;
            try {
                frame = captureFrame();
            } catch (IOException | RuntimeException | OutOfMemoryError error) {
                main.post(() -> completeCapture(null, error));
                return;
            }
            main.post(() -> completeCapture(frame, null));
        });
    }

    private Bitmap captureFrame() throws IOException {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && AccessibilityScreenCapturer.isAvailable()) {
            return new AccessibilityScreenCapturer().capture(CAPTURE_TIMEOUT_MS);
        }
        if (!AccessibilityServiceTool.isAccessibilityServiceEnabled(context)) {
            throw new SecurityException("AI.js Pro 无障碍服务未开启");
        }

        // The app window and accessibility service normally live in different processes.
        AutomationHostClient host = AutomationHostClient.getInstance(context);
        ParcelFileDescriptor descriptor = host.screenshotPixels(0, 0, RawScreenshotFormat.FORMAT_ARGB_8888);
        if (descriptor == null) {
            if (!AccessibilityServiceTool.isAccessibilityServiceEnabled(context)) {
                throw new SecurityException("AI.js Pro 无障碍服务已关闭");
            }
            throw new IOException(host.isReady() ? "无障碍截图未返回画面" : "无障碍服务尚未连接");
        }
        try (ParcelFileDescriptor.AutoCloseInputStream stream = new ParcelFileDescriptor.AutoCloseInputStream(descriptor)) {
            byte[] headerBytes = new byte[RawScreenshotFormat.HEADER_BYTES];
            new DataInputStream(stream).readFully(headerBytes);
            RawScreenshotFormat.Header header = RawScreenshotFormat.parseHeader(headerBytes);
            long pixelBytes = RawScreenshotFormat.pixelBytes(header);
            if ((long) header.width * 4 != header.rowBytes || pixelBytes <= 0 || pixelBytes > MAX_RAW_FRAME_BYTES) {
                throw new IOException("无障碍截图尺寸超限：" + header.width + "x" + header.height);
            }
            ByteBuffer pixels = ByteBuffer.allocateDirect((int) pixelBytes);
            FileChannel channel = stream.getChannel();
            while (pixels.hasRemaining()) {
                if (channel.read(pixels) < 0) throw new IOException("无障碍截图数据不完整");
            }
            pixels.flip();
            Bitmap bitmap = Bitmap.createBitmap(header.width, header.height, Bitmap.Config.ARGB_8888);
            try {
                if (bitmap.getRowBytes() != header.rowBytes) throw new IOException("无障碍截图行宽不匹配");
                bitmap.copyPixelsFromBuffer(pixels);
                return bitmap;
            } catch (IOException | RuntimeException | OutOfMemoryError error) {
                bitmap.recycle();
                throw error;
            }
        }
    }

    private void completeCapture(Bitmap frame, Throwable error) {
        if (closed) {
            if (frame != null) frame.recycle();
            return;
        }
        capturing = false;
        captureTask = null;
        try {
            if (dialogSuppressed) {
                dialogSuppressed = false;
                Window window = dialog.getWindow();
                WindowManager.LayoutParams attrs = window.getAttributes();
                attrs.alpha = visibleAlpha;
                attrs.flags = visibleFlags;
                window.setAttributes(attrs);
            }
        } finally {
            restoreMenu();
        }
        if (frame != null) {
            preview.setFrame(frame);
        } else {
            Log.w(TAG, "Unable to capture screen", error);
            needsPermission = error instanceof SecurityException && !AccessibilityServiceTool.isAccessibilityServiceEnabled(context);
            message = needsPermission ? "请开启 AI.js Pro 的无障碍服务" : "截图失败，请点击重新截图";
        }
        refresh();
        showDialog();
    }

    private void restoreMenu() {
        if (suppressionToken == 0) return;
        int token = suppressionToken;
        suppressionToken = 0;
        FloatyWindowManger.releaseCircularMenuSuppression(token);
    }

    private void buildDialog() {
        dialog = new Dialog(context);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setOnDismissListener(ignored -> close());
        dialog.setCanceledOnTouchOutside(false);

        LinearLayout root = column();
        root.setPadding(dp(12), dp(6), dp(12), dp(10));
        root.setBackground(FloatingUiStyle.glassPanel(context));
        root.setClipToOutline(true);
        LinearLayout header = row();
        TextView title = label("图色工具", 17, colors.textPrimary);
        title.setTypeface(null, Typeface.BOLD);
        title.setPadding(dp(6), 0, 0, 0);
        header.addView(title, new LinearLayout.LayoutParams(0, -1, 1));
        TextView dismiss = button("×", this::close);
        dismiss.setTextSize(24);
        dismiss.setContentDescription("关闭图色工具");
        header.addView(dismiss, new LinearLayout.LayoutParams(dp(48), -1));
        root.addView(header, new LinearLayout.LayoutParams(-1, dp(48)));

        LinearLayout modeTabs = row();
        pixelTab = button("取色", () -> setMode(false));
        regionTab = button("区域截图", () -> setMode(true));
        addPair(modeTabs, pixelTab, regionTab);
        LinearLayout.LayoutParams modeParams = new LinearLayout.LayoutParams(-1, dp(48));
        modeParams.bottomMargin = dp(8);
        root.addView(modeTabs, modeParams);

        FrameLayout previewSurface = new FrameLayout(context);
        previewSurface.setBackground(FloatingUiStyle.rounded(context, colors.windowBackground, 12));
        previewSurface.setClipToOutline(true);
        preview = new FloatingCaptureView(context, colors.windowBackground, colors.accent, () -> {
            if (!needsPermission) message = null;
            refresh();
        });
        previewSurface.addView(preview, new FrameLayout.LayoutParams(-1, -1));
        root.addView(previewSurface, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout info = row();
        swatch = new View(context);
        swatch.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        swatchBackground = FloatingUiStyle.rounded(context, Color.TRANSPARENT, 6);
        swatchBackground.setStroke(dp(1), colors.divider);
        swatch.setBackground(swatchBackground);
        LinearLayout.LayoutParams swatchParams = new LinearLayout.LayoutParams(dp(22), dp(22));
        swatchParams.setMarginEnd(dp(8));
        info.addView(swatch, swatchParams);
        details = label("", 13, colors.textSecondary);
        details.setMaxLines(2);
        details.setEllipsize(TextUtils.TruncateAt.END);
        details.setTooltipText("长按复制坐标与数据");
        details.setOnLongClickListener(v -> copyDetails());
        info.addView(details, new LinearLayout.LayoutParams(0, -1, 1));
        root.addView(info, new LinearLayout.LayoutParams(-1, dp(48)));

        LinearLayout actions = row();
        captureButton = button("重新截图", this::capture);
        captureButton.setBackground(actionSurface(colors.surfaceSecondary));
        previewButton = button("预览选区", () -> {
            preview.setShowingSelectionPreview(!preview.isShowingSelectionPreview());
            if (!needsPermission) message = null;
            refresh();
        });
        previewButton.setBackground(actionSurface(colors.surfaceSecondary));
        primaryButton = button("复制色值", this::runPrimaryAction);
        primaryButton.setBackground(actionSurface(colors.accent));
        primaryButton.setTextColor(FloatingUiStyle.onColor(colors.accent));
        addPair(actions, captureButton, primaryButton);
        LinearLayout.LayoutParams previewAction = new LinearLayout.LayoutParams(0, -1, 1);
        previewAction.setMarginEnd(dp(8));
        actions.addView(previewButton, 1, previewAction);
        root.addView(actions, new LinearLayout.LayoutParams(-1, dp(48)));

        dialog.setContentView(root);
        Window window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.setGravity(Gravity.CENTER);
        FloatingUiStyle.prepareDialog(dialog);
        root.addOnLayoutChangeListener((v, l, t, r, b, oldL, oldT, oldR, oldB) -> fitDialog());
    }

    private void showDialog() {
        if (closed || dialog.isShowing()) return;
        try {
            fitDialog();
            DialogUtils.showDialog(dialog);
        } catch (RuntimeException error) {
            Log.w(TAG, "Unable to show floating graphics panel", error);
            Toast.makeText(context, "无法打开图色工具，请检查悬浮窗权限", Toast.LENGTH_SHORT).show();
            close();
        }
    }

    private void fitDialog() {
        Window window = dialog.getWindow();
        WindowManager.LayoutParams attrs = window.getAttributes();
        DisplayMetrics metrics = context.getResources().getDisplayMetrics();
        int width = Math.min(dp(536), metrics.widthPixels - dp(24));
        int height = Math.min(dp(648), metrics.heightPixels - dp(24));
        if (width > 0 && height > 0 && (attrs.width != width || attrs.height != height)) window.setLayout(width, height);
    }

    private void setMode(boolean region) {
        choosingRegion = region;
        if (preview.frame() != null && !needsPermission) message = null;
        preview.setChoosingRegion(region);
        refresh();
    }

    private void refresh() {
        styleTab(pixelTab, !choosingRegion);
        styleTab(regionTab, choosingRegion);
        boolean busy = capturing || saving;
        captureButton.setEnabled(!busy && Build.VERSION.SDK_INT >= 30);
        captureButton.setAlpha(captureButton.isEnabled() ? 1 : .5f);
        preview.setEnabled(!busy);

        Rect region = preview.copySelection();
        boolean hasSelection = choosingRegion ? !region.isEmpty() : preview.hasPixel();
        details.setLongClickable(!busy && hasSelection && !needsPermission);
        boolean showSwatch = !busy && !choosingRegion && hasSelection && message == null;
        swatch.setVisibility(showSwatch ? View.VISIBLE : View.GONE);
        previewButton.setVisibility(choosingRegion && !needsPermission && preview.frame() != null
                ? View.VISIBLE : View.GONE);
        previewButton.setText(preview.isShowingSelectionPreview() ? "调整选区" : "预览选区");
        previewButton.setEnabled(!busy && hasSelection);
        previewButton.setAlpha(previewButton.isEnabled() ? 1 : .5f);
        primaryButton.setText(needsPermission ? "授权设置" : choosingRegion ? "保存 PNG" : "复制色值");
        primaryButton.setContentDescription(needsPermission ? "打开无障碍设置" : null);
        primaryButton.setEnabled(!busy && (hasSelection || needsPermission));
        primaryButton.setAlpha(primaryButton.isEnabled() ? 1 : .5f);
        if (capturing || saving) {
            details.setText(capturing ? "正在获取画面…" : "正在保存截图…");
        } else if (message != null) {
            details.setText(message);
        } else if (choosingRegion && hasSelection) {
        details.setText(context.getString(R.string.host_region_details, region.width(), region.height(),
                region.left, region.top));
        } else if (!choosingRegion && hasSelection) {
            int color = preview.pixelColor();
            swatchBackground.setColor(color);
            details.setText(pixelDetails(color));
        } else {
            details.setText(choosingRegion ? "拖动选择需要保存的区域" : "点按画面读取像素颜色");
        }
    }

    private boolean copyDetails() {
        if (capturing || saving || needsPermission) return false;
        if (choosingRegion) {
            Rect region = preview.copySelection();
            if (region.isEmpty()) return false;
            ClipboardUtil.setClip(context, "[" + region.left + ", " + region.top + ", "
                    + region.width() + ", " + region.height() + "]");
            Toast.makeText(context, "已复制选区坐标与尺寸", Toast.LENGTH_SHORT).show();
        } else {
            if (!preview.hasPixel()) return false;
            ClipboardUtil.setClip(context, pixelDetails(preview.pixelColor()));
            Toast.makeText(context, "已复制颜色与坐标", Toast.LENGTH_SHORT).show();
        }
        return true;
    }

    private String pixelDetails(int color) {
        return hex(color) + "   (" + preview.pixelX() + ", " + preview.pixelY() + ")\nRGB "
                + Color.red(color) + ", " + Color.green(color) + ", " + Color.blue(color);
    }

    private void runPrimaryAction() {
        if (needsPermission) {
            try {
                context.startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                close();
            } catch (RuntimeException error) {
                Toast.makeText(context, "请在系统设置中开启 AI.js Pro 的无障碍服务", Toast.LENGTH_SHORT).show();
            }
        } else if (choosingRegion) {
            save();
        } else if (preview.hasPixel()) {
            ClipboardUtil.setClip(context, hex(preview.pixelColor()));
            Toast.makeText(context, "已复制色值", Toast.LENGTH_SHORT).show();
        }
    }

    private void save() {
        Rect region = preview.copySelection();
        Bitmap source = preview.frame();
        if (closed || capturing || saving || region.isEmpty() || source == null) return;
        saving = true;
        refresh();
        worker.execute(() -> {
            Bitmap output = null;
            String result;
            try {
                output = Bitmap.createBitmap(source, region.left, region.top, region.width(), region.height());
                saveToAlbum(output);
                result = "已保存到相册 · " + ALBUM;
            } catch (IOException | RuntimeException | OutOfMemoryError error) {
                Log.w(TAG, "Unable to save region screenshot", error);
                result = "保存截图失败，请重试";
            } finally {
                if (output != null && output != source) output.recycle();
            }
            String feedback = result;
            main.post(() -> {
                if (closed) return;
                saving = false;
                message = feedback;
                refresh();
            });
        });
    }

    private void saveToAlbum(Bitmap bitmap) throws IOException {
        ContentResolver resolver = context.getContentResolver();
        ContentValues values = new ContentValues();
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT).format(new Date());
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, "AIjs-region-" + stamp + ".png");
        values.put(MediaStore.MediaColumns.MIME_TYPE, "image/png");
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + ALBUM);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri entry = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
        if (entry == null) throw new IOException("无法创建相册文件");
        boolean saved = false;
        try {
            try (OutputStream stream = resolver.openOutputStream(entry)) {
                if (stream == null || !bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) {
                    throw new IOException("PNG 编码失败");
                }
            }
            values.clear();
            values.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (resolver.update(entry, values, null, null) != 1) throw new IOException("无法发布截图到相册");
            saved = true;
        } finally {
            if (!saved) resolver.delete(entry, null, null);
        }
    }

    private void styleTab(TextView tab, boolean active) {
        if (tab.getBackground() != null && tab.isSelected() == active) return;
        tab.setSelected(active);
        tab.setBackground(actionSurface(active ? colors.accent : colors.surfaceSecondary));
        tab.setTextColor(active ? FloatingUiStyle.onColor(colors.accent) : colors.textPrimary);
    }

    private RippleDrawable actionSurface(int background) {
        return new RippleDrawable(ColorStateList.valueOf(colors.accentMuted),
                FloatingUiStyle.rounded(context, background, 12), FloatingUiStyle.rounded(context, Color.WHITE, 12));
    }

    private TextView button(String text, Runnable action) {
        TextView button = label(text, 14, colors.textPrimary);
        button.setGravity(Gravity.CENTER);
        button.setSingleLine(true);
        button.setEllipsize(TextUtils.TruncateAt.END);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private TextView label(String text, int size, int color) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(context);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    private void addPair(LinearLayout row, View first, View second) {
        LinearLayout.LayoutParams firstParams = new LinearLayout.LayoutParams(0, -1, 1);
        firstParams.setMarginEnd(dp(8));
        row.addView(first, firstParams);
        row.addView(second, new LinearLayout.LayoutParams(0, -1, 1));
    }

    private static String hex(int color) { return String.format(Locale.ROOT, "#%06X", color & 0xffffff); }
    private int dp(int value) { return FloatingUiStyle.dp(context, value); }
}
