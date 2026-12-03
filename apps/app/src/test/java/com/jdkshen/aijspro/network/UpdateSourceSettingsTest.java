package com.jdkshen.aijspro.network;

import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import com.stardust.autojs.core.pref.CrossProcessPrefs;
import com.stardust.autojs.core.pref.FileCrossProcessPrefsStore;
import static org.junit.Assert.*;

public class UpdateSourceSettingsTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    @Test public void customAppManifestKeepsSiblingComponentDirectory() {
        assertEquals("http://192.168.10.7:8080/components/components.json",
                UpdateSourceSettings.fileCatalogUrlFrom("http://192.168.10.7:8080/update.json"));
    }
    @Test public void customSubdirectoryAndExplicitComponentCatalogArePreserved() {
        assertEquals("https://updates.example/project/components/components.json",
                UpdateSourceSettings.fileCatalogUrlFrom("https://updates.example/project/update.json"));
        assertEquals("https://updates.example/project/components/components.json",
                UpdateSourceSettings.fileCatalogUrlFrom("https://updates.example/project/components/components.json"));
    }
    @Test public void emptyOrDefaultAppSourceDoesNotReplacePublicComponentSource() {
        assertEquals("", UpdateSourceSettings.fileCatalogUrlFrom(" "));
        assertEquals("", UpdateSourceSettings.fileCatalogUrlFrom(GitHubUpdateProxy.UPDATE_SOURCE));
        assertEquals("", UpdateSourceSettings.fileCatalogUrlFrom(
                "https://github.com/Jdkshen/ai.js-pro/releases/latest/download/update.json"));
    }

    @Test public void staleLegacyReseedCannotReplaceDedicatedSharedSource() {
        CrossProcessPrefs main = new CrossProcessPrefs(new FileCrossProcessPrefsStore(temporary.getRoot(), 5000L, 5L), "source");
        CrossProcessPrefs script = new CrossProcessPrefs(new FileCrossProcessPrefsStore(temporary.getRoot(), 5000L, 5L), "source");
        main.put(UpdateSourceSettings.SHARED_SOURCE_KEY, "http://new/update.json");
        // Model the old process replaying its cached XML keys after detecting a file change.
        script.put("key_update_source_url", "http://stale/update.json");
        assertEquals("http://new/update.json", UpdateSourceSettings.readShared(script, "legacy"));
        main.put(UpdateSourceSettings.SHARED_SOURCE_KEY, "http://changed/update.json");
        assertEquals("http://changed/update.json", UpdateSourceSettings.readShared(script, "legacy"));
    }

    @Test public void clearingCustomSourceDoesNotReviveCachedXmlAddress() {
        CrossProcessPrefs prefs = new CrossProcessPrefs(new FileCrossProcessPrefsStore(temporary.getRoot(), 5000L, 5L), "source");
        UpdateSourceSettings.writeShared(prefs, "");
        prefs.put("key_update_source_url", "http://stale/update.json");
        assertEquals("", UpdateSourceSettings.readShared(prefs, "http://legacy/update.json"));
    }
}
