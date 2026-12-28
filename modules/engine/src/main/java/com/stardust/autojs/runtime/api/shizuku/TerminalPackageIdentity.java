package com.stardust.autojs.runtime.api.shizuku;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;

import java.io.File;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.HashSet;
import java.util.Set;

/** An installed-package snapshot for the terminal process. No Context or provider input. */
final class TerminalPackageIdentity {
    final String apk;
    private final int uid;
    private final long firstInstallTime;
    private final long version;
    private final Set<ByteBuffer> signers = new HashSet<>();

    static TerminalPackageIdentity current(int uid) {
        if (Build.VERSION.SDK_INT < 30 || android.os.Process.myUid() != InternalAdbPolicy.SHELL_UID
                || !InternalAdbPc.supported(InternalAdbPc.PACKAGE, uid)) return null;
        try {
            Object manager = Class.forName("android.app.AppGlobals").getMethod("getPackageManager").invoke(null);
            PackageInfo info = query(Class.forName("android.content.pm.IPackageManager"), manager);
            if (info == null || !InternalAdbPc.PACKAGE.equals(info.packageName) || info.signingInfo == null)
                return null;
            ApplicationInfo app = info.applicationInfo;
            if (app == null || !info.packageName.equals(app.packageName) || app.uid != uid || !app.enabled
                    || (app.flags & ApplicationInfo.FLAG_INSTALLED) == 0) return null;
            // The current APK's signers must match exactly. A certificate in the rotation
            // history alone must not grant an existing terminal session to a new signer.
            Signature[] signatures = info.signingInfo.getApkContentsSigners();
            if (signatures == null || signatures.length == 0) return null;
            byte[][] certificates = new byte[signatures.length][];
            for (int i = 0; i < signatures.length; i++) {
                if (signatures[i] == null) return null;
                certificates[i] = signatures[i].toByteArray();
            }
            TerminalPackageIdentity identity = new TerminalPackageIdentity(uid, app.sourceDir,
                    info.firstInstallTime, info.getLongVersionCode(), certificates);
            File base = new File(identity.apk);
            return base.isFile() && !base.canWrite() ? identity : null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    // Use the framework interface, not the implementation class of a private Binder proxy.
    static PackageInfo query(Class<?> api, Object manager) throws ReflectiveOperationException {
        final int flags = PackageManager.GET_SIGNING_CERTIFICATES;
        Method lookup;
        try {
            lookup = api.getMethod("getPackageInfo", String.class, long.class, int.class);
        } catch (NoSuchMethodException legacy) {
            lookup = api.getMethod("getPackageInfo", String.class, int.class, int.class);
            return (PackageInfo) lookup.invoke(manager, InternalAdbPc.PACKAGE, flags, 0);
        }
        return (PackageInfo) lookup.invoke(manager, InternalAdbPc.PACKAGE, (long) flags, 0);
    }

    TerminalPackageIdentity(int uid, String sourceDir, long firstInstallTime, long version, byte[][] certificates) {
        new InternalAdbPc(InternalAdbPc.PACKAGE, uid, sourceDir);
        if (firstInstallTime <= 0 || version < 0 || certificates == null || certificates.length == 0)
            throw new IllegalArgumentException("Incomplete package identity");
        for (byte[] cert : certificates) {
            if (cert == null || cert.length == 0 || !signers.add(ByteBuffer.wrap(cert.clone())))
                throw new IllegalArgumentException("Invalid signing certificate set");
        }
        this.uid = uid;
        this.apk = sourceDir;
        this.firstInstallTime = firstInstallTime;
        this.version = version;
    }

    boolean replacedBy(TerminalPackageIdentity next) {
        return next != null && !apk.equals(next.apk) && uid == next.uid
                && firstInstallTime == next.firstInstallTime && version <= next.version
                && signers.equals(next.signers);
    }
}
