package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class StudioSessionTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static final String SPECIAL = "@string/name {{x}} <button/> \n \" ' \\ ); $" + "{data} 🟣 \u2028";
    private final StudioSession session = new StudioSession(StudioDocument.sample());

    @Test public void addMoveAndRemoveDoNotRebindByArrayPosition() throws Exception {
        session.add(false);
        assertEquals("text1", session.item().getString("id"));
        session.add(true);
        assertEquals("button1", session.item().getString("id"));
        assertEquals("status", StudioSession.action(session.document(), "button1").getString("target"));
        session.edit(doc -> StudioSession.action(doc, "button1").put("target", "text1")
                .put("value", SPECIAL), false);
        session.move(-1);
        assertEquals("button1", session.item().getString("id"));
        assertEquals(3, session.selected());
        assertEquals("text1", StudioSession.action(session.document(), "button1").getString("target"));
        session.select(4);
        assertThrows(IllegalArgumentException.class, session::remove);
        assertEquals(5, session.children().length());
        session.select(3);
        session.remove();
        assertNull(StudioSession.action(session.document(), "button1"));
        assertEquals("text1", session.item().getString("id"));
        session.remove();
        assertEquals(3, session.children().length());
        session.undo();
        session.undo();
        assertEquals(3, session.selected());
        assertEquals("button1", session.item().getString("id"));
        assertEquals(SPECIAL, StudioSession.action(session.document(), "button1").getString("value"));
        StudioDocument.validate(session.document());
    }

    @Test public void noTargetFallsBackToCloseAndLastControlCannotBeDeleted() throws Exception {
        session.remove(); // Remove the default setText button before its target.
        session.select(0);
        session.remove();
        assertEquals("close", session.item().getString("id"));
        assertThrows(IllegalArgumentException.class, session::remove);
        session.add(true);
        JSONObject wire = StudioSession.action(session.document(), session.item().getString("id"));
        assertEquals("close", wire.getString("type"));
        assertFalse(wire.has("target"));
        assertFalse(wire.has("value"));
    }

    @Test public void boundsAndCapacityKeepSelectionValid() {
        session.select(-1);
        session.move(-1);
        assertEquals(0, session.selected());
        session.select(Integer.MAX_VALUE);
        session.move(1);
        assertEquals(2, session.selected());
        assertFalse(session.canUndo());
        for (int i = 3; i < StudioDocument.MAX_CHILDREN; i++) session.add(false);
        assertEquals(StudioDocument.MAX_CHILDREN, session.children().length());
        assertThrows(IllegalArgumentException.class, () -> session.add(true));
        StudioDocument.validate(session.document());
    }

    @Test public void groupedUndoRestoresEntireGestureAndFailedEditDoesNotAffectHistory() throws Exception {
        session.edit(doc -> StudioSession.children(doc).getJSONObject(1).put("text", "开"), false);
        session.edit(doc -> StudioSession.children(doc).getJSONObject(1).put("text", "开始"), true);
        session.edit(doc -> StudioSession.children(doc).getJSONObject(1).put("text", SPECIAL), true);
        assertEquals(SPECIAL, session.item().getString("text"));
        assertThrows(IllegalArgumentException.class, () -> session.edit(doc ->
                StudioSession.children(doc).getJSONObject(1).put("text", "  "), false));
        assertEquals(SPECIAL, session.item().getString("text"));
        session.select(2);
        session.undo();
        assertEquals(1, session.selected());
        assertEquals("模拟检测", session.item().getString("text"));
        assertFalse(session.canUndo());
        session.undo();
        assertEquals(1, session.selected());
    }

    @Test public void replacementMustValidateAndIsUndoable() throws Exception {
        JSONObject initial = session.document();
        assertThrows(IllegalArgumentException.class, () -> session.replace(new JSONObject()));
        assertSame(initial, session.document());
        assertFalse(session.canUndo());
        JSONObject next = StudioDocument.sample();
        StudioSession.children(next).getJSONObject(0).put("size", 22).put("color", "#12ABcd");
        session.replace(next);
        assertEquals(0, session.selected());
        assertEquals(22, session.item().getInt("size"));
        session.undo();
        assertSame(initial, session.document());
        assertEquals(1, session.selected());
        for (int i = 0; i < 21; i++) session.replace(StudioDocument.sample());
        for (int i = 0; i < 20; i++) {
            assertTrue(session.canUndo());
            session.undo();
        }
        assertFalse(session.canUndo());
    }

    @Test public void engineFromHeaderOverridesSuffixAndSuffixHandlesPlainFiles() {
        assertEquals("node", StudioSession.inferEngine("demo.quickjs.js", "\uFEFF\"ui nodejs\";\r\nfoo()"));
        assertEquals("quickjs", StudioSession.inferEngine("demo.node.js", "'ui quickjs';\n"));
        assertEquals("rhino", StudioSession.inferEngine("demo.node.js", " \"ui rhino\";"));
        for (String name : new String[]{"a.node.js", "A.MJS", "test.cjs"})
            assertEquals("node", StudioSession.inferEngine(name, ""));
        for (String name : new String[]{"a.QUICKJS.JS", "test.qjs"})
            assertEquals("quickjs", StudioSession.inferEngine(name, ""));
        assertEquals("rhino", StudioSession.inferEngine("demo.js", "// nodejs\nfoo()"));
    }

    @Test public void rawJsonImportStripsBomAndNeverParsesUnmarkedScript() throws Exception {
        session.edit(doc -> StudioSession.children(doc).getJSONObject(0).put("text", SPECIAL), false);
        String pretty = StudioFiles.format(session.document());
        String data = StudioFiles.sourceData("面板.UI.JSON", "\ufeff" + pretty);
        assertEquals(pretty, data);
        assertEquals(SPECIAL, StudioSession.children(StudioDocument.parse(data)).getJSONObject(0).getString("text"));
        assertNull(StudioFiles.sourceData("run.js", "ui.layout('xml')"));
        assertNull(StudioFiles.sourceData("demo.js", "\"ui\";\nfoo()\n// @aijs-studio-v1 ..."));
        assertNull(StudioFiles.sourceData("config.json", pretty));
    }

    @Test public void largeDraftUsesCompactJsonThatCanBeReopened() throws Exception {
        JSONObject draft = StudioDocument.sample();
        JSONArray items = new JSONArray();
        char[] letters = new char[422];
        Arrays.fill(letters, '测');
        for (int i = 0; i < 24; i++) {
            items.put(new JSONObject().put("id", "label" + i).put("type", "text")
                    .put("size", 16).put("color", "#111111").put("text", new String(letters)));
        }
        draft.getJSONObject("root").put("children", items);
        draft.put("actions", new JSONArray());
        StudioDocument.validate(draft);
        assertTrue(draft.toString(2).getBytes(StandardCharsets.UTF_8).length > StudioDocument.MAX_BYTES);
        String encoded = StudioFiles.format(draft);
        assertEquals(draft.toString(), encoded);
        assertEquals(24, StudioSession.children(StudioDocument.parse(encoded)).length());
    }

    @Test public void independentExportsPreserveSourceAndUseCorrectExtensions() throws Exception {
        File dir = new File(temp.getRoot(), "新目录");
        for (String engine : new String[]{"node", "rhino", "quickjs", "json"}) {
            File created = StudioFiles.writeNew(dir, "  面板  ", engine, SPECIAL);
            assertEquals("面板" + ("json".equals(engine) ? ".ui.json" : "." + engine + ".js"), created.getName());
            assertEquals(dir.getCanonicalFile(), created.getParentFile());
            assertThrows(IOException.class, () -> StudioFiles.writeNew(dir, "面板", engine, "覆盖"));
            assertArrayEquals(SPECIAL.getBytes(StandardCharsets.UTF_8), Files.readAllBytes(created.toPath()));
        }
    }

    @Test public void invalidPathsAndFormatsCreateNothing() throws Exception {
        File dir = temp.newFolder();
        char[] longName = new char[80];
        Arrays.fill(longName, '测');
        for (String name : new String[]{" ", ".", "..", ".hidden", "end.", "../x", "..\\x",
                "sub/file", "sub\\file", "C:bad", "a\nb", "a\u0000b", "a?b", new String(longName)}) {
            assertThrows(IOException.class, () -> StudioFiles.writeNew(dir, name, "node", "content"));
        }
        assertThrows(IOException.class, () -> StudioFiles.writeNew(dir, "name", "unknown", ""));
        assertArrayEquals(new String[0], dir.list());
        assertFalse(new File(dir.getParentFile(), "x.node.js").exists());
    }

    @Test public void concurrentExportsCreateOnlyOneCompleteFile() throws Exception {
        File dir = temp.newFolder();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> one = pool.submit(() -> writeOnce(start, dir, "first"));
            Future<Boolean> two = pool.submit(() -> writeOnce(start, dir, "second"));
            start.countDown();
            boolean firstWon = one.get(5, TimeUnit.SECONDS);
            assertNotEquals(firstWon, two.get(5, TimeUnit.SECONDS));
            String contents = new String(Files.readAllBytes(new File(dir, "same.node.js").toPath()),
                    StandardCharsets.UTF_8);
            assertEquals(firstWon ? "first" : "second", contents);
        } finally {
            pool.shutdownNow();
        }
    }

    private static boolean writeOnce(CountDownLatch start, File dir, String contents) throws Exception {
        start.await();
        try {
            StudioFiles.writeNew(dir, "same", "node", contents);
            return true;
        } catch (IOException error) {
            assertTrue(error.getMessage(), error.getMessage().contains("已存在"));
            return false;
        }
    }
}
