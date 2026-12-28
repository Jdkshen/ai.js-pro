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

    private String sharedBar() throws Exception {
        return source("../../modules/engine/src/main/java/com/stardust/autojs/runtime/api/ScriptControllerBar.java");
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
        assertTrue(sharedBar().contains("view -> toggleRun()"));
        assertTrue(bar.contains("extends ScriptControllerBar"));
        assertTrue(bar.contains("HostScripts.runningNotificationTasks()"));
        assertTrue(bar.contains("PocRuntime.stopAllScripts(appContext)"));
        assertTrue(bar.contains("displayedStop != runState.stopAction()"));
        assertTrue(bar.contains("scriptFile == null || !scriptFile.isFile()"));
        assertEquals(2, bar.split("runState\\.launchReturned\\(isRunning\\(\\)\\)", -1).length - 1);
        assertTrue(sharedBar().contains("stop ? danger : runAccent"));
        assertFalse(bar.contains("if (execution != null) {\r\n            return true;"));
        assertTrue(bar.indexOf("runState.update(running, now)") < bar.indexOf("if (status != null)"));
    }

    @Test public void hostedLaunchHasAnIndependentButtonAndKeepsTheOnlyStopOwnerInViewHost() throws Exception {
        String bar = source("src/flutterpoc/java/com/jdkshen/aijspro/flutterpoc/PocFloatingBar.java");
        assertTrue(sharedBar().contains("hostedView.setOnClickListener(this::launchHosted)"));
        assertTrue(sharedBar().contains("hostedView.setVisibility(optional)"));
        assertTrue(sharedBar().contains("collapseView.setOnClickListener(view -> setCollapsed(!collapsed))"));
        int start = bar.indexOf("protected void launchHosted(");
        String hosted = bar.substring(start, bar.indexOf("protected void toggleRun(", start));
        assertTrue(hosted.contains("ManualViewHost.launch(appContext, scriptFile, RunRequest.Origin.FLOATING)"));
        assertTrue(hosted.contains("setCollapsed(true)"));
        assertFalse(hosted.contains("ownedToken"));
        assertFalse(hosted.contains("stopAll("));
        assertFalse(hosted.contains("stopCurrentScript("));
    }

    @Test public void explorerNormalClickAndHostedRunAreDistinct() throws Exception {
        String explorer = source("src/main/java/com/jdkshen/aijspro/ui/explorer/ExplorerView.java");
        assertTrue(explorer.contains("run.setOnClickListener(ignored -> runFloatingItem(item))"));
        assertTrue(explorer.contains("run.setOnLongClickListener(ignored -> launchHosted(item))"));
        assertTrue(explorer.contains("mRun.setOnLongClickListener(v -> launchHosted(mExplorerItem))"));
        assertTrue(explorer.contains("if (itemId == HOSTED_RUN) return launchHosted(mSelectedItem)"));
        assertTrue(explorer.contains("ManualViewHost.launch(getContext(), file, RunRequest.Origin.FLOATING)"));
        assertTrue(explorer.contains("ManualViewHost.launch(getContext(), file)"));
    }

    @Test public void collapsingKeepsTheWindowAndRunState() throws Exception {
        String bar = sharedBar();
        int start = bar.indexOf("protected final void setCollapsed(");
        int end = bar.indexOf("private void applyCollapsed(", start);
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
        int start = bar.indexOf("private void stopCurrentScript()");
        int end = bar.indexOf("private void stopAll()", start);
        assertTrue(start >= 0 && end > start);
        String cleanup = bar.substring(start, end);
        assertTrue(cleanup.contains("String token = ownedToken;"));
        assertTrue(cleanup.contains("ownedToken = null;"));
        assertTrue(cleanup.contains("PocRuntime.stopRunningTaskForNotification(token)"));
        assertTrue(cleanup.contains("stopExecution(current)"));
        assertFalse(cleanup.contains("scriptFile.getPath()"));
        assertFalse(cleanup.contains("stopAllScripts("));
        assertTrue(bar.contains("MAIN.postDelayed(statusTick, runState.nextRefreshDelay(now))"));
    }

    @Test public void barLifetimeFollowsPanelAndCannotClearAnotherBarOnDetach() throws Exception {
        String bar = source("src/flutterpoc/java/com/jdkshen/aijspro/flutterpoc/PocFloatingBar.java");
        assertTrue(bar.contains("WeakReference<PocFloatingBar> active"));
        assertTrue(bar.contains("WeakReference<Activity> permissionOwner"));
        assertFalse(java.util.regex.Pattern.compile(
                "(?m)^\\s*private static (?:final )?(?:Context|Activity|WindowManager|\\w*View|LinearLayout) \\w+[^\\n(]*;")
                .matcher(bar).find());
        assertTrue(sharedBar().contains("if (view == barView) onBarDetached()"));
        assertTrue(bar.contains("onBarDetached() { release(false); }"));
        assertTrue(bar.contains("if (bar != null && active.get() == bar) bar.updateLabel()"));
        assertTrue(bar.contains("controllers.get(bar.controllerId) == bar"));
        assertTrue(bar.contains("controllers.remove(controllerId, this)"));
        int start = bar.indexOf("private void release(boolean removeWindow)");
        int end = bar.indexOf("protected void updateLabel()", start);
        assertTrue(start >= 0 && end > start);
        String cleanup = bar.substring(start, end);
        int stop = cleanup.indexOf("stopCurrentScript()");
        int remove = cleanup.indexOf("disposeBar(removeWindow)");
        assertTrue(stop > 0 && remove > stop);
        for (String guard : new String[]{"if (released) return", "released = true", "if (active.get() == this) active.clear()",
                "MAIN.removeCallbacks(statusTick)", "themes.removeListener(themeListener)", "scriptFile = null"}) {
            assertTrue(guard, cleanup.contains(guard) && cleanup.indexOf(guard) < stop);
        }
        String disposal = sharedBar().substring(sharedBar().indexOf("void disposeBar("));
        assertTrue(disposal.contains("if (removeWindow &&"));
        assertTrue(disposal.indexOf("barView = titleView = actionRow = null") >= 0);
        assertTrue(disposal.indexOf("manager.removeViewImmediate(panel)") > disposal.indexOf("barView = titleView = actionRow = null"));
        assertFalse(cleanup.contains("stopAll"));
    }

    @Test public void headerDragKeepsHostedClickAndChevronAccessibilitySeparate() throws Exception {
        String bar = sharedBar();
        assertTrue(bar.contains("child == hostedView || child.getVisibility() != View.VISIBLE"));
        // During the fold the arrow remains interactive, never the hidden hosted-run button.
        assertTrue(bar.contains("if (foldAnimator != null && child != collapseView) continue;"));
        assertTrue(bar.contains("if (handle == null) return foldAnimator != null || super.dispatchTouchEvent(event)"));
        assertTrue(bar.contains("ValueAnimator.ofFloat(from, to)"));
        assertTrue(bar.contains("previous.cancel()"));
        assertTrue(bar.contains("else if (view.isClickable()) view.performClick()"));
        assertTrue(bar.contains("if (dragging) savePosition()"));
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
