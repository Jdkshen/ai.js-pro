package com.jdkshen.aijspro.flutterpoc;

import java.io.File;
import java.io.FileOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.json.JSONArray;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class ProducedApkAbisTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private File archive(String... names) throws Exception {
        File file = temporary.newFile();
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(file))) {
            for (String name : names) {
                zip.putNextEntry(new ZipEntry(name));
                if (!name.endsWith("/")) zip.write(1);
                zip.closeEntry();
            }
        }
        return file;
    }
    @Test public void missingRequestedAbiAndAssetLibrariesAreNotReportedAsProduced() throws Exception {
        JSONArray result = PocPackaging.producedAbis(archive("lib/arm64-v8a/a.so",
                "lib/arm64-v8a/b.so", "lib/armeabi-v7a/", "lib/armeabi-v7a/readme.txt",
                "assets/source-engine-upgrade/armeabi-v7a/c.so"));
        assertEquals(1, result.length());
        assertEquals("arm64-v8a", result.getString(0));
    }
    @Test public void multipleAndLibraryFreeArtifactsUseTheirActualEntries() throws Exception {
        assertEquals(2, PocPackaging.producedAbis(archive("lib/arm64-v8a/a.so", "lib/armeabi-v7a/a.so")).length());
        assertEquals(0, PocPackaging.producedAbis(archive("classes.dex", "assets/main.js")).length());
    }
}
