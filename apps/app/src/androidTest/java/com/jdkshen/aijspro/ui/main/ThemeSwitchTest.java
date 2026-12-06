package com.jdkshen.aijspro.ui.main;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.drawable.ColorDrawable;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.preference.PreferenceManager;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;

import androidx.test.platform.app.InstrumentationRegistry;

import com.jdkshen.aijspro.theme.AppThemeRepository;
import com.jdkshen.aijspro.theme.HostUiAppearance;
import com.jdkshen.aijspro.ui.editor.ProCodeEditorActivity;
import com.jdkshen.aijspro.ui.terminal.EmbeddedTerminalActivity;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Appearance regressions across the Flutter host and the native editor and terminal. */
public class ThemeSwitchTest {
    private static final String FLUTTER_PACKAGE = "com.jdkshen.aijspro.flutterpoc.";
    private static final String[] THEME_KEYS = {
            "app_theme_mode", "follow_system_theme", "key_night_mode"
    };

    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private SharedPreferences prefs;
    private Map<String, ?> originalPrefs;
    private String originalSystemMode;
    private Activity activity;
    private File fixture;
    private Instrumentation.ActivityMonitor monitor;

    @Before public void setUp() {
        prefs = PreferenceManager.getDefaultSharedPreferences(instrumentation.getTargetContext());
        originalPrefs = prefs.getAll();
        choose(1);
    }

    @After public void tearDown() throws Exception {
        instrumentation.runOnMainSync(() -> {
            if (activity != null) activity.finish();
            SharedPreferences.Editor restore = prefs.edit();
            for (String key : THEME_KEYS) {
                Object value = originalPrefs.get(key);
                if (value instanceof Integer) restore.putInt(key, (Integer) value);
                else if (value instanceof Boolean) restore.putBoolean(key, (Boolean) value);
                else restore.remove(key);
            }
            restore.apply();
            AppThemeRepository.get(instrumentation.getTargetContext()).refreshFromLegacyTheme();
        });
        if (originalSystemMode != null) shell("cmd uimode night " + originalSystemMode);
        if (monitor != null) instrumentation.removeMonitor(monitor);
        if (fixture != null) fixture.delete();
    }

    @Test public void flutterThemeToggleKeepsHostAliveAndRepaintsItsWindow() throws Exception {
        launchFlutter("GlassFlutterActivity");
        int creations = monitor.getHits();
        for (int round = 0; round < 3; round++) {
            setFlutterTheme(true);
            assertHostBackground(true);
            setFlutterTheme(false);
            assertHostBackground(false);
        }
        assertFalse(activity.isDestroyed());
        assertEquals("theme toggles must not recreate the Flutter host", creations, monitor.getHits());
    }

    @Test public void followingSystemPreservesTheManualChoice() throws Exception {
        setSystemNight("yes");
        assertFalse(AppThemeRepository.get(instrumentation.getTargetContext()).isDark());
        choose(0);
        await(() -> assertTrue(AppThemeRepository.get(instrumentation.getTargetContext()).isDark()));
        setSystemNight("no");
        await(() -> assertFalse(AppThemeRepository.get(instrumentation.getTargetContext()).isDark()));
        setSystemNight("yes");
        await(() -> assertTrue(AppThemeRepository.get(instrumentation.getTargetContext()).isDark()));
        assertFalse(prefs.getBoolean("key_night_mode", true));
        choose(1);
        assertFalse(AppThemeRepository.get(instrumentation.getTargetContext()).isDark());
    }

