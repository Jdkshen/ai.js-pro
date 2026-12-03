package com.jdkshen.aijspro.flutterpoc;

import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.nio.file.Files;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import static org.junit.Assert.assertEquals;

public class ComponentsBridgeComponentIdsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    @Test public void mergedDiscoveryNeverTurnsInternalDirectoriesIntoComponentCards() {
        TreeSet<String> merged = new TreeSet<>(Arrays.asList(
                "ocr", "apkbuilder", "xiangqi", ".data", ".tmp-install", ".trash-old", ".provision-state"));
        assertEquals(Arrays.asList("apkbuilder", "ocr", "xiangqi"), ComponentsBridge.visibleComponentIds(merged));
    }

    @Test public void keepsThirdPartyIdsAndVisibleBrokenEntriesForDiagnosis() {
        List<String> ids = Arrays.asList("vendor.feature-2_test", "ThirdParty", "bad component name", ".data");
        assertEquals(Arrays.asList("vendor.feature-2_test", "ThirdParty", "bad component name"),
                ComponentsBridge.visibleComponentIds(ids));
    }

    @Test public void hidesOnlyCompletedDeletionShellsAndRetainsRecommendedDownloadCards() throws Exception {
        File root = temporary.newFolder("components");
        for (String id : Arrays.asList("own", "ocr", "broken")) {
            File dir = new File(root, id);
            dir.mkdir();
            Files.write(new File(dir, ".removed-by-manager").toPath(), id.getBytes(StandardCharsets.UTF_8));
            Files.write(new File(dir, ".auto-status.json").toPath(),
                    "{\"state\":\"idle\",\"installed\":false}".getBytes(StandardCharsets.UTF_8));
        }
        File broken = new File(root, "broken/partial-version");
        broken.mkdir();
        assertEquals(Arrays.asList("ocr", "broken"),
                ComponentsBridge.visibleComponentIds(Arrays.asList("own", "ocr", "broken"), root));
    }
}
