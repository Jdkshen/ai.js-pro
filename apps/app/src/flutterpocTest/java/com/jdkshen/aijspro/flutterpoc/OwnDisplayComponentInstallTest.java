package com.jdkshen.aijspro.flutterpoc;

import com.stardust.autojs.components.ComponentBundledInstaller;
import com.stardust.autojs.components.ComponentDescriptor;
import com.stardust.autojs.components.ComponentException;
import com.stardust.autojs.components.ComponentStore;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

/** Exercise bundleOwnDisplay's generated assets with the same offline installer used by the host. */
public final class OwnDisplayComponentInstallTest {
    private static final String ID = "own-display";
    private static final String MANIFEST = ComponentBundledInstaller.MANIFEST_ASSET;
    private static final String ZIP = "aijs-components/own-display.zip";

    @Rule public final TemporaryFolder temp = new TemporaryFolder();
    private File assets, root, cache;

    @Before public void setUp() throws IOException {
        String relative = "build/generated/ownDisplay/assets";
        assets = new File(relative);
        if (!new File(assets, MANIFEST).isFile()) assets = new File("apps/app", relative);
        assertTrue("Missing bundleOwnDisplay manifest in " + assets, new File(assets, MANIFEST).isFile());
        assertTrue("Missing own-display archive in " + assets, new File(assets, ZIP).isFile());
        root = temp.newFolder("components");
        cache = temp.newFolder("cache");
    }

    @Test public void restoresGeneratedDexOnceAndReusesItAcrossInstallerInstances() throws IOException {
        List<String> opened = new ArrayList<>();
        ComponentBundledInstaller.Source source = asset -> {
            opened.add(asset);
            return new FileInputStream(new File(assets, asset));
        };
        ComponentBundledInstaller.Core core = new ComponentBundledInstaller.Core(root, cache, source, "arm64-v8a");
        ComponentDescriptor first = core.ensureDeclared(ID);
        assertNotNull(first);
        assertEquals(ID, first.id());
        assertEquals("1.0.0", first.version());
        assertEquals(1, first.metadata().versionCode());
        assertEquals(1857, first.metadata().minAppVersion());
        assertEquals("source=bundled-apk", first.readySource());
        assertEquals("com.jdkshen.aijspro.owndisplay.component.OwnDisplayComponent", first.manifest().entryClass);
        assertEquals("loadDefault", first.manifest().entryMethod);
        assertEquals("ping", first.manifest().pingMethod);
        assertFalse(first.manifest().hasNative());
        byte[] dex = Files.readAllBytes(first.dexFile().toPath());
        assertEquals("dex\n", new String(dex, 0, 4, StandardCharsets.US_ASCII));
        assertEquals(first.versionDir(), ComponentStore.requireActive(root, ID).versionDir());

        assertEquals(first.versionDir(), core.ensureDeclared(ID).versionDir());
        assertNull(core.ensureDeclared("undeclared-component"));
        assertEquals(Arrays.asList(MANIFEST, ZIP), opened);
        ComponentBundledInstaller.Core restarted = new ComponentBundledInstaller.Core(root, cache, source, "arm64-v8a");
        assertEquals(first.versionDir(), restarted.ensureDeclared(ID).versionDir());
        assertEquals(Arrays.asList(MANIFEST, ZIP, MANIFEST), opened);
        assertEquals(1, ComponentStore.installedVersions(root, ID).size());
        assertArrayEquals(new String[0], cache.list());
    }

    @Test public void rejectsInMemoryTamperingWithoutPublishingAndCanRetryFromOriginalAssets() throws IOException {
        byte[] altered = Files.readAllBytes(new File(assets, ZIP).toPath());
        altered[altered.length / 2] ^= 1;
        ComponentBundledInstaller.Core corrupted = new ComponentBundledInstaller.Core(root, cache,
                asset -> ZIP.equals(asset) ? new ByteArrayInputStream(altered) : new FileInputStream(new File(assets, asset)),
                "arm64-v8a");
        ComponentException failure = assertThrows(ComponentException.class, () -> corrupted.ensureDeclared(ID));
        assertEquals("BUNDLED_SHA_MISMATCH", failure.code);
        assertTrue(ComponentStore.installedVersions(root, ID).isEmpty());
        assertArrayEquals(new String[0], cache.list());

        ComponentBundledInstaller.Core clean = new ComponentBundledInstaller.Core(root, cache,
                asset -> new FileInputStream(new File(assets, asset)), "arm64-v8a");
        assertNotNull(clean.ensureDeclared(ID));
        assertTrue(ComponentStore.requireActive(root, ID).dexFile().isFile());
    }
}