    @Test public void editorFollowsSystemDespiteSavedManualLightChoice() throws Exception {
        setSystemNight("yes");
        choose(0);
        fixture = File.createTempFile("theme-switch-", ".js",
                instrumentation.getTargetContext().getCacheDir());
        try (FileOutputStream output = new FileOutputStream(fixture)) {
            output.write("// theme regression\nconst value = 1;\n".getBytes(StandardCharsets.UTF_8));
        }
        activity = instrumentation.startActivitySync(ProCodeEditorActivity.intent(
                instrumentation.getTargetContext(), fixture).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        assertNativeBackground(true, false);
        setSystemNight("no");
        assertNativeBackground(false, false);
        assertFalse(activity.isDestroyed());
    }

    @Test public void terminalRepaintsWithoutLosingItsCommand() throws Exception {
        activity = instrumentation.startActivitySync(new Intent(instrumentation.getTargetContext(),
                EmbeddedTerminalActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        assertNativeBackground(false, true);
        AtomicReference<EditText> field = new AtomicReference<>();
        await(() -> {
            EditText command = findEditText(activity.findViewById(android.R.id.content));
            assertNotNull(command);
            command.setText("echo theme-regression");
            field.set(command);
        });
        choose(2);
        assertNativeBackground(true, true);
        choose(1);
        assertNativeBackground(false, true);
        setSystemNight("yes");
        choose(0);
        assertNativeBackground(true, true);
        setSystemNight("no");
        assertNativeBackground(false, true);
        await(() -> assertEquals("echo theme-regression", field.get().getText().toString()));
        assertFalse(activity.isDestroyed());
    }

    @Test public void unifiedLogHostRepaintsInPlace() throws Exception {
        launchFlutter("UnifiedLogFlutterActivity");
        int creations = monitor.getHits();
        assertHostBackground(false);
        setFlutterTheme(true);
        assertHostBackground(true);
        setFlutterTheme(false);
        assertHostBackground(false);
        assertEquals(creations, monitor.getHits());
    }

    private void launchFlutter(String name) {
        Context context = instrumentation.getTargetContext();
        String className = FLUTTER_PACKAGE + name;
        Intent intent = new Intent().setClassName(context, className)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        assumeTrue("Requires a Flutter application variant",
                intent.resolveActivity(context.getPackageManager()) != null);
        monitor = instrumentation.addMonitor(className, null, false);
        activity = instrumentation.startActivitySync(intent);
        assertEquals(className, activity.getClass().getName());
    }

    private void setFlutterTheme(boolean dark) throws Exception {
        Class<?> bridge = Class.forName(FLUTTER_PACKAGE + "PocBridge");
        Method method = bridge.getDeclaredMethod("setTheme", Activity.class, JSONObject.class);
        method.setAccessible(true);
        JSONObject args = new JSONObject().put("dark", dark);
        instrumentation.runOnMainSync(() -> {
            try {
                assertEquals(Boolean.TRUE, method.invoke(null, activity, args));
            } catch (ReflectiveOperationException error) {
                throw new AssertionError(error);
            }
        });
    }

    private void choose(int mode) {
        instrumentation.runOnMainSync(() ->
                AppThemeRepository.get(instrumentation.getTargetContext()).setThemeMode(mode));
    }

    private void assertHostBackground(boolean dark) {
        await(() -> {
            assertFalse(activity.isDestroyed());
            assertEquals(dark, AppThemeRepository.get(activity).isDark());
            assertEquals(HostUiAppearance.surface(dark),
                    ((ColorDrawable) activity.getWindow().getDecorView().getBackground()).getColor());
        });
    }

    private void assertNativeBackground(boolean dark, boolean terminal) {
        await(() -> {
            assertFalse(activity.isDestroyed());
            assertEquals(dark, (activity.getResources().getConfiguration().uiMode
                    & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES);
            com.jdkshen.aijspro.theme.AppThemePalette palette = AppThemeRepository.get(activity).getPalette();
            assertEquals(dark, palette.isDark);
            ViewGroup content = activity.findViewById(android.R.id.content);
            assertNotNull(content.getChildAt(0));
            assertEquals(terminal ? palette.terminalBackground : palette.editorBackground,
                    ((ColorDrawable) content.getChildAt(0).getBackground()).getColor());
        });
    }

    private static EditText findEditText(View view) {
        if (view instanceof EditText) return (EditText) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int index = 0; index < group.getChildCount(); index++) {
                EditText found = findEditText(group.getChildAt(index));
                if (found != null) return found;
            }
        }
        return null;
    }

    private void await(Runnable assertions) {
        long deadline = SystemClock.elapsedRealtime() + 5000;
        AssertionError last;
        do {
            instrumentation.waitForIdleSync();
            AtomicReference<AssertionError> failure = new AtomicReference<>();
            instrumentation.runOnMainSync(() -> {
                try { assertions.run(); }
                catch (AssertionError error) { failure.set(error); }
            });
            last = failure.get();
            if (last == null) return;
            SystemClock.sleep(20);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw last;
    }

    private void setSystemNight(String mode) throws Exception {
        if (originalSystemMode == null) {
            originalSystemMode = shell("cmd uimode night").trim().replace("Night mode: ", "");
        }
        shell("cmd uimode night " + mode);
    }

    private String shell(String command) throws Exception {
        ParcelFileDescriptor descriptor = instrumentation.getUiAutomation().executeShellCommand(command);
        try (ParcelFileDescriptor.AutoCloseInputStream input = new ParcelFileDescriptor.AutoCloseInputStream(descriptor);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[1024];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
