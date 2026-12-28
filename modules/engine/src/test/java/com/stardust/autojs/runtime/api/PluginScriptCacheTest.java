package com.stardust.autojs.runtime.api;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class PluginScriptCacheTest {
    @Rule public final TemporaryFolder folder = new TemporaryFolder();

    private static final class Source implements PluginScriptCache.Assets {
        String[] files = {"index.js", "sub"};
        boolean fail;
        @Override public String[] list(String path) {
            if ("scripts".equals(path)) return files;
            if ("scripts/sub".equals(path)) return new String[]{"helper.js"};
            return new String[0];
        }
        @Override public InputStream open(String path) throws IOException {
            if (fail && path.endsWith("helper.js")) throw new IOException("failed");
            return new ByteArrayInputStream(path.getBytes(StandardCharsets.UTF_8));
        }
    }

    @Test public void revisionsAndLifetimesStaySeparate() throws Exception {
        Source source = new Source();
        PluginScriptCache a = new PluginScriptCache(folder.getRoot());
        PluginScriptCache b = new PluginScriptCache(folder.getRoot());
        File first = a.publish("pkg", "1", "scripts/", source);
        assertEquals(first, a.publish("pkg", "1", "scripts", source));
        File other = b.publish("pkg", "1", "scripts", source);
        source.files = new String[]{"index.js"};
        File second = a.publish("pkg", "2", "scripts", source);
        assertTrue(new File(first.getParentFile(), "sub/helper.js").isFile());
        assertFalse(new File(second.getParentFile(), "sub/helper.js").exists());
        a.clear();
        assertFalse(first.exists());
        assertFalse(second.exists());
        assertTrue(other.isFile());
        a.close();
        b.close();
        assertFalse(other.exists());
        try { a.publish("pkg", "1", "scripts", source); fail(); } catch (IOException expected) {}
    }

    @Test public void failedUpdateCannotPublishPartialOrReusePreviousEntry() throws Exception {
        Source source = new Source();
        try (PluginScriptCache cache = new PluginScriptCache(folder.getRoot())) {
            File main = cache.publish("pkg", "1", "scripts", source);
            source.fail = true;
            try { cache.publish("pkg", "2", "scripts", source); fail(); } catch (IOException expected) {}
            source.fail = false;
            source.files = new String[]{"sub"};
            try { cache.publish("pkg", "2", "scripts", source); fail(); } catch (IOException expected) {}
            source.files = new String[]{"../wrong"};
            try { cache.publish("pkg", "2", "scripts", source); fail(); } catch (IOException expected) {}
            assertTrue(main.isFile());
            assertEquals(1, main.getParentFile().getParentFile().list().length);
            source.files = new String[]{"index.js"};
            assertTrue(cache.publish("pkg", "2", "scripts", source).isFile());
        }
    }
}
