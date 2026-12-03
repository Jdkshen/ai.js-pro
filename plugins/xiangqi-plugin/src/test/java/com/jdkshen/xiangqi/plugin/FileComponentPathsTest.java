package com.jdkshen.xiangqi.plugin;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import static org.junit.Assert.*;

public class FileComponentPathsTest {
    @Rule public TemporaryFolder files = new TemporaryFolder();

    public static class FileContext {
        final File root;
        final File assets;
        FileContext(File root,File assets) { this.root=root;this.assets=assets; }
        public File getComponentDir() { return root; }
        public File getComponentAssetsDir() { return assets; }
        public String getComponentManifestJson() { return "{\"version\":\"1.2.0\",\"versionCode\":8}"; }
    }

    @Test public void readsVersionAndAssetsWithoutAnInstalledPackage() throws Exception {
        File root=files.newFolder("version"),assets=new File(root,"assets");assertTrue(assets.mkdir());
        FileContext context=new FileContext(root,assets);
        assertEquals(root,FileComponentPaths.componentDir(context));
        assertEquals(assets.getCanonicalFile(),FileComponentPaths.assetsDir(context,root));
        assertTrue(FileComponentPaths.manifestJson(context).contains("1.2.0"));
    }

    @Test public void ordinaryContextDoesNotClaimToBeAFileComponent() {
        assertNull(FileComponentPaths.componentDir(new Object()));
    }

    @Test(expected=IllegalStateException.class) public void rejectsAssetsOutsideTheComponentVersion() throws Exception {
        File root=files.newFolder("version"),outside=files.newFolder("outside");
        FileComponentPaths.assetsDir(new FileContext(root,outside),root);
    }

    @Test(expected=IllegalStateException.class) public void malformedFileContextDoesNotFallBackToPackageManager() throws Exception {
        FileContext context=new FileContext(null,files.newFolder("assets"));
        FileComponentPaths.componentDir(context);
    }
}
