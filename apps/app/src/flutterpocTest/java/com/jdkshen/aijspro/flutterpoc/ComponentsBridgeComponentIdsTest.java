package com.jdkshen.aijspro.flutterpoc;

import org.json.JSONArray;
import org.json.JSONObject;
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
import static org.junit.Assert.assertFalse;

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

    @Test public void compactRepliesOmitOnlyTheDuplicateArray() throws Exception {
        for (String alias : Arrays.asList("components", "states")) {
            JSONArray items = new JSONArray().put(new JSONObject().put("id", "ocr"));
            JSONObject legacy = new JSONObject();
            ComponentsBridge.putItems(legacy, items, alias, new JSONObject());
            assertEquals(items.toString(), legacy.getJSONArray("items").toString());
            assertEquals(items.toString(), legacy.getJSONArray(alias).toString());

            JSONObject compact = new JSONObject();
            ComponentsBridge.putItems(compact, items, alias, new JSONObject().put("compact", true));
            assertEquals(items.toString(), compact.getJSONArray("items").toString());
            assertFalse(compact.has(alias));
        }
    }

    @Test public void totalsReuseActiveMeasurementOnlyWithinOneInventory() throws Exception {
        File root = temporary.newFolder("component");
        File active = temporary.newFolder("component", "v2");
        File old = temporary.newFolder("component", "v1");
        File nested = temporary.newFolder("component", "v2", "assets");
        File payload = new File(nested, "model");
        Files.write(payload.toPath(), new byte[11]);
        Files.write(new File(old, "model").toPath(), new byte[7]);
        Files.write(new File(root, "active").toPath(), new byte[2]);

        long measured = ComponentsBridge.dirBytes(active, null, 0L);
        assertEquals(11L, measured);
        // 后续文件变化不应使同一清单中的总大小与已测的 active 大小不一致。
        Files.write(payload.toPath(), new byte[13]);
        assertEquals(20L, ComponentsBridge.dirBytes(root, active, measured));
        assertEquals(22L, ComponentsBridge.dirBytes(root, null, 0L));
    }
}
