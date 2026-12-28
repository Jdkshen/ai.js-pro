package com.jdkshen.aijspro.model.sample;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.*;

public class SampleRestoreTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static ByteArrayInputStream data(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String read(File file) throws IOException {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    @Test public void restoresOnlyBundledChildrenAndKeepsLocalFiles() throws IOException {
        File root = temp.newFolder("sample");
        File dir = new File(root, "项目");
        File main = new File(dir, "main.js");
        File local = new File(dir, "本地笔记.md");
        SampleFileWriter.write(main, data("old"), false);
        SampleFileWriter.write(local, data("custom"), false);
        BundledSampleSync.AssetLister list = path -> {
            if (path.equals("sample")) return new String[]{"项目"};
            if (path.equals("sample/项目")) return new String[]{"main.js", "res"};
            if (path.equals("sample/项目/res")) return new String[]{"labels.txt"};
            return new String[0];
        };
        SampleFiles.restore(root, dir, list, path -> data(path));
        assertEquals("sample/项目/main.js", read(main));
        assertEquals("sample/项目/res/labels.txt", read(new File(dir, "res/labels.txt")));
        assertEquals("custom", read(local));
        SampleFiles.restore(root, root, list, path -> data("reset all"));
        assertEquals("reset all", read(main));
        assertEquals("custom", read(local));
    }

    @Test public void missingAssetOrDirectoryReadErrorPreservesOldCopy() throws IOException {
        File root = temp.newFolder("sample");
        File main = new File(root, "old.js");
        SampleFileWriter.write(main, data("local"), false);
        assertThrows(IOException.class, () -> SampleFiles.restore(root, main, path -> new String[0],
                path -> { throw new FileNotFoundException(path); }));
        assertThrows(IOException.class, () -> SampleFiles.restore(root, root,
                path -> { throw new IOException("read failed"); }, path -> data("unused")));
        assertEquals("local", read(main));
    }

    @Test public void restoreRejectsSiblingWithSamePrefix() throws IOException {
        File root = temp.newFolder("sample");
        File other = temp.newFolder("sample-copy");
        assertThrows(IOException.class, () -> SampleFiles.restore(root, other,
                path -> new String[]{"main.js"}, path -> data("wrong")));
        assertEquals(0, other.list().length);
    }

    @Test public void importingOverAnExistingScriptNeverChangesIt() throws IOException {
        File dir = temp.newFolder("project");
        File target = new File(dir, "main.js");
        SampleFileWriter.write(target, data("my work"), false);
        SampleFileWriter.write(target, data("upstream"), false);
        assertEquals("my work", read(target));
        assertEquals(1, dir.list().length);
    }
}
