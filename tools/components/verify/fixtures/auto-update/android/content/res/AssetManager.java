package android.content.res;

import java.io.FileNotFoundException;
import java.io.InputStream;

/** This host has no bundled component manifest, exactly like a normal downloader-only installation. */
public class AssetManager {
    public InputStream open(String asset) throws FileNotFoundException { throw new FileNotFoundException(asset); }
}
