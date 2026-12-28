package com.jdkshen.aijspro.ui.explorer;

import com.jdkshen.aijspro.R;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ArrayAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;

import com.jdkshen.aijspro.theme.AijsSystemBars;
import com.jdkshen.aijspro.theme.AppThemePalette;
import com.jdkshen.aijspro.theme.AppThemeRepository;
import com.jdkshen.aijspro.ui.editor.ProCodeEditorActivity;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** Reads a local Markdown file and offers editing of the original file. */
public final class MarkdownPreviewActivity extends AppCompatActivity {
    private static final String EXTRA_PATH = "markdown_path";
    private static final String EXTRA_SAMPLE_ASSET_PATH = "markdown_sample_asset_path";
    private static final String STATE_SCROLL_Y = "markdown_scroll_y";
    private static final String DOCUMENT_BASE = "https://markdown.preview.invalid/";
    private static final int MAX_PREVIEW_BYTES = 1024 * 1024;

    private final ExecutorService loader = Executors.newSingleThreadExecutor();
    private final ActivityResultLauncher<Intent> editor = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), result -> loadDocument(scrollY(), true));

    private AppThemePalette palette;
    private TextView title;
    private TextView outline;
    private TextView edit;
    private TextView error;
    private ProgressBar progress;
    private FrameLayout content;
    private WebView webView;
    private Future<?> pendingLoad;
    private int generation;
    private String documentUrl;
    private File displayedFile;
    private String displayedMarkdown;
    private List<MarkdownPreviewRenderer.Heading> headings = Collections.emptyList();

    public static boolean supports(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".md") || lower.endsWith(".markdown");
    }

    public static boolean isMarkdownFile(File file) {
        return file != null && supports(file.getName());
    }

    public static Intent intent(Context context, File file) {
        return intent(context, file, null);
    }

    public static Intent intent(Context context, File file, String sampleAssetPath) {
        return new Intent(context, MarkdownPreviewActivity.class)
                .putExtra(EXTRA_PATH, file.getAbsolutePath())
                .putExtra(EXTRA_SAMPLE_ASSET_PATH, sampleAssetPath);
    }

    public static void open(Context context, File file) throws IOException {
        open(context, file, null);
    }

    public static void open(Context context, File file, String sampleAssetPath) throws IOException {
        if (!isMarkdownFile(file)) throw new IOException("此文档格式暂不支持预览");
        Intent intent = intent(context, file, sampleAssetPath);
        while (context instanceof ContextWrapper && !(context instanceof Activity)) {
            Context base = ((ContextWrapper) context).getBaseContext();
            if (base == null || base == context) break;
            context = base;
        }
        if (!(context instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(intent);
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        palette = AppThemeRepository.get(this).getPalette();
        AijsSystemBars.apply(this);
        getWindow().setStatusBarColor(palette.statusBar);
        getWindow().setNavigationBarColor(palette.navigationBar);
        WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView())
                .setAppearanceLightNavigationBars(!palette.isDark);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(palette.surfacePrimary);

        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        toolbar.setBackgroundColor(palette.toolbarBackground);
        TextView back = toolbarAction("返回");
        back.setOnClickListener(view -> finish());
        toolbar.addView(back, new LinearLayout.LayoutParams(dp(56), MATCH_PARENT));
        title = new TextView(this);
        title.setTextSize(16);
        title.setTextColor(palette.textPrimary);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        title.setPaddingRelative(dp(4), 0, dp(4), 0);
        toolbar.addView(title, new LinearLayout.LayoutParams(0, MATCH_PARENT, 1));
        outline = toolbarAction("目录");
        outline.setOnClickListener(view -> showOutline());
        toolbar.addView(outline, new LinearLayout.LayoutParams(dp(60), MATCH_PARENT));
        edit = toolbarAction("编辑");
        toolbar.addView(edit, new LinearLayout.LayoutParams(dp(60), MATCH_PARENT));
        root.addView(toolbar, new LinearLayout.LayoutParams(MATCH_PARENT, dp(52)));

        content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));
        progress = new ProgressBar(this);
        progress.setIndeterminateTintList(ColorStateList.valueOf(palette.accent));
        progress.setContentDescription("正在预览文档");
        content.addView(progress, new FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER));
        error = new TextView(this);
        error.setTextSize(15);
        error.setGravity(Gravity.CENTER);
        error.setTextColor(palette.textSecondary);
        error.setPadding(dp(24), 0, dp(24), 0);
        error.setVisibility(View.GONE);
        content.addView(error, new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER));

        setContentView(root);
        loadDocument(state == null ? 0 : state.getInt(STATE_SCROLL_Y), false);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        loadDocument(0, false);
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        state.putInt(STATE_SCROLL_Y, scrollY());
        super.onSaveInstanceState(state);
    }

    @Override
    protected void onDestroy() {
        if (pendingLoad != null) pendingLoad.cancel(true);
        loader.shutdownNow();
        if (webView != null) {
            content.removeView(webView);
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    private void loadDocument(int scrollY, boolean returningFromEditor) {
        if (pendingLoad != null) pendingLoad.cancel(true);
        int request = ++generation;
        Intent intent = getIntent();
        String path = intent.getStringExtra(EXTRA_PATH);
        String sampleAsset = intent.getStringExtra(EXTRA_SAMPLE_ASSET_PATH);
        File file = path == null ? null : new File(path);
        File previousFile = returningFromEditor ? displayedFile : null;
        String previousMarkdown = returningFromEditor ? displayedMarkdown : null;
        edit.setEnabled(false);
        outline.setEnabled(false);
        error.setVisibility(View.GONE);
        if (previousFile == null) showLoading();
        if (!isMarkdownFile(file)) {
            title.setText(R.string.host_markdown_title);
            showMessage("Markdown 文件路径无效");
            return;
        }
        title.setText(file.getName());
        title.setTooltipText(file.getName());
        pendingLoad = loader.submit(() -> {
            File source = null;
            String markdown = null;
            String html = null;
            MarkdownPreviewRenderer.RenderedDocument document = null;
            String message = null;
            boolean unchanged = false;
            try {
                source = file.getCanonicalFile();
                if (!source.isFile() || !source.canRead()) {
                    source = null;
                    throw new IOException("文件不存在或无法读取");
                }
                markdown = readMarkdown(source);
                unchanged = source.equals(previousFile) && markdown.equals(previousMarkdown);
                if (!unchanged) {
                    document = MarkdownPreviewRenderer.render(markdown);
                    if (document.body.isEmpty()) message = "文档为空";
                    else html = MarkdownPreviewRenderer.page(document.body, palette);
                }
            } catch (IOException exception) {
                message = exception.getMessage();
            } catch (RuntimeException | StackOverflowError exception) {
                message = "无法预览此文档";
            }
            File readyFile = source;
            String readyMarkdown = markdown;
            String readyHtml = html;
            MarkdownPreviewRenderer.RenderedDocument readyDocument = document;
            String previewMessage = message;
            boolean keepPreview = unchanged;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || request != generation) return;
                if (readyFile != null) {
                    edit.setEnabled(true);
                    edit.setOnClickListener(view -> openEditor(readyFile, sampleAsset));
                }
                if (keepPreview && displayedFile != null && webView != null) {
                    outline.setEnabled(true);
                } else if (previewMessage != null || readyHtml == null) {
                    showMessage(previewMessage == null ? "无法预览此文档" : previewMessage);
                } else {
                    showLoading();
                    showDocument(readyHtml, readyDocument.headings, readyFile, readyMarkdown, request, scrollY);
                }
            });
        });
    }

    private static String readMarkdown(File file) throws IOException {
        try (FileInputStream input = new FileInputStream(file);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int size;
            while ((size = input.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                if (output.size() + size > MAX_PREVIEW_BYTES) {
                    throw new IOException("文档超过 1 MiB，请用编辑器打开");
                }
                output.write(buffer, 0, size);
            }
            String text = new String(output.toByteArray(), StandardCharsets.UTF_8);
            return text.startsWith("\ufeff") ? text.substring(1) : text;
        }
    }

    private void showDocument(String html, List<MarkdownPreviewRenderer.Heading> documentHeadings,
                              File file, String markdown, int request, int scrollY) {
        if (webView == null) {
            webView = new WebView(this);
            webView.setBackgroundColor(palette.surfacePrimary);
            WebSettings settings = webView.getSettings();
            settings.setJavaScriptEnabled(false);
            settings.setAllowFileAccess(false);
            settings.setAllowContentAccess(false);
            settings.setBlockNetworkLoads(true);
            content.addView(webView, 0, new FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT));
        }
        WebView page = webView;
        documentUrl = DOCUMENT_BASE + request + "/";
        page.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                if (request != generation || !documentUrl.equals(url)) return;
                progress.setVisibility(View.GONE);
                view.setVisibility(View.VISIBLE);
                view.post(() -> {
                    if (request == generation && view == webView) view.scrollTo(0, scrollY);
                });
                displayedFile = file;
                displayedMarkdown = markdown;
                headings = documentHeadings;
                outline.setEnabled(true);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest navigation) {
                Uri target = navigation.getUrl();
                String destination = target.toString();
                if (destination.startsWith(documentUrl + "#")) return false;
                if (!destination.startsWith(DOCUMENT_BASE) && navigation.isForMainFrame()
                        && navigation.hasGesture() && MarkdownPreviewRenderer.isWebLink(destination)) {
                    openLink(target);
                }
                return true;
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                content.removeView(view);
                view.destroy();
                if (webView == view) {
                    webView = null;
                    outline.setEnabled(false);
                    headings = Collections.emptyList();
                    showMessage("无法预览此文档");
                }
                return true;
            }
        });
        page.loadDataWithBaseURL(documentUrl, html, "text/html", "utf-8", documentUrl);
    }

    private void showOutline() {
        WebView page = webView;
        String pageUrl = documentUrl;
        if (page == null || pageUrl == null) return;
        AlertDialog.Builder dialog = new AlertDialog.Builder(this, palette.isDark
                ? AlertDialog.THEME_DEVICE_DEFAULT_DARK : AlertDialog.THEME_DEVICE_DEFAULT_LIGHT)
                .setTitle("目录");
        List<MarkdownPreviewRenderer.Heading> entries = headings;
        if (entries.isEmpty()) {
            dialog.setMessage("文档没有可跳转的标题").setPositiveButton(android.R.string.ok, null).show();
            return;
        }

        int minimumLevel = 6;
        for (MarkdownPreviewRenderer.Heading entry : entries) {
            minimumLevel = Math.min(minimumLevel, entry.level);
        }
        int firstLevel = minimumLevel;
        ArrayAdapter<MarkdownPreviewRenderer.Heading> rows = new ArrayAdapter<MarkdownPreviewRenderer.Heading>(
                dialog.getContext(), android.R.layout.simple_list_item_1, entries) {
            @Override
            public View getView(int position, View recycled, ViewGroup parent) {
                TextView row = recycled instanceof TextView ? (TextView) recycled
                        : (TextView) LayoutInflater.from(getContext()).inflate(
                                android.R.layout.simple_list_item_1, parent, false);
                MarkdownPreviewRenderer.Heading entry = entries.get(position);
                row.setText(entry.title.isEmpty() ? "无标题" : entry.title);
                row.setTextColor(palette.textPrimary);
                row.setMaxLines(2);
                row.setEllipsize(TextUtils.TruncateAt.END);
                row.setPaddingRelative(dp(24 + (entry.level - firstLevel) * 14), dp(6), dp(24), dp(6));
                return row;
            }
        };
        dialog.setAdapter(rows, (ignored, position) -> {
            if (webView == page && pageUrl.equals(documentUrl)) {
                jumpToHeading(page, entries.get(position).id);
            }
        }).show();
    }

    private void jumpToHeading(WebView page, String id) {
        // A fragment load on loadDataWithBaseURL can lose the in-memory document.
        // CSP still blocks document scripts while this native scroll command runs.
        page.getSettings().setJavaScriptEnabled(true);
        page.evaluateJavascript("(function(){var heading=document.getElementById(decodeURIComponent("
                        + JSONObject.quote(Uri.encode(id)) + "));if(heading)heading.scrollIntoView(true);})()",
                ignored -> {
                    if (webView == page) page.getSettings().setJavaScriptEnabled(false);
                });
    }

    private void openEditor(File file, String sampleAsset) {
        Intent intent = TextUtils.isEmpty(sampleAsset) ? ProCodeEditorActivity.intent(this, file)
                : ProCodeEditorActivity.sampleIntent(this, file, sampleAsset);
        editor.launch(intent);
    }

    private void openLink(Uri uri) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (ActivityNotFoundException ignored) {
            Toast.makeText(this, "没有可打开此链接的应用", Toast.LENGTH_SHORT).show();
        }
    }

    private void showMessage(String message) {
        outline.setEnabled(false);
        displayedFile = null;
        displayedMarkdown = null;
        if (webView != null) webView.setVisibility(View.INVISIBLE);
        progress.setVisibility(View.GONE);
        error.setText(message);
        error.setVisibility(View.VISIBLE);
    }

    private void showLoading() {
        displayedFile = null;
        displayedMarkdown = null;
        headings = Collections.emptyList();
        if (webView != null) webView.setVisibility(View.INVISIBLE);
        progress.setVisibility(View.VISIBLE);
    }

    private TextView toolbarAction(String label) {
        TextView view = new TextView(this);
        view.setText(label);
        view.setTextColor(new ColorStateList(new int[][]{
                {android.R.attr.state_enabled}, {}}, new int[]{palette.accent, palette.textDisabled}));
        view.setTextSize(15);
        view.setGravity(Gravity.CENTER);
        view.setFocusable(true);
        TypedValue background = new TypedValue();
        if (getTheme().resolveAttribute(android.R.attr.selectableItemBackground, background, true)) {
            view.setBackgroundResource(background.resourceId);
        }
        return view;
    }

    private int scrollY() {
        return webView == null ? 0 : webView.getScrollY();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
