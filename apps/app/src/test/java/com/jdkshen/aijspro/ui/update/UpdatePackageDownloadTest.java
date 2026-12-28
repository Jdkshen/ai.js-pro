package com.jdkshen.aijspro.ui.update;

import com.jdkshen.aijspro.network.entity.VersionInfo;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;

import static org.junit.Assert.*;

public class UpdatePackageDownloadTest {
    private static final String HASH =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    @Rule public final TemporaryFolder cache = new TemporaryFolder();

    @Test public void resumeIdentitySurvivesRouteChangeButCannotMixTwoPackages() throws Exception {
        VersionInfo info = new VersionInfo();
        info.versionCode = 1876;
        info.downloadSize = 111614289L;
        info.downloadDigest = "sha256:" + HASH;
        info.downloadUrl = "https://mirror/app.apk";
        assertTrue(UpdatePackageDownload.resumable(info));
        File original = UpdatePackageDownload.pending(cache.getRoot(), info);
        info.downloadDigest = HASH;
        info.downloadUrl = "https://direct/app.apk";
        assertEquals(original, UpdatePackageDownload.pending(cache.getRoot(), info));
        info.downloadSize++;
        assertNotEquals(original, UpdatePackageDownload.pending(cache.getRoot(), info));
        info.downloadSize--;
        info.downloadDigest = "a" + HASH.substring(1);
        assertNotEquals(original, UpdatePackageDownload.pending(cache.getRoot(), info));
    }

    @Test public void oldOrInvalidManifestsNeverSelectTheCheckpointPath() {
        VersionInfo info = new VersionInfo();
        info.downloadDigest = HASH;
        assertFalse(UpdatePackageDownload.resumable(info));
        info.downloadSize = 111614289L;
        info.downloadDigest = null;
        assertFalse(UpdatePackageDownload.resumable(info));
        info.downloadDigest = "sha256:bad";
        assertFalse(UpdatePackageDownload.resumable(info));
    }
}
