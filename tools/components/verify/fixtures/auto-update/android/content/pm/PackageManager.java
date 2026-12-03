package android.content.pm;

/** JVM-only package version; never discovers or installs a component APK. */
public class PackageManager {
    public PackageInfo getPackageInfo(String name, int flags) { return new PackageInfo(); }
}
