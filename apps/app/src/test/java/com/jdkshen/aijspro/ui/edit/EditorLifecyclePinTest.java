package com.jdkshen.aijspro.ui.edit;

import static org.junit.Assert.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import org.junit.Test;

public class EditorLifecyclePinTest {
    private static String source(String path) throws Exception {
        return new String(Files.readAllBytes(Paths.get("src/main/java/com/jdkshen/aijspro/" + path + ".java")),
                StandardCharsets.UTF_8);
    }

    @Test public void keyboardLoadsOnlyWhenAttached() throws Exception {
        String view = source("ui/edit/keyboard/FunctionsKeyboardView");
        assertFalse(view.contains("protected void onMeasure("));
        assertTrue(view.contains("protected void onAttachedToWindow()"));
        assertTrue(view.contains("mModuleLoad.dispose()"));
    }

    @Test public void restoreUsesTheWriteQueueAndSurvivesInitialLoad() throws Exception {
        String editor = source("ui/edit/EditActivity");
        assertTrue(editor.contains("SNAPSHOTS.execute("));
        assertTrue(editor.contains("Schedulers.from(SNAPSHOTS)"));
        assertTrue(editor.contains("observeOn(SNAPSHOT_READER)"));
        assertTrue(editor.contains("mEditorView::setRestoredText"));
        assertTrue(editor.contains("mReads.dispose()"));
    }

    @Test public void internalNodeControlsAreNotExported() throws Exception {
        for (String service : new String[]{"NodeUiBridgeService", "NodeUiRenderService"}) {
            String code = source("engine/" + service);
            assertTrue(service, code.contains("ContextCompat.registerReceiver(this,"));
            assertTrue(service, code.contains("ContextCompat.RECEIVER_NOT_EXPORTED"));
        }
    }
}
