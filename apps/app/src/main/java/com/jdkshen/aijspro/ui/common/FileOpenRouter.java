package com.jdkshen.aijspro.ui.common;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.widget.Toast;

import com.jdkshen.aijspro.external.fileprovider.AppFileProvider;
import com.jdkshen.aijspro.model.explorer.ExplorerItem;
import com.jdkshen.aijspro.model.explorer.ExplorerSampleItem;
import com.jdkshen.aijspro.model.sample.SampleFiles;
import com.jdkshen.aijspro.model.script.Scripts;
import com.jdkshen.aijspro.ui.editor.ProCodeEditorActivity;
import com.jdkshen.aijspro.ui.explorer.MarkdownPreviewActivity;
import com.stardust.util.IntentUtil;
import com.stardust.util.MimeTypes;

import java.io.File;
import java.io.IOException;
import java.util.Locale;

/** One tap policy shared by the legacy and Miuix file lists. */
public final class FileOpenRouter {
    private FileOpenRouter() {
    }

    public static void open(Context context, ExplorerItem item) {
        if (context == null || item == null) return;
        if (MarkdownPreviewActivity.supports(item.getName())) {
            previewMarkdown(context, item);
            return;
        }
        if (item.isEditable()) {
            Scripts.INSTANCE.edit(context, item.toScriptFile());
            return;
        }

        String path = item.getPath();
        String extension = item.getType();
        String type = extension == null ? "" : extension.toLowerCase(Locale.ROOT);
        if ("apk".equals(type)) {
            IntentUtil.installApkOrToast(context, path, AppFileProvider.AUTHORITY);
            return;
        }

        String mimeType = MimeTypes.fromFile(path);
        if (mimeType == null || "*/*".equals(mimeType)) {
            Toast.makeText(context, "此格式不能直接预览；可从文件菜单选择“用其他应用打开”",
                    Toast.LENGTH_LONG).show();
            return;
        }
        try {
            if (!IntentUtil.viewFile(context, path, mimeType, AppFileProvider.AUTHORITY)) {
                Toast.makeText(context, "没有可打开此文件的应用", Toast.LENGTH_SHORT).show();
            }
        } catch (RuntimeException error) {
            Toast.makeText(context, "打开失败：" + error.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    public static boolean previewMarkdown(Context context, ExplorerItem item) {
        if (item == null) return false;
        File source = new File(item.getPath());
        try {
            MarkdownPreviewActivity.open(context, source, sampleAssetPath(context, item, source));
            return true;
        } catch (IOException | RuntimeException error) {
            Toast.makeText(context, "无法预览 Markdown：" + error.getMessage(), Toast.LENGTH_SHORT).show();
            return false;
        }
    }

    public static boolean editMarkdown(Context context, ExplorerItem item) {
        if (item == null || !MarkdownPreviewActivity.supports(item.getName())) return false;
        File source = new File(item.getPath());
        try {
            String sampleAsset = sampleAssetPath(context, item, source);
            Intent intent = sampleAsset == null
                    ? ProCodeEditorActivity.intent(context, source)
                    : ProCodeEditorActivity.sampleIntent(context, source, sampleAsset);
            while (context instanceof ContextWrapper && !(context instanceof Activity)) {
                Context base = ((ContextWrapper) context).getBaseContext();
                if (base == null || base == context) break;
                context = base;
            }
            if (!(context instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(intent);
            return true;
        } catch (RuntimeException error) {
            Toast.makeText(context, "无法编辑 Markdown：" + error.getMessage(), Toast.LENGTH_SHORT).show();
            return false;
        }
    }

    private static String sampleAssetPath(Context context, ExplorerItem item, File source) {
        if (!(item instanceof ExplorerSampleItem)) return null;
        String root = SampleFiles.sampleRoot(context).getAbsolutePath() + File.separator;
        String path = source.getAbsolutePath();
        if (!path.startsWith(root)) return null;
        return SampleFiles.ASSET_ROOT + "/" + path.substring(root.length()).replace(File.separatorChar, '/');
    }
}
