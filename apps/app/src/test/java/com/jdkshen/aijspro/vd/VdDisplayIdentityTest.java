package com.jdkshen.aijspro.vd;

import android.content.Context;
import com.stardust.autojs.runtime.api.shizuku.ShellIdleGate;
import android.content.ContextWrapper;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.IBinder;

import org.junit.Test;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/** Service identity tests use the same no-device SDK stubs as VdVirtualDisplayServiceTest. */
public class VdDisplayIdentityTest {
    @Test public void shellPrefersThePackageRegisteredForItsActualUid() {
        assertEquals("com.android.shell", VdDisplayIdentity.shellPackage(
                new String[] {"vendor.shell", "com.android.shell"}));
        assertEquals("vendor.shell", VdDisplayIdentity.shellPackage(new String[] {"vendor.shell"}));
        assertEquals("com.android.shell", VdDisplayIdentity.shellPackage(null));
    }

    private static Context owned(final String name, final int uid) {
        return new ContextWrapper(null) {
            @Override public String getPackageName() { return name; }
            @Override public ApplicationInfo getApplicationInfo() {
                ApplicationInfo info = new ApplicationInfo();
                info.packageName = name;
                info.uid = uid;
                return info;
            }
        };
    }

    private static Context host(final int packageUid) {
        return new ContextWrapper(null) {
            @Override public String getPackageName() { return "com.jdkshen.aijspro"; }
            @Override public ApplicationInfo getApplicationInfo() {
                return owned(getPackageName(), 10351).getApplicationInfo();
            }
            @Override public PackageManager getPackageManager() {
                throw new SecurityException("no package enumeration");
            }
            @Override public Context createPackageContext(String name, int flags) {
                assertEquals("com.android.shell", name);
                assertEquals(0, flags);
                return owned(name, packageUid);
            }
        };
    }

    @Test public void publicDisplayApiReceivesNewContextOnlyForShell() {
        Context base = host(2000);
        Context shell = VdVirtualDisplayService.displayContext(base, 2000);
        assertNotSame(base, shell);
        assertEquals("com.android.shell", shell.getPackageName());
        assertSame(base, VdVirtualDisplayService.displayContext(base, 0));
        assertSame(base, VdVirtualDisplayService.displayContext(base, 10351));
        assertThrows(SecurityException.class, () -> VdVirtualDisplayService.displayContext(base, 10352));
        assertThrows(IllegalStateException.class, () -> VdVirtualDisplayService.displayContext(null, 2000));
        assertThrows(SecurityException.class, () -> VdVirtualDisplayService.displayContext(host(10351), 2000));
    }

    @Test public void sharedUidCanUseAnotherVerifiedOwnerIfDefaultContextIsStale() {
        Context base = new ContextWrapper(null) {
            @Override public Context createPackageContext(String name, int flags)
                    throws PackageManager.NameNotFoundException {
                assertEquals(0, flags);
                if ("missing.owner".equals(name)) throw new PackageManager.NameNotFoundException(name);
                return owned(name, "vendor.shell".equals(name) ? 2000 : 10351);
            }
        };
        Context actual = VdDisplayIdentity.resolveOwner(base, 2000,
                new String[]{"missing.owner", "com.android.shell", "vendor.shell"});
        assertEquals("vendor.shell", actual.getPackageName());
        assertThrows(SecurityException.class, () -> VdDisplayIdentity.resolveOwner(base, 2000,
                new String[]{"com.android.shell", "missing.owner"}));
    }

