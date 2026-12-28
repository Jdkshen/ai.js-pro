package com.jdkshen.aijspro.storage.file;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.io.IOException;
import static org.junit.Assert.*;

public class ScriptDirectoryTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test public void privateWorkspaceAndSamplesWorkWhenExternalRootCannotBeCreated() throws Exception {
        File blocked = new File(temporary.newFile("denied"), "scripts");
        File samples = temporary.newFolder("samples");
        File files = temporary.newFolder("files");
        File local = ScriptDirectory.privateRoot(files);
        assertFalse(local.exists());
        ScriptDirectory.ensureListDirectory(samples, blocked);
        assertFalse(blocked.exists());
        try { ScriptDirectory.ensureListDirectory(blocked, blocked); fail(); }
        catch (IOException expected) { assertTrue(expected.getMessage().contains("存储权限")); }
        assertEquals(new File(files, "scripts").getCanonicalFile(),
                ScriptDirectory.prepare(local.getPath(), blocked, samples));
        assertTrue(local.isDirectory());
        File child = new File(local, "deleted");
        try { ScriptDirectory.ensureListDirectory(child, local); fail(); }
        catch (IOException expected) { assertFalse(child.exists()); }
    }

    @Test public void restoringOnlySelectsTheExistingOriginalDirectory() throws Exception {
        File old = temporary.newFolder("shared");
        File samples = temporary.newFolder("samples").getCanonicalFile();
        File local = ScriptDirectory.privateRoot(temporary.newFolder("files"));
        ScriptDirectory.ensureListDirectory(local, local);
        File original = new File(old, "main.js");
        File copy = new File(local, "main.js");
        assertTrue(original.createNewFile());
        assertTrue(copy.createNewFile());
        assertEquals(old.getCanonicalFile(), ScriptDirectory.restoreRoot(old.getCanonicalPath(), local, samples));
        File missing = new File(old, "missing");
        for (String invalid : new String[]{null, "relative", local.getPath(), samples.getPath(),
                original.getCanonicalPath(), missing.getCanonicalPath(), new File(old, "../shared").getPath()}) {
            try { ScriptDirectory.restoreRoot(invalid, local, samples); fail("restored: " + invalid); }
            catch (IOException expected) { assertNotNull(expected.getMessage()); }
        }
        assertFalse(missing.exists());
        assertTrue(original.isFile());
        assertTrue(copy.isFile());
    }

    @Test public void absolutePathDoesNotGetExternalRootPrefixedAgain() throws Exception {
        File external = temporary.newFolder("external");
        File target = new File(temporary.getRoot(), "another/脚本 空格");
        assertEquals(target.getCanonicalFile(), ScriptDirectory.prepare(" " + target.getPath() + " ", external, null));
        assertTrue(target.isDirectory());
        assertEquals(target.getCanonicalFile(), ScriptDirectory.resolve(target.getPath(), external));
    }
    @Test public void oldRelativePreferenceStillResolvesUnderStorage() throws Exception {
        File external = temporary.newFolder("storage");
        assertEquals(new File(external, "脚本").getCanonicalFile(), ScriptDirectory.resolve("脚本", external));
        assertEquals(new File(external, "new").getCanonicalFile(), ScriptDirectory.prepare("old/../new", external, null));
        assertEquals(new File(external, "脚本").getCanonicalFile(), ScriptDirectory.resolvePreference("/脚本/", external, false));
        assertEquals(new File(external, "custom/nested").getCanonicalFile(), ScriptDirectory.resolvePreference("/custom/nested/", external, false));
        File absolute = new File(temporary.getRoot(), "outside").getCanonicalFile();
        assertEquals(absolute, ScriptDirectory.resolvePreference(absolute.getPath(), external, true));
    }
    @Test public void badInputsDoNotReplaceAFileOrMakeSamplesWritable() throws Exception {
        File external = temporary.newFolder("storage");
        File samples = temporary.newFolder("samples");
        File file = temporary.newFile("existing.js");
        for (String input : new String[]{"", " ", "content://documents/123", "x\0y", file.getPath(), new File(samples, "nested").getPath()}) {
            try { ScriptDirectory.prepare(input, external, samples); fail("Accepted: " + input); }
            catch (IOException expected) { assertNotNull(expected.getMessage()); }
        }
        assertTrue(file.isFile());
        assertFalse(new File(samples, "nested").exists());
    }

    @Test public void chooserListsFoldersOnlyAndCreatesOnlyOnExplicitRequest() throws Exception {
        File storage = temporary.newFolder("phone").getCanonicalFile();
        File scripts = temporary.newFolder("phone", "脚本");
        File samples = temporary.newFolder("phone", "samples");
        temporary.newFolder("phone", ".hidden");
        temporary.newFile("phone/main.js");
        ScriptDirectory.Listing list = ScriptDirectory.browse("", storage, scripts, samples, false, null, 5);
        assertEquals(storage, list.base);
        assertEquals(storage, list.directory);
        assertEquals(java.util.Collections.singletonList("脚本"), list.folders);
        assertTrue(ScriptDirectory.browse("", storage, scripts, samples, true, null, 1).truncated);
        ScriptDirectory.Listing created = ScriptDirectory.browse("脚本", storage, scripts, samples,
                false, "新目录", 5);
        assertEquals(new File(scripts, "新目录").getCanonicalFile(), created.directory);
        assertTrue(created.directory.isDirectory());
    }

    @Test public void pickerRespectsConfiguredRootsAndNeverCreatesUnrequestedPaths() throws Exception {
        File storage = temporary.newFolder("storage");
        File scripts = temporary.newFolder("custom");
        File samples = temporary.newFolder("storage", "samples");
        File sibling = temporary.newFolder("custom-other");
        assertEquals(scripts.getCanonicalFile(), ScriptDirectory.browse(scripts.getPath(),
                storage, scripts, samples, false, null, 5).base);
        for (String path : new String[]{"not-there", "../custom-other", sibling.getPath(), samples.getPath()}) {
            assertThrows(IOException.class, () -> ScriptDirectory.browse(path, storage, scripts,
                    samples, false, null, 5));
        }
        for (String name : new String[]{"..", "../new", "a/b", "a\\b", ""}) {
            assertThrows(IOException.class, () -> ScriptDirectory.browse("", storage, scripts,
                    samples, false, name, 5));
        }
        assertFalse(new File(storage, "not-there").exists());
        assertFalse(new File(temporary.getRoot(), "new").exists());
    }
}
