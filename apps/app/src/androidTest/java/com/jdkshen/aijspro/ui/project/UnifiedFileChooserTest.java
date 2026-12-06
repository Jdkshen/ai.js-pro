package com.jdkshen.aijspro.ui.project;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.SystemClock;
import android.preference.PreferenceManager;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.test.platform.app.InstrumentationRegistry;
import androidx.recyclerview.widget.RecyclerView;

import com.afollestad.materialdialogs.DialogAction;
import com.afollestad.materialdialogs.MaterialDialog;
import com.jdkshen.aijspro.R;
import com.jdkshen.aijspro.theme.AppThemeRepository;
import com.jdkshen.aijspro.ui.filechooser.FileChooseListView;
import com.jdkshen.aijspro.ui.filechooser.FileChooserDialogBuilder;
import com.jdkshen.aijspro.ui.terminal.EmbeddedTerminalActivity;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.Assert.*;

public class UnifiedFileChooserTest {
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private Activity activity;
    private MaterialDialog dialog;
    private File root;
    private SharedPreferences prefs;
    private Map<String, ?> originalPrefs;

    @Before public void setUp() throws IOException {
        root = Files.createTempDirectory(instrumentation.getTargetContext().getCacheDir().toPath(),
                "chooser-qa-").toFile();
        prefs = PreferenceManager.getDefaultSharedPreferences(instrumentation.getTargetContext());
        originalPrefs = prefs.getAll();
        activity = instrumentation.startActivitySync(new Intent(instrumentation.getTargetContext(),
                EmbeddedTerminalActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    @After public void tearDown() throws IOException {
        instrumentation.runOnMainSync(() -> {
            if (dialog != null) dialog.dismiss();
            if (activity != null) activity.finish();
            if (prefs != null) {
                SharedPreferences.Editor restore = prefs.edit();
                for (String key : new String[]{"app_theme_mode", "follow_system_theme", "key_night_mode"}) {
                    Object value = originalPrefs.get(key);
                    if (value instanceof Integer) restore.putInt(key, (Integer) value);
                    else if (value instanceof Boolean) restore.putBoolean(key, (Boolean) value);
                    else restore.remove(key);
                }
                restore.apply();
                AppThemeRepository.get(instrumentation.getTargetContext()).refreshFromLegacyTheme();
            }
        });
        if (root != null) {
            try (Stream<Path> paths = Files.walk(root.toPath())) {
                Path[] entries = paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new);
                for (Path entry : entries) Files.deleteIfExists(entry);
            }
        }
    }

    @Test public void chooserStartsInRequestedFolderAndSelectsMarkdownInBothThemes() throws Exception {
        for (int mode : new int[]{1, 2}) {
            File folder = new File(root, "项目文档-" + mode);
            File markdown = new File(folder, "说明.MD");
            assertTrue(folder.mkdir());
            Files.write(markdown.toPath(), "# 说明\n".getBytes(StandardCharsets.UTF_8));

            changeTheme(mode);
            AtomicReference<String> selected = new AtomicReference<>();
            instrumentation.runOnMainSync(() -> {
                dialog = new FileChooserDialogBuilder(activity)
                        .dir(root.getPath(), folder.getPath())
                        .singleChoice(file -> selected.set(file.getPath())).show();
                assertEquals(folder.getPath(), chooser().getCurrentDirectory().getPath());
            });
            clickRow(markdown.getName(), "theme mode " + mode);
            confirm();
            assertEquals(markdown.getPath(), selected.get());
        }
    }

    @Test public void folderChooserNavigatesAndConfirmsTheActiveDirectory() {
        File project = new File(root, "测试项目");
        assertTrue(project.mkdir());
        AtomicReference<String> selected = new AtomicReference<>();

        instrumentation.runOnMainSync(() -> dialog = new FileChooserDialogBuilder(activity)
                .dir(root.getPath()).chooseDir().singleChoice(file -> selected.set(file.getPath())).show());
        clickRow(project.getName(), "directory chooser");
        instrumentation.runOnMainSync(() ->
                assertEquals(project.getPath(), chooser().getCurrentDirectory().getPath()));
        assertNull(selected.get());
        confirm();
        assertEquals(project.getPath(), selected.get());
    }

    private FileChooseListView chooser() {
        return (FileChooseListView) dialog.getCustomView();
    }

    private void confirm() {
        instrumentation.runOnMainSync(() ->
                assertTrue(dialog.getActionButton(DialogAction.POSITIVE).performClick()));
        instrumentation.waitForIdleSync();
    }

    private void changeTheme(int mode) {
        instrumentation.runOnMainSync(() -> AppThemeRepository.get(activity).setThemeMode(mode));
        final int expected = mode == 2 ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO;
        long deadline = SystemClock.uptimeMillis() + 5000;
        int actual;
        do {
            instrumentation.waitForIdleSync();
            actual = activity.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
            if (actual == expected) return;
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        assertEquals("Activity theme must settle before opening its chooser", expected, actual);
    }

    private void clickRow(String label, String context) {
        long deadline = SystemClock.uptimeMillis() + 8000;
        while (SystemClock.uptimeMillis() < deadline) {
            AtomicReference<Boolean> clicked = new AtomicReference<>(false);
            instrumentation.runOnMainSync(() -> {
                RecyclerView list = chooser().findViewById(R.id.explorer_item_list);
                View name = findText(list, label);
                View row = name == null ? null : list.findContainingItemView(name);
                if (row != null) clicked.set(row.performClick());
            });
            if (clicked.get()) {
                instrumentation.waitForIdleSync();
                return;
            }
            SystemClock.sleep(50);
        }
        AtomicReference<String> state = new AtomicReference<>();
        instrumentation.runOnMainSync(() -> {
            FileChooseListView chooser = chooser();
            RecyclerView list = chooser.findViewById(R.id.explorer_item_list);
            state.set("items=" + list.getAdapter().getItemCount() + ", bound=" + list.getChildCount()
                    + ", height=" + list.getHeight() + ", showing=" + dialog.isShowing());
        });
        fail("Missing chooser row: " + label + " (" + context + "; " + state.get() + ")");
    }

    private static View findText(View view, String label) {
        if (view instanceof TextView && label.contentEquals(((TextView) view).getText())) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = 0; index < group.getChildCount(); index++) {
                View result = findText(group.getChildAt(index), label);
                if (result != null) return result;
            }
        }
        return null;
    }
}
