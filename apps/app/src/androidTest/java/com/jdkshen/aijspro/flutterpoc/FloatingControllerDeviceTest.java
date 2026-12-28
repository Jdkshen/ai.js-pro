package com.jdkshen.aijspro.flutterpoc;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.test.platform.app.InstrumentationRegistry;

import com.jdkshen.aijspro.external.HostScripts;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.OutputStream;
import java.lang.ref.Reference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

/** Requires a Flutter-enabled host and an existing overlay grant. Never changes device permissions. */
public class FloatingControllerDeviceTest {
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private final Context app = instrumentation.getTargetContext();
    private final Set<String> owned = new HashSet<>();
    private final boolean screensEnabled = Boolean.parseBoolean(
            InstrumentationRegistry.getArguments().getString("barScreens", "false"));
    private File root, staged, worker, marker;
    private boolean manual;
    private Path screenshots;

    private static Class<?> barClass() throws Exception {
        return Class.forName("com.jdkshen.aijspro.flutterpoc.PocFloatingBar");
    }

    @org.junit.Rule public final org.junit.rules.TestRule palette = (base, description) ->
            new org.junit.runners.model.Statement() {
                @Override public void evaluate() throws Throwable {
                    if (!"true".equals(InstrumentationRegistry.getArguments().getString("barDark"))) {
                        base.evaluate();
                        return;
                    }
                    com.jdkshen.aijspro.theme.AppThemeRepository themes =
                            com.jdkshen.aijspro.theme.AppThemeRepository.get(app);
                    int previous = themes.getThemeMode();
                    try {
                        instrumentation.runOnMainSync(() -> themes.setThemeMode(2));
                        await("theme applied", themes::isDark);
                        base.evaluate();
                    } finally {
                        instrumentation.runOnMainSync(() -> themes.setThemeMode(previous));
                    }
                }
            };

    @Before public void prepare() throws Exception {
        // cache is outside files/, so project launches exercise actual staging.
        root = Files.createTempDirectory(app.getCacheDir().toPath(), "controller-").toFile().getCanonicalFile();
        worker = new File(root, "worker.js");
        marker = new File(root, "result.txt");
        byte[] digest = MessageDigest.getInstance("SHA-1").digest(root.getPath().getBytes(StandardCharsets.UTF_8));
        StringBuilder id = new StringBuilder();
        for (int i = 0; i < 6; i++) id.append(String.format(java.util.Locale.US, "%02x", digest[i] & 255));
        File candidate = new File(app.getFilesDir().getCanonicalFile(), "script-staging/" + id);
        assertEquals(candidate, candidate.getCanonicalFile());
        assertFalse(Files.exists(candidate.toPath(), LinkOption.NOFOLLOW_LINKS));
        staged = candidate;
        Log.i("ControllerTest", "Owned source " + root + ", reserved staging " + staged);
    }

    @Test public void looseMainKeepsOriginalDirectory() throws Exception {
        File sibling = new File(root, "neighbor");
        assertTrue(sibling.mkdir());
        assertTrue(new File(sibling, "other.dex").createNewFile());
        File main = write("main.js", "\"rhino\";\nfiles.write(" + JSONObject.quote(marker.getPath())
                + ", String(files.cwd()));");
        String token = launch(main);
        await("single script marker", marker::isFile);
        await("single script exit", () -> !live(token));
        assertEquals(root, new File(read(marker)).getCanonicalFile());
        assertFalse("loose script staged its neighbours", staged.exists());
    }

    @Test public void rhinoUiFinishThenRunWorkerTwice() throws Exception {
        write("project.json", "{\"name\":\"ControllerTest\",\"main\":\"main.js\",\"engine\":\"rhino\"}");
        exercise("rhino", "me instanceof Packages.com.stardust.autojs.engine.RhinoJavaScriptEngine",
                "\"ui\";\n\"rhino\";\n$ui.layout(<vertical><text text=\"Controller test\"/></vertical>);\n",
                "$engines", "$ui.finish();");
        assertTrue("UI test must exercise project staging", new File(staged, "main.js").isFile());
    }

    @Test public void quickJsNaturalExitThenRunWorkerTwice() throws Exception {
        exercise("quickjs", "String(me.engineName).toLowerCase().indexOf('quickjs') >= 0",
                "\"quickjs\";\n", "engines", "");
    }

