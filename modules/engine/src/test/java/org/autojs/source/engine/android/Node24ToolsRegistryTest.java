package org.autojs.source.engine.android;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

public class Node24ToolsRegistryTest {
    @Test
    public void normalizesConfiguredMirrorsAndLegacyHostnames() {
        assertEquals("", Node24Tools.normalizeNpmRegistry(null));
        assertEquals("", Node24Tools.normalizeNpmRegistry("  "));
        assertEquals("https://registry.example/", Node24Tools.normalizeNpmRegistry(" registry.example "));
        assertEquals("https://registry.example:8443/npm/",
                Node24Tools.normalizeNpmRegistry("registry.example:8443/npm"));
        assertEquals("http://127.0.0.1:8080/npm/",
                Node24Tools.normalizeNpmRegistry("http://127.0.0.1:8080/npm/"));
    }

    @Test
    public void rejectsUnsupportedOrAmbiguousSources() {
        for (String value : new String[] {
                "file:///tmp/npm", "ftp://registry.example", "https:///missing-host",
                "https://registry.example:", "https://registry.example:65536", "https://registry.example:0",
                "https://user:secret@registry.example", "https://registry.example/?query",
                "registry.example/npm#fragment", "https://registry.example/invalid path"
        }) {
            try {
                Node24Tools.normalizeNpmRegistry(value);
                fail("Invalid registry accepted: " + value);
            } catch (IllegalArgumentException expected) {
                // Keep invalid legacy preferences out of the npm environment.
            }
        }
    }
}
