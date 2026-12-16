package com.jdkshen.aijspro.ui.editor;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.*;

public final class NativePreviewResourcesTest {
    @Rule public final TemporaryFolder temp=new TemporaryFolder();
    private static final String ANDROID=" xmlns:android=\"http://schemas.android.com/apk/res/android\"";
    private static final String TOOLS=" xmlns:tools=\"http://schemas.android.com/tools\"";

    private File write(String path,String data) throws Exception {
        File f=new File(temp.getRoot(),path);
        Files.createDirectories(f.getParentFile().toPath());
        Files.write(f.toPath(),data.getBytes(StandardCharsets.UTF_8));
        return f;
    }

    @Test public void usesProjectStyleAndNightValuesAndPreservesExplicitAttributes() throws Exception {
        String src="<TextView"+ANDROID+" style=\"@style/Heading.Bold\" android:text=\"@string/title\" android:theme=\"@style/AppTheme\" android:textSize=\"@dimen/head\"/>";
        File file=write("src/main/res/layout/page.xml",src);
        write("src/main/res/values/base.xml","<resources><color name=\"accent\">#4050a0</color>"
                +"<dimen name=\"head\">18sp</dimen><string name=\"title\">收藏 &amp; 偏好</string>"
                +"<style name=\"AppTheme\"><item name=\"colorPrimary\">@color/accent</item></style>"
                +"<style name=\"Heading\"><item name=\"android:textColor\">?attr/colorPrimary</item>"
                +"<item name=\"android:textSize\">12sp</item></style>"
                +"<style name=\"Heading.Bold\"><item name=\"android:textStyle\">bold</item></style></resources>");
        write("src/main/res/values-night/colors.xml","<resources><color name=\"accent\">#a0b0fe</color></resources>");
        write("src/main/res/values-land/dimens.xml","<resources><dimen name=\"head\">21sp</dimen></resources>");
        NativeLayoutDocument d=NativeLayoutDocument.parse(src);
        NativePreviewResources day=new NativePreviewResources(file,d,false,false);
        NativePreviewResources night=new NativePreviewResources(file,d,true,true);
        assertEquals("#4050a0",day.resolve(day.attrs(d.root).get("android:textColor")));
        assertEquals("#a0b0fe",night.resolve(night.attrs(d.root).get("android:textColor")));
        assertEquals("bold",night.attrs(d.root).get("android:textStyle"));
        assertEquals("18sp",day.resolve(day.attrs(d.root).get("android:textSize")));
        assertEquals("21sp",night.resolve(night.attrs(d.root).get("android:textSize")));
        assertEquals("收藏 & 偏好",day.resolve("@string/title"));
        assertFalse(d.root.attrs.containsKey("android:textStyle"));
    }

    @Test public void capturesReferencedLayoutsAndLocalDrawablesBeforeRender() throws Exception {
        String src="<androidx.recyclerview.widget.RecyclerView"+TOOLS+" tools:listitem=\"@layout/row\"/>";
        File file=write("res/layout-v26/list.xml",src);
        write("res/layout/row.xml","<ImageView"+ANDROID+" android:src=\"@drawable/art\" android:background=\"@drawable/card\"/>");
        write("res/drawable/card.xml","<shape"+ANDROID+"><solid android:color=\"#FFFFFF\"/></shape>");
        File img=write("res/drawable-xhdpi/art.png","original");
        write("res/drawable-xhdpi/unrelated.png","unreferenced");
        NativePreviewResources r=new NativePreviewResources(file,NativeLayoutDocument.parse(src),false,false);
        Files.write(img.toPath(),new byte[]{0});
        assertEquals("ImageView",r.resource("@layout/row").tag);
        assertEquals("shape",r.resource("@drawable/card").tag);
        assertArrayEquals("original".getBytes(StandardCharsets.UTF_8),r.images.get("@drawable/art"));
        assertFalse(r.images.containsKey("@drawable/unrelated"));
    }

    @Test public void rejectsOtherFoldersTraversalXmlEntitiesAndCycles() throws Exception {
        String src="<FrameLayout"+ANDROID+" android:background=\"@drawable/../../outside\">"
                +"<include layout=\"@layout/loop\"/></FrameLayout>";
        File file=write("res/layout/loop.xml",src);
        write("outside.png","external");
        write("res/values/bad.xml","<!DOCTYPE x [<!ENTITY leak SYSTEM 'file:///outside'>]><resources><string name=\"key\">&leak;</string></resources>");
        write("res/values/refs.xml","<resources><color name=\"a\">@color/b</color><color name=\"b\">@color/a</color></resources>");
        NativeLayoutDocument d=NativeLayoutDocument.parse(src);
        NativePreviewResources r=new NativePreviewResources(file,d,false,false);
        assertNotNull(r.resource("@layout/loop"));
        assertTrue(r.images.isEmpty());
        assertEquals("@string/key",r.resolve("@string/key"));
        assertTrue(r.resolve("@color/a").startsWith("@color/"));
        assertFalse(r.notes.isEmpty());
        assertNull(new NativePreviewResources(write("scripts/layout/loop.xml",src),d,false,false).resource("@layout/loop"));
    }
}
