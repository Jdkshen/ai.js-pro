package com.jdkshen.aijspro.ui.floating;

import org.junit.Test;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import static org.junit.Assert.*;

/** No Android window/script is touched; protects the state source and stop scope at both UI boundaries. */
public class FloatingRunToggleWiringTest {
    private String source(String path) throws Exception {
        return new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8);
    }

    @Test public void circularMenuUsesFiveActionsAndRetainsTheRealScriptLauncher() throws Exception {
        String menu = source("src/main/java/com/jdkshen/aijspro/ui/floating/CircularMenu.java");
        String layout = source("src/main/res/layout/circular_action_menu.xml");
        assertEquals(5, layout.split("<ImageView", -1).length - 1);
        assertTrue(menu.contains("R.id.floating_tasks, CircularMenu.this::showTasks"));
        assertTrue(menu.contains("R.id.floating_log, CircularMenu.this::showLog"));
        assertTrue(menu.contains("R.id.floating_graphics, CircularMenu.this::showGraphics"));
        assertTrue(menu.contains("R.id.layout_inspect, CircularMenu.this::inspectLayout"));
        assertTrue(menu.contains("R.id.floating_stop_all, CircularMenu.this::stopAllScripts"));
        assertTrue(menu.contains("FloatingTaskPanel.stopAll(mContext)"));
        assertTrue(menu.contains("}, this::showFileManager)"));
        assertTrue(menu.contains("accepted = HostScripts.runScript(mContext, item.getPath())"));
        assertTrue(menu.contains("if (!accepted)"));
        assertTrue(menu.contains("mRunState.startFailed()"));
        assertTrue(menu.contains("if (accepted) dialog.dismiss()"));
        assertFalse(menu.contains("Scripts.INSTANCE.run(item.toScriptFile())"));
        assertTrue(menu.contains("mRunState.launchReturned(HostScripts.runningNotificationTasks().length() > 0)"));
    }

    @Test public void floatingBarUsesTheSameLiveStateInsteadOfStickyExecutionAndSeparateStop() throws Exception {
        String bar = source("src/flutterpoc/java/com/jdkshen/aijspro/flutterpoc/PocFloatingBar.java");
        assertTrue(bar.contains("view -> toggleRun()"));
        assertTrue(bar.contains("HostScripts.runningNotificationTasks()"));
        assertTrue(bar.contains("PocRuntime.stopAllScripts(appContext)"));
        assertTrue(bar.contains("displayedStop != runState.stopAction()"));
        assertTrue(bar.contains("scriptFile == null || !scriptFile.isFile()"));
        assertEquals(2, bar.split("runState\\.launchReturned\\(isRunning\\(\\)\\)", -1).length - 1);
        assertTrue(bar.contains("stop ? colors.danger : colors.accent"));
        assertFalse(bar.contains("if (execution != null) {\r\n            return true;"));
        assertTrue(bar.indexOf("runState.update(running, now)") < bar.indexOf("if (status != null)"));
    }

    @Test public void collapsingKeepsTheWindowAndRunState() throws Exception {
        String bar = source("src/flutterpoc/java/com/jdkshen/aijspro/flutterpoc/PocFloatingBar.java");
        int start = bar.indexOf("private static void setCollapsed(");
        int end = bar.indexOf("private static void applyCollapsed(", start);
        assertTrue(start >= 0 && end > start);
        String collapse = bar.substring(start, end);
        assertTrue(collapse.contains("applyCollapsed()"));
        assertTrue(collapse.contains("resizeWindow()"));
        assertFalse(collapse.contains("install("));
        assertFalse(collapse.contains("removeView("));
        assertFalse(collapse.contains("new FloatingRunState"));
        assertTrue(bar.contains("int optional = collapsed ? View.GONE : View.VISIBLE"));
        assertTrue(bar.contains("actionRow.setVisibility(optional)"));
        assertTrue(bar.contains("width = arrow.width + arrow.leftMargin + arrow.rightMargin"));
    }

    @Test public void switchingAndClosingTargetOnlyTheExecutionStartedByThisBar() throws Exception {
        String bar = source("src/flutterpoc/java/com/jdkshen/aijspro/flutterpoc/PocFloatingBar.java");
        assertTrue(bar.contains("ownedToken = PocRuntime.runScript("));
        int start = bar.indexOf("private static void stopCurrentScript()");
        int end = bar.indexOf("private static void stopAll()", start);
        assertTrue(start >= 0 && end > start);
        String cleanup = bar.substring(start, end);
        assertTrue(cleanup.contains("String token = ownedToken;"));
        assertTrue(cleanup.contains("ownedToken = null;"));
        assertTrue(cleanup.contains("PocRuntime.stopRunningTaskForNotification(token)"));
        assertTrue(cleanup.contains("stopExecution(current)"));
        assertFalse(cleanup.contains("scriptFile.getPath()"));
        assertFalse(cleanup.contains("stopAllScripts("));
        assertTrue(bar.contains("MAIN.postDelayed(STATUS_TICK, runState.nextRefreshDelay(now))"));
    }

    @Test public void editorUsesOnlyVerifiedBundledSampleAssetsForReset() throws Exception {
        String bar = source("src/flutterpoc/java/com/jdkshen/aijspro/flutterpoc/PocFloatingBar.java");
        assertTrue(bar.contains("PocIntegration.bundledSampleAssetPath(appContext, samples, scriptFile)"));
        assertTrue(bar.contains("ProCodeEditorActivity.sampleIntent(appContext, scriptFile, asset)"));
        assertTrue(bar.contains("ProCodeEditorActivity.intent(appContext, scriptFile)"));
        String resolver = source("src/flutterpoc/java/com/jdkshen/aijspro/flutterpoc/PocIntegration.java");
        assertTrue(resolver.contains("if (!disk.getPath().startsWith(samples.getPath() + File.separator)) return null;"));
        assertTrue(resolver.contains("return assetExists(context, assetPath) ? assetPath : null;"));
    }
}
