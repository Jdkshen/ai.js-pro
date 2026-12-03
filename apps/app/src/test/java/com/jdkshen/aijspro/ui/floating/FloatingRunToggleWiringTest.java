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

    @Test public void circularMenuHasOneToggleWithLiveStateAndOwnedPollingLifetime() throws Exception {
        String menu = source("src/main/java/com/jdkshen/aijspro/ui/floating/CircularMenu.java");
        String layout = source("src/main/res/layout/circular_action_menu.xml");
        assertTrue(menu.contains("R.id.script_list, CircularMenu.this::toggleScript"));
        assertFalse(layout.contains("@+id/stop_all_scripts"));
        assertTrue(menu.contains("HostScripts.runningNotificationTasks()"));
        assertTrue(menu.contains("HostScripts.stopAllScripts(mContext)"));
        assertTrue(menu.contains("displayedStop != mRunState.stopAction()"));
        assertTrue(menu.contains("mRunHandler.removeCallbacks(mRunStatusTick)"));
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
        assertFalse(bar.contains("addCollapsible(actions, action(context, \"⏹\""));
        assertTrue(bar.contains("HostScripts.runningNotificationTasks()"));
        assertTrue(bar.contains("PocRuntime.stopAllScripts(appContext)"));
        assertTrue(bar.contains("displayedStop != runState.stopAction()"));
        assertTrue(bar.contains("scriptFile == null || !scriptFile.isFile()"));
        assertEquals(2, bar.split("runState\\.launchReturned\\(isRunning\\(\\)\\)", -1).length - 1);
        assertTrue(bar.contains("chip.setColor(stop ? 0xFFD32F2F"));
        assertFalse(bar.contains("if (execution != null) {\r\n            return true;"));
        assertTrue(bar.indexOf("runState.update(running, now)") < bar.indexOf("if (status != null)"));
    }
}
