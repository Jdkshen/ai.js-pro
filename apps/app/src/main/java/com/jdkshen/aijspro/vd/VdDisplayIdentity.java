package com.jdkshen.aijspro.vd;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;

import java.util.LinkedHashSet;
import java.util.function.Function;

/** Keep the UID that owns a virtual display separate from the app allowed to control it. */
final class VdDisplayIdentity {
    static final int SHELL_UID = 2000;
    private static final String SHELL_PACKAGE = "com.android.shell";

    private VdDisplayIdentity() {}

    static void requireBroker(int serviceUid, int appUid) {
        if (serviceUid != SHELL_UID || appUid < 10_000) {
            throw new SecurityException("内置 ADB 虚拟屏需要已授权的 shell 服务和应用 UID");
        }
    }

    static String shellPackage(String[] owners) {
        // Some builds return multiple packages for the shell UID. Prefer the platform
        // name, or use a name explicitly returned by PackageManager for this UID.
        String first = null;
        if (owners != null) {
            for (String owner : owners) {
                if (SHELL_PACKAGE.equals(owner)) return owner;
                if (first == null && owner != null && !owner.isEmpty()) first = owner;
            }
        }
        // If enumeration was unavailable the context's ApplicationInfo.uid still has
        // to match before this name can be used.
        return first == null ? SHELL_PACKAGE : first;
    }

    static Context verifiedOwner(Context owner, String expected, int uid) {
        ApplicationInfo info = owner == null ? null : owner.getApplicationInfo();
        if (info == null || info.uid != uid || !expected.equals(owner.getPackageName())
                || (info.packageName != null && !expected.equals(info.packageName))) {
            throw new SecurityException("packageName must match the calling uid: package="
                    + expected + " packageUid=" + (info == null ? "unknown" : info.uid));
        }
        return owner;
    }

    static Context resolveOwner(Context base, int uid, String[] packages) {
        // A shared UID can have several packages, and some vendor builds list
        // disabled or uninstalled packages. Check the actual package before use.
        LinkedHashSet<String> candidates = new LinkedHashSet<>();
        if (uid == SHELL_UID) candidates.add(shellPackage(packages));
        if (packages != null) {
            for (String name : packages) {
                if (name != null && !name.isEmpty()) candidates.add(name);
            }
        }
        if (candidates.isEmpty()) return verifiedOwner(base, base.getPackageName(), uid);
        Exception last = null;
        for (String name : candidates) {
            try {
                // No package code is loaded. The client app's UID is never a candidate.
                return verifiedOwner(base.createPackageContext(name, 0), name, uid);
            } catch (PackageManager.NameNotFoundException | SecurityException unavailable) {
                last = unavailable;
            }
        }
        throw new SecurityException("packageName must match the calling uid: " + last, last);
    }

    static <T> T createForOwner(Context owner, int uid, Function<Context, T> create,
            Function<Context, Context> independentContext) {
        try {
            return create.apply(owner);
        } catch (SecurityException denied) {
            // Retry only the explicit identity error, with exactly the same owner
            // and permissions. A root service cannot assume the shell identity.
            if (uid != SHELL_UID || !mismatch(denied)) throw denied;
            Context independent = independentContext.apply(owner);
            if (independent == null || independent == owner) throw denied;
            return create.apply(verifiedOwner(independent, owner.getPackageName(), uid));
        }
    }

    static boolean mismatch(Throwable error) {
        if (!(error instanceof SecurityException) || error.getMessage() == null) return false;
        String detail = error.getMessage().toLowerCase(java.util.Locale.ROOT);
        return detail.contains("packagename must match the calling uid")
                || detail.contains("packagename must match the owner uid");
    }

    static String mismatchError(int uid, Throwable error) {
        return "ERR VD_PACKAGE_UID_MISMATCH uid=" + uid + " " + error;
    }
}