    @Test public void nodeNaturalExitThenRunWorkerTwice() throws Exception {
        exercise("nodejs", "typeof process !== 'undefined' && !!process.versions.node",
                "\"nodejs\";\n", "$engines", "");
    }

    @Test public void editorAndFileManagerWaitForPlayOnChineseScript() throws Exception {
        assertTrue("overlay grant required", android.provider.Settings.canDrawOverlays(app));
        assertTrue("Flutter host required", HostScripts.isAvailable());
        requireIdleManualLauncher();
        manual = true;
        String source = "\"rhino\";\nfiles.append(" + JSONObject.quote(marker.getPath())
                + ",String(engines.myEngine().getSource())+'\\n');\n";
        if (screensEnabled) {
            // Hold only the first manual run while the running icon is captured.
            source += "var deadline=Date.now()+30000;\nwhile(!files.exists("
                    + JSONObject.quote(new File(root, "release-shot").getPath())
                    + ") && Date.now()<deadline) sleep(50);\n";
        }
        worker = write("单文件悬浮运行.js", source);
        Class<?> type = Class.forName("com.jdkshen.aijspro.ui.editor.ProCodeEditorActivity");
        Intent intent = (Intent) type.getMethod("intent", Context.class, File.class).invoke(null, app, worker);
        SharedPreferences prefs = app.getSharedPreferences("pro_code_editor", Context.MODE_PRIVATE);
        Map<String, ?> previous = prefs.getAll();
        // Separate task prevents singleTop from reusing a user's existing editor.
        Activity editor = instrumentation.startActivitySync(intent.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK));
        try {
            await("editor loaded test file", () -> onMain(() -> {
                Object tab = field(editor, "mActiveTab");
                return editor.hasWindowFocus() && tab != null && worker.equals(field(tab, "file"))
                        && Boolean.TRUE.equals(field(field(tab, "editor"), "ready"));
            }));
            onMain(() -> {
                Method action = type.getDeclaredMethod("floatingRun");
                action.setAccessible(true);
                action.invoke(editor);
                return null;
            });
            String line = worker.getPath() + "\n";
            checkManualPlay("editor", "", line);
            requireIdleManualLauncher();
            onMain(() -> {
                Method show = barClass().getDeclaredMethod("show", Activity.class, String.class);
                show.setAccessible(true);
                JSONObject response = (JSONObject) show.invoke(null, editor, worker.getPath());
                assertFalse(response.getBoolean("needsPermission"));
                return null;
            });
            checkManualPlay("file manager", line, line + line);
            assertEquals(source, read(worker));
        } finally {
            instrumentation.runOnMainSync(editor::finish);
            await("editor destruction", () -> onMain(editor::isDestroyed));
            // Restore only session keys touched by this file, never clear all settings.
            String suffix = "_" + Integer.toHexString(worker.getAbsolutePath().hashCode());
            SharedPreferences.Editor restore = prefs.edit();
            for (String key : new String[]{"open_tabs", "active_tab", "ace_viewport_version", "text_size_sp",
                    "cursor" + suffix, "scroll_x" + suffix, "scroll_y" + suffix}) {
                Object value = previous.get(key);
                if (value == null) restore.remove(key);
                else if (value instanceof String) restore.putString(key, (String) value);
                else if (value instanceof Integer) restore.putInt(key, (Integer) value);
                else if (value instanceof Float) restore.putFloat(key, (Float) value);
            }
            assertTrue(restore.commit());
        }
    }

    private void requireIdleManualLauncher() throws Exception {
        onMain(() -> {
            assertNull("an existing manual bar would be replaced", activeBar());
            assertEquals("manual run button would stop unrelated work", 0,
                    HostScripts.runningNotificationTasks().length());
            return null;
        });
    }

    private void checkManualPlay(String source, String before, String after) throws Exception {
        await(source + " manual bar", () -> onMain(() -> findBar() != null));
        boolean capture = "editor".equals(source) && screensEnabled;
        Rect expanded = checkLayout(false);
        if (capture) capturePanel("expanded", expanded);
        toggleCollapse();
        Rect collapsed = checkLayout(true);
        assertTrue("collapsed window still occupies expanded area",
                collapsed.width() < expanded.width() && collapsed.height() < expanded.height());
        assertEquals("fold moved the right edge", expanded.right, collapsed.right);
        assertEquals("fold moved the top edge", expanded.top, collapsed.top);
        if (capture) capturePanel("collapsed", collapsed);
        toggleCollapse();
        Rect restored = checkLayout(false);
        assertEquals("fold/unfold must restore the original bounds", expanded, restored);
        assertNull("opening the bar ran the script", onMain(() -> field(findBar(), "ownedToken")));
        if (before.isEmpty()) assertFalse(marker.exists());
        else assertEquals(before, read(marker));
        String token = clickRun(source);
        if (capture) {
            try {
                await("running marker", () -> marker.isFile() && after.equals(read(marker)));
                await("running action", () -> onMain(() -> "停止全部脚本".equals(
                        ((View) field(findBar(), "runView")).getContentDescription())));
                await("running label", () -> onMain(() -> "运行中".contentEquals(
                        ((TextView) field(findBar(), "statusView")).getText())));
                Rect running = checkLayout(false);
                assertTrue("worker already exited before capture", live(token));
                capturePanel("running", running);
                assertTrue("worker exited during capture", live(token));
            } finally {
                write("release-shot", "");
            }
        }
        await(source + " script exit", () -> !live(token));
        assertEquals(after, read(marker));
        await(source + " reset to play", () -> onMain(() ->
                "运行当前脚本".equals(((View) field(findBar(), "runView")).getContentDescription())
                        && "待运行".contentEquals(((TextView) field(findBar(), "statusView")).getText())));
        checkLogSheet();
        closeBar();
        assertNull(onMain(this::findBar));
        Log.i("ControllerTest", source + " waited for Play, ran once, closed " + token);
    }

    /** Only inspect the test bar's sheet visibility; never capture or read log entries. */
    private void checkLogSheet() throws Exception {
        Object sheet = onMain(() -> {
            Object bar = findBar();
            View log = (View) field(bar, "logView");
            assertTrue(log.isShown() && log.isEnabled() && log.performClick());
            return field(bar, "logSheet");
        });
        assertNotNull(sheet);
        Method showing = sheet.getClass().getDeclaredMethod("isShowing");
        showing.setAccessible(true);
        await("open controller log sheet", () -> onMain(() -> (Boolean) showing.invoke(sheet)));
        await("settle log opening animation", () -> onMain(() -> field(findBar(), "foldAnimator") == null));
        boolean collapsed = onMain(() -> (Boolean) field(findBar(), "collapsed"));
        checkLayout(collapsed);
        onMain(() -> {
            if (collapsed) {
                // The folded bar has no clickable log button. Dismiss the sheet itself.
                Method dismiss = sheet.getClass().getDeclaredMethod("dismiss");
                dismiss.setAccessible(true);
                dismiss.invoke(sheet);
            } else {
                View log = (View) field(findBar(), "logView");
                assertTrue(log.isShown() && log.performClick());
            }
            return null;
        });
        await("dismiss controller log sheet", () -> onMain(() -> !(Boolean) showing.invoke(sheet)));
        await("settle log closing animation", () -> onMain(() -> field(findBar(), "foldAnimator") == null));
        if (onMain(() -> (Boolean) field(findBar(), "collapsed"))) {
            checkLayout(true);
            toggleCollapse();
        }
        checkLayout(false);
    }

    private void toggleCollapse() throws Exception {
        onMain(() -> {
            Object bar = findBar();
            View arrow = (View) field(bar, "collapseView");
            View panel = (View) field(bar, "barView");
            assertTrue(arrow.isShown() && arrow.isEnabled());
            Rect hit = screenBounds(arrow), frame = screenBounds(panel);
            long now = SystemClock.uptimeMillis();
            for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
                MotionEvent event = MotionEvent.obtain(now, now, action,
                        hit.centerX() - frame.left, hit.centerY() - frame.top, 0);
                try {
                    assertTrue("arrow tap not consumed", panel.dispatchTouchEvent(event));
                } finally {
                    event.recycle();
                }
            }
            return null;
        });
    }

    private static Rect screenBounds(View view) {
        int[] xy = new int[2];
        view.getLocationOnScreen(xy);
        // getLocationOnScreen maps local (0,0), the bottom-right corner for a folded chevron.
        // Compare the full transformed bounds, without clipping them to the parent first.
        float[] origin = {0, 0};
        RectF box = new RectF(0, 0, view.getWidth(), view.getHeight());
        view.getMatrix().mapPoints(origin);
        view.getMatrix().mapRect(box);
        box.offset(xy[0] - origin[0], xy[1] - origin[1]);
        Rect result = new Rect();
        box.round(result);
        return result;
    }

    private static void visibleLeaves(View view, ArrayList<View> leaves) {
        if (!view.isShown()) return;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) visibleLeaves(group.getChildAt(i), leaves);
        } else {
            leaves.add(view);
        }
    }

    private Rect checkLayout(boolean collapsed) throws Exception {
        await("layout collapsed=" + collapsed, () -> onMain(() -> {
            Object bar = findBar();
            if (bar == null || !Boolean.valueOf(collapsed).equals(field(bar, "collapsed"))) return false;
            if (field(bar, "foldAnimator") != null) return false;
            View panel = (View) field(bar, "barView");
            return panel.isShown() && panel.isLaidOut() && !panel.isLayoutRequested()
                    && panel.getWidth() == panel.getMeasuredWidth()
                    && panel.getHeight() == panel.getMeasuredHeight();
        }));
        return onMain(() -> {
            Object bar = findBar();
            View panel = (View) field(bar, "barView");
            Rect frame = screenBounds(panel);
            View arrow = (View) field(bar, "collapseView");
            assertEquals(collapsed ? "展开脚本控制条" : "收起脚本控制条", arrow.getContentDescription());
            ArrayList<View> leaves = new ArrayList<>();
            visibleLeaves(panel, leaves);
            assertTrue(leaves.contains(arrow));
            if (collapsed) assertEquals("only expand arrow must remain", 1, leaves.size());
            for (String key : new String[]{"labelView", "dragView", "runView", "editView",
                    "logView", "closeView", "hostedView"}) {
                assertEquals(key + " visibility", !collapsed, ((View) field(bar, key)).isShown());
            }
            for (int i = 0; i < leaves.size(); i++) {
                View child = leaves.get(i);
                Rect bounds = screenBounds(child);
                assertTrue("clipped control " + child + " " + bounds + " in " + frame,
                        !bounds.isEmpty() && frame.contains(bounds));
                for (int j = 0; j < i; j++) {
                    View other = leaves.get(j);
                    assertFalse("overlapping controls: " + child + " and " + other,
                            Rect.intersects(bounds, screenBounds(other)));
                }
            }
            return frame;
        });
    }

    private static boolean arrowRendered(Bitmap screen, Rect hit, int ink) {
        if (hit.left < 0 || hit.top < 0 || hit.right > screen.getWidth() || hit.bottom > screen.getHeight()) {
            return false;
        }
        int matches = 0;
        for (int y = hit.top + hit.height() / 3; y < hit.bottom - hit.height() / 3; y++) {
            for (int x = hit.left + hit.width() / 4; x < hit.right - hit.width() / 4; x++) {
                int pixel = screen.getPixel(x, y);
                if (Math.abs(Color.red(pixel) - Color.red(ink)) < 18
                        && Math.abs(Color.green(pixel) - Color.green(ink)) < 18
                        && Math.abs(Color.blue(pixel) - Color.blue(ink)) < 18) matches++;
            }
        }
        return matches > hit.width() * hit.height() / 180;
    }

    /** Opt in with -e barScreens true. Never persist the full display or any pixels outside the bar. */
    private void capturePanel(String name, Rect frame) throws Exception {
        if (screenshots == null) {
            File cache = app.getExternalCacheDir();
            assertNotNull("external cache unavailable", cache);
            screenshots = Files.createTempDirectory(cache.getCanonicalFile().toPath(), "controller-panels-");
            Log.i("ControllerTest", "Retained panel directory " + screenshots);
        }
        // Resizing an overlay and submitting its new surface are separate operations.
        // Wait for the new buffer before cropping, especially when restoring from the arrow.
        CountDownLatch submitted = new CountDownLatch(1);
        onMain(() -> {
            View panel = (View) field(findBar(), "barView");
            if (Build.VERSION.SDK_INT >= 29 && panel.isHardwareAccelerated()) {
                panel.getViewTreeObserver().registerFrameCommitCallback(submitted::countDown);
            } else {
                panel.postOnAnimation(() -> panel.postOnAnimation(submitted::countDown));
            }
            panel.invalidate();
            return null;
        });
        boolean committed = submitted.await(2, TimeUnit.SECONDS);
        Bitmap screen = null;
        Bitmap crop = null;
        String source = "UiAutomation";
        try {
            if (committed) {
                Rect hit = onMain(() -> screenBounds((View) field(findBar(), "collapseView")));
                int ink = onMain(() -> (Integer) field(findBar(), "runAccent"));
                UiAutomation automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
                long start = SystemClock.elapsedRealtime();
                int count = 0;
                while (true) {
                    screen = automation.takeScreenshot();
                    if (screen != null && screen.getConfig() == Bitmap.Config.HARDWARE) {
                        Bitmap hardware = screen;
                        screen = hardware.copy(Bitmap.Config.ARGB_8888, false);
                        hardware.recycle();
                    }
                    count++;
                    if (screen == null || arrowRendered(screen, hit, ink)) break;
                    screen.recycle();
                    screen = null;
                    assertTrue("arrow missing from screen at " + hit, SystemClock.elapsedRealtime() - start < 1200);
                    instrumentation.waitForIdleSync();
                }
                Log.i("ControllerTest", name + " arrow checks=" + count
                        + " elapsedMs=" + (SystemClock.elapsedRealtime() - start) + " hit=" + hit);
            }
            Rect current = onMain(() -> screenBounds((View) field(findBar(), "barView")));
            if (screen != null && current.equals(frame) && frame.left >= 0 && frame.top >= 0
                    && frame.right <= screen.getWidth() && frame.bottom <= screen.getHeight()) {
                crop = Bitmap.createBitmap(screen, frame.left, frame.top, frame.width(), frame.height());
            } else {
                source = "View.draw";
                crop = onMain(() -> {
                    View panel = (View) field(findBar(), "barView");
                    Bitmap bitmap = Bitmap.createBitmap(panel.getWidth(), panel.getHeight(), Bitmap.Config.ARGB_8888);
                    panel.draw(new Canvas(bitmap));
                    return bitmap;
                });
            }
            Path path = screenshots.resolve(name + ".png");
            try (OutputStream output = Files.newOutputStream(path)) {
                assertTrue(crop.compress(Bitmap.CompressFormat.PNG, 100, output));
            }
            String info = source + " " + crop.getWidth() + "x" + crop.getHeight() + " " + path;
            Log.i("ControllerTest", info);
            Bundle status = new Bundle();
            status.putString("controller_" + name, info);
            instrumentation.sendStatus(0, status);
        } finally {
            if (crop != null && crop != screen) crop.recycle();
            if (screen != null) screen.recycle();
        }
    }

    private Object activeBar() throws Exception {
        Field field = barClass().getDeclaredField("active");
        field.setAccessible(true);
        return ((Reference<?>) field.get(null)).get();
    }

    @Test public void rhinoSingleFileTargetsItselfWithoutRecursion() throws Exception {
        worker = write("single.js", "\"rhino\";\nvar me=engines.myEngine();\n"
                + "if (me.execArgv && me.execArgv.worker) {\n"
                + "  files.append(" + JSONObject.quote(marker.getPath()) + ",String(me.getSource())+'\\n');\n"
                + "} else {\n"
                + "  $engines.startFloatingController(String(me.getSource()),{arguments:{worker:true}});\n"
                + "}\n");
        assertEquals(1, root.list().length);
        String launcher = launch(worker);
        await("single-file launcher exit", () -> !live(launcher));
        assertFalse(marker.exists());
        String token = clickRun("single-file Rhino");
        await("single-file worker exit", () -> !live(token));
        assertTrue("worker argument missing or launch recursed", marker.isFile());
        assertEquals(worker.getPath() + "\n", read(marker));
        closeBar();
        assertNull(onMain(this::findBar));
    }

    @Test public void immediateControllersStopOnlyTheirOwnTokenAndCloseDetaches() throws Exception {
        // Both workers deliberately share one source path. A path-based stop would kill both.
        String base = "var dir=" + JSONObject.quote(root.getPath() + "/") + ";\n"
                + "function waitFor(test){var deadline=Date.now()+30000;\n"
                + " while(!test()){if(Date.now()>deadline)throw Error('test gate timed out'); sleep(50);}}\n";
        write("worker.js", "\"rhino\";\n" + base
                + "var label=String(engines.myEngine().execArgv.label);\n"
                + "files.write(dir+label+'.ready',label);\n"
                + "waitFor(function(){return files.exists(dir+'release');});\n"
                + "files.write(dir+label+'.done',label);\n");
        File main = write("main.js", "\"rhino\";\n" + base
                + "function start(label){return $engines.startFloatingController('./worker.js',"
                + "{arguments:{label:label}},{runImmediately:true});}\n"
                + "var a=start('first'), b=start('second');\n"
                + "waitFor(function(){return files.exists(dir+'stop');});\n"
                + "if(!a.isRunning() || !b.isRunning() || !a.stop()) throw Error('stop not accepted');\n"
                + "waitFor(function(){return !a.isRunning();});\n"
                + "if(!b.isRunning()) throw Error('unrelated worker stopped');\n"
                + "a.close(); b.close(); files.write(dir+'closed','ok');\n");
        String launcher = launch(main);
        await("two immediate workers", () -> new File(root, "first.ready").isFile()
                && new File(root, "second.ready").isFile() && workerTokens().size() == 2);
        Set<String> both = workerTokens();
        assertEquals(2, both.size());
        owned.addAll(both);
        write("stop", "");
        await("stop/close launcher exit", () -> !live(launcher));
        assertTrue("stop or close failed", new File(root, "closed").isFile());
        assertNull("closed bar remains attached", onMain(this::findBar));
        Set<String> running = workerTokens();
        assertEquals("close must detach without stopping the second worker", 1, running.size());
        assertTrue(both.containsAll(running));
        write("release", "");
        for (String token : both) await("immediate worker exit", () -> !live(token));
        assertFalse(new File(root, "first.done").exists());
        assertEquals("second", read(new File(root, "second.done")));
    }

    private Set<String> workerTokens() {
        Set<String> tokens = new HashSet<>();
        JSONArray tasks = HostScripts.runningNotificationTasks();
        for (int i = 0; i < tasks.length(); i++) {
            JSONObject task = tasks.optJSONObject(i);
            if (task != null && worker.getPath().equals(task.optString("path"))) {
                tokens.add(task.optString("token"));
            }
        }
        return tokens;
    }

    private void exercise(String engine, String actualEngine, String preamble, String api, String finish)
            throws Exception {
        String signature = engine + "-中文";
        String workerSource = "\"" + engine + "\";\nvar me=engines.myEngine(), a=me.execArgv;\n"
                + "files.append(" + JSONObject.quote(marker.getPath()) + ", "
                + "String(a.label)+'|'+String(a.n)+'|'+String(a.off)+'|'+(" + actualEngine + ")"
                + "+'|'+String(files.cwd())+'\\n');\n";
        write("worker.js", workerSource);
        File main = write("main.js", preamble + api + ".startFloatingController('./worker.js', "
                + "{arguments:{label:'" + signature + "',n:0,off:false}});\n" + finish);
        String launcher = launch(main);
        await(engine + " launcher exit", () -> !live(launcher));
        await(engine + " bar after launcher exit", () -> onMain(() -> findBar() != null));
        assertFalse("worker started before Run", marker.exists());
        String expected = "";
        for (int round = 1; round <= 2; round++) {
            // Edit the original between launches. A stale private-copy path cannot pass this.
            write("worker.js", workerSource.replace("+'|'+String(files.cwd())", "+'|" + round + "|'+String(files.cwd())"));
            String token = clickRun(engine);
            await(engine + " worker exit", () -> !live(token));
            expected += signature + "|0|false|true|" + round + "|" + root.getPath() + "\n";
            assertTrue(engine + " worker did not write marker", marker.isFile());
            assertEquals(expected, read(marker));
            Log.i("ControllerTest", engine + " worker #" + round + " passed " + token);
        }
        closeBar();
        assertNull(onMain(this::findBar));
    }

    private String clickRun(String engine) throws Exception {
        await(engine + " Run button", () -> onMain(() -> {
            Object bar = findBar();
            if (bar == null) return false;
            View run = (View) field(bar, "runView");
            return run.isShown() && run.isEnabled() && "运行当前脚本".equals(run.getContentDescription());
        }));
        String token = onMain(() -> {
            Object bar = findBar();
            assertNotNull(bar);
            assertEquals(worker, field(bar, "scriptFile"));
            if (manual) assertEquals(0, HostScripts.runningNotificationTasks().length());
            String previous = (String) field(bar, "ownedToken");
            View run = (View) field(bar, "runView");
            assertEquals("运行当前脚本", run.getContentDescription());
            assertTrue(run.performClick());
            String submitted = (String) field(bar, "ownedToken");
            assertNotNull(submitted);
            assertFalse("button failed to submit a fresh run", submitted.equals(previous));
            if (live(submitted)) {
                assertEquals(manual ? "停止全部脚本" : "停止当前脚本", run.getContentDescription());
            }
            return submitted;
        });
        owned.add(token);
        return token;
    }

    private String launch(File script) throws Exception {
        String token = onMain(() -> HostScripts.runScriptWithToken(app, script.getPath()));
        assertNotNull("HostScripts failed to submit " + script, token);
        owned.add(token);
        return token;
    }

    private boolean live(String token) {
        JSONArray tasks = HostScripts.runningNotificationTasks();
        for (int i = 0; i < tasks.length(); i++) {
            JSONObject task = tasks.optJSONObject(i);
            if (task != null && token.equals(task.optString("token"))) return true;
        }
        return false;
    }

    // Debug-only APIs are optional in non-Flutter builds. Reflect just the test-owned bar.
    private Object findBar() throws Exception {
        if (manual) {
            Object active = activeBar();
            return active != null && worker.equals(field(active, "scriptFile")) ? active : null;
        }
        Field table = barClass().getDeclaredField("controllers");
        table.setAccessible(true);
        for (Object bar : ((Map<?, ?>) table.get(null)).values()) {
            File path = (File) field(bar, "scriptFile");
            if (worker.equals(path) || new File(staged, "worker.js").equals(path)) return bar;
        }
        return null;
    }

    private static Object field(Object object, String name) throws Exception {
        for (Class<?> type = object.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(object);
            } catch (NoSuchFieldException inherited) {
                // Presentation state now belongs to the shared ScriptControllerBar.
            }
        }
        throw new NoSuchFieldException(name);
    }

    private <T> T onMain(Callable<T> operation) throws Exception {
        FutureTask<T> task = new FutureTask<>(operation);
        instrumentation.runOnMainSync(task);
        return task.get();
    }

    private void closeBar() throws Exception {
        onMain(() -> {
            Object bar = findBar();
            if (bar != null) {
                String token = (String) field(bar, "ownedToken");
                if (token != null) owned.add(token);
                assertTrue(((View) field(bar, "closeView")).performClick());
            }
            return null;
        });
    }

    private static void await(String phase, Callable<Boolean> check) throws Exception {
        long deadline = SystemClock.elapsedRealtime() + 20000;
        while (!check.call()) {
            if (SystemClock.elapsedRealtime() >= deadline) fail("Timed out: " + phase);
            SystemClock.sleep(80);
        }
    }

    private File write(String name, String text) throws Exception {
        File file = new File(root, name);
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
        return file;
    }

    private static String read(File file) throws Exception {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    @After public void cleanup() throws Exception {
        if (root == null) return;
        if (worker != null) owned.addAll(workerTokens());
        for (String token : owned) if (live(token)) HostScripts.stopNotificationTask(token);
        for (String token : owned) await("cleanup " + token, () -> !live(token));
        if (staged != null && (manual || !owned.isEmpty())) {
            for (int i = 0; i < 3 && onMain(this::findBar) != null; i++) closeBar();
            assertNull("test controller remained attached", onMain(this::findBar));
            for (String token : owned) await("detached worker " + token, () -> !live(token));
        }
        if (staged != null && staged.exists()) {
            File origin = new File(staged, ".aijs-staging-origin.json");
            assertEquals(origin, origin.getCanonicalFile());
            assertEquals(root.getPath(), new JSONObject(read(origin)).getString("sourceDirectory"));
            deleteOwned(staged.toPath());
        }
        deleteOwned(root.toPath());
    }

    private static void deleteOwned(Path directory) throws Exception {
        assertEquals(directory.toFile(), directory.toFile().getCanonicalFile());
        ArrayList<Path> files = new ArrayList<>();
        try (java.util.stream.Stream<Path> paths = Files.walk(directory)) {
            paths.forEach(path -> {
                assertTrue(path.startsWith(directory));
                assertFalse(Files.isSymbolicLink(path));
                files.add(path);
            });
        }
        for (int i = files.size() - 1; i >= 0; i--) Files.delete(files.get(i));
        assertFalse(Files.exists(directory, LinkOption.NOFOLLOW_LINKS));
    }
}
