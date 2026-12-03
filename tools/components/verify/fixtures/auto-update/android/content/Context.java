package android.content;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import java.io.File;

/** JVM-only Android boundary. Never packaged in engine/app; production classes compile against android.jar. */
public class Context {
    private final File files;
    public Context(File files) { this.files = files; files.mkdirs(); }
    public Context getApplicationContext() { return this; }
    public File getFilesDir() { return files; }
    public File getCacheDir() { File cache = new File(files.getParentFile(), "cache"); cache.mkdirs(); return cache; }
    public String getPackageName() { return "fixture.component.update"; }
    public PackageManager getPackageManager() { return new PackageManager(); }
    public ApplicationInfo getApplicationInfo() {
        ApplicationInfo info = new ApplicationInfo(); info.sourceDir = new File(files, "fixture.apk").getPath(); return info;
    }
    public AssetManager getAssets() { return new AssetManager(); }
}