    @Test public void serviceMayRetryOneIndependentContextForTheSamePackage() {
        Context original = owned("com.android.shell", 2000);
        Context fresh = owned("com.android.shell", 2000);
        SecurityException denied = new SecurityException("packageName must match the calling uid");
        AtomicInteger calls = new AtomicInteger();
        assertSame(fresh, VdDisplayIdentity.createForOwner(original, 2000, owner -> {
            calls.incrementAndGet();
            if (owner == original) throw denied;
            return owner;
        }, owner -> fresh));
        assertEquals(2, calls.get());
        for (Context wrong : new Context[]{owned("vendor.shell", 2000), owned("com.android.shell", 10351)}) {
            assertThrows(SecurityException.class, () ->
                    VdDisplayIdentity.createForOwner(original, 2000, owner -> {
                        assertSame(original, owner);
                        throw denied;
                    }, owner -> wrong));
        }
        assertSame(denied, assertThrows(SecurityException.class, () ->
                VdDisplayIdentity.createForOwner(original, 2000, owner -> { throw denied; }, owner -> null)));
    }

    @Test public void standaloneOwnerNeverUsedForRootOrOtherFailures() {
        Context base = owned("android", 1000);
        SecurityException mismatch = new SecurityException("packageName must match the owner uid");
        SecurityException permission = new SecurityException("ADD_TRUSTED_DISPLAY denied");
        for (int uid : new int[]{0, 10351}) {
            assertSame(mismatch, assertThrows(SecurityException.class, () ->
                    VdDisplayIdentity.createForOwner(base, uid, owner -> { throw mismatch; },
                            owner -> { throw new AssertionError(); })));
        }
        assertSame(permission, assertThrows(SecurityException.class, () ->
                VdDisplayIdentity.createForOwner(owned("com.android.shell", 2000), 2000,
                        owner -> { throw permission; }, owner -> { throw new AssertionError(); })));
    }

    @Test public void identityFailureNeverRetriesByDroppingFocusOrTrustFlags() {
        for (String role : new String[]{"calling", "owner"}) {
            AtomicInteger calls = new AtomicInteger();
            SecurityException mismatch = new SecurityException("packageName must match the " + role + " uid");
            assertSame(mismatch, assertThrows(SecurityException.class,
                    () -> VdDisplayPolicy.create(3, 8, 48, flags -> {
                        calls.incrementAndGet();
                        throw mismatch;
                    })));
            assertEquals(1, calls.get());
            assertEquals("ERR VD_PACKAGE_UID_MISMATCH uid=2000 " + mismatch,
                    VdDisplayIdentity.mismatchError(2000, mismatch));
        }
        assertFalse(VdDisplayIdentity.mismatch(new SecurityException("ADD_TRUSTED_DISPLAY denied")));
    }

    @Test public void internalFactoryRequiresBothShellProcessAndAppUid() {
        VdDisplayIdentity.requireBroker(2000, 10351);
        assertThrows(SecurityException.class, () -> VdDisplayIdentity.requireBroker(2000, 9999));
        assertThrows(SecurityException.class, () -> VdDisplayIdentity.requireBroker(10351, 10351));
        assertThrows(SecurityException.class, () -> VdDisplayIdentity.requireBroker(0, 10351));
        assertThrows(SecurityException.class, () -> VdVirtualDisplayService.forInternalAdb(10351));
    }

    @Test public void everyInternalScreenRestrictsBinderCallerAndHasNoHttpListener() throws Exception {
        Constructor<VdVirtualDisplayService> ctor = VdVirtualDisplayService.class
                .getDeclaredConstructor(Context.class, Bundle.class, int.class, ShellIdleGate.class);
        ctor.setAccessible(true);
        ShellIdleGate gate = new ShellIdleGate();
        VdVirtualDisplayService root = ctor.newInstance(null, new Bundle(), 10351, gate);
        Field usage = VdVirtualDisplayService.class.getDeclaredField("usage");
        usage.setAccessible(true);
        Field port = VdVirtualDisplayService.class.getDeclaredField("port");
        port.setAccessible(true);
        for (int slot = 1; slot <= IVdVirtualDisplay.MAX_SCREENS; slot++) {
            VdVirtualDisplayService screen = (VdVirtualDisplayService) root.screen(slot);
            assertSame(gate, usage.get(screen));
            assertEquals(-1, port.getInt(screen));
            assertThrows(SecurityException.class,
                    () -> screen.onTransact(IBinder.FIRST_CALL_TRANSACTION, null, null, 0));
        }
        root.destroy();
    }
}
