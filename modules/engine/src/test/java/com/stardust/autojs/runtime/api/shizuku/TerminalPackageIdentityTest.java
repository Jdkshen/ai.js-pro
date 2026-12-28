package com.stardust.autojs.runtime.api.shizuku;

import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import org.junit.Test;

import static org.junit.Assert.*;

public class TerminalPackageIdentityTest {
    private static final int UID = 10123;
    private static final String OLD = "/data/app/com.jdkshen.aijspro-a/base.apk";
    private static final String NEW = "/data/app/~~xy==/com.jdkshen.aijspro-b/base.apk";
    private static final long INSTALL = 1712200000123L;
    private static final long VERSION = (1L << 32) + 17;

    private static TerminalPackageIdentity installed(String apk, long version, byte[]... signers) {
        return new TerminalPackageIdentity(UID, apk, INSTALL, version, signers);
    }

    @Test public void allowsSameVersionReplacementAndUpgradeButNotUnchangedPathOrDowngrade() {
        byte[] a = {1, 2};
        TerminalPackageIdentity old = installed(OLD, VERSION, a);
        assertEquals(OLD, old.apk);
        assertTrue(old.replacedBy(installed(NEW, VERSION, a)));
        assertTrue(old.replacedBy(installed(NEW, VERSION + 1, a)));
        assertFalse(old.replacedBy(installed(NEW, Integer.MAX_VALUE, a)));
        assertFalse(old.replacedBy(installed(OLD, VERSION + 1, a)));
        assertFalse(old.replacedBy(null));
    }

    @Test public void reinstallOrAnotherUidIsRejectedEvenWithSameCertificate() {
        byte[][] signers = {{1, 2}};
        TerminalPackageIdentity old = installed(OLD, VERSION, signers);
        assertFalse(old.replacedBy(new TerminalPackageIdentity(UID, NEW, INSTALL + 1, VERSION, signers)));
        assertFalse(old.replacedBy(new TerminalPackageIdentity(UID + 1, NEW, INSTALL, VERSION, signers)));
    }

    @Test public void certificateSetUsesAnImmutableSnapshotAndIgnoresOrderOnly() {
        byte[] a = {1, 2}, b = {3, 4}, c = {5, 6};
        TerminalPackageIdentity old = installed(OLD, VERSION, a, b);
        a[0] = 9;
        assertTrue(old.replacedBy(installed(NEW, VERSION, b, new byte[]{1, 2})));
        assertFalse(old.replacedBy(installed(NEW, VERSION, b, a)));
        assertFalse(old.replacedBy(installed(NEW, VERSION, b)));
        assertFalse(old.replacedBy(installed(NEW, VERSION, b, c)));
        assertFalse(old.replacedBy(installed(NEW, VERSION, new byte[]{1, 2}, b, c)));
    }

    @Test public void malformedIdentityCannotBeUsedAsAnUpgrade() {
        byte[][] signers = {{1}};
        reject(110123, NEW, INSTALL, VERSION, signers);
        reject(UID, "/sdcard/base.apk", INSTALL, VERSION, signers);
        reject(UID, NEW.replace("aijspro", "other"), INSTALL, VERSION, signers);
        reject(UID, NEW, 0, VERSION, signers);
        reject(UID, NEW, INSTALL, -1, signers);
        reject(UID, NEW, INSTALL, VERSION, null);
        reject(UID, NEW, INSTALL, VERSION, new byte[0][]);
        reject(UID, NEW, INSTALL, VERSION, new byte[][]{null});
        reject(UID, NEW, INSTALL, VERSION, new byte[][]{{}});
        reject(UID, NEW, INSTALL, VERSION, new byte[][]{{1}, {1}});
    }

    private static void reject(int uid, String path, long firstInstall, long version, byte[][] signers) {
        try {
            new TerminalPackageIdentity(uid, path, firstInstall, version, signers);
            fail("accepted malformed identity");
        } catch (IllegalArgumentException expected) { }
    }

    public static class Legacy {
        int calls;
        public PackageInfo getPackageInfo(String name, int flags, int user) {
            assertEquals(InternalAdbPc.PACKAGE, name);
            assertEquals(PackageManager.GET_SIGNING_CERTIFICATES, flags);
            assertEquals(0, user);
            calls++;
            return null;
        }
    }

    public static class Modern {
        int calls;
        public PackageInfo getPackageInfo(String name, long flags, int user) {
            assertEquals(InternalAdbPc.PACKAGE, name);
            assertEquals((long) PackageManager.GET_SIGNING_CERTIFICATES, flags);
            assertEquals(0, user);
            calls++;
            return null;
        }
    }

    @Test public void frameworkQueryUsesOwnerUserAndCurrentSignersWithBothFlagWidths() throws Exception {
        Legacy legacy = new Legacy();
        Modern modern = new Modern();
        assertNull(TerminalPackageIdentity.query(Legacy.class, legacy));
        assertNull(TerminalPackageIdentity.query(Modern.class, modern));
        assertEquals(1, legacy.calls);
        assertEquals(1, modern.calls);
    }
}
