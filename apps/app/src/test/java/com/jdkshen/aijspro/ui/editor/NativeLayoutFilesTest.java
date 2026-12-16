package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.io.File;
import static org.junit.Assert.*;
import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;

public class NativeLayoutFilesTest {
    @Rule public TemporaryFolder temp=new TemporaryFolder();
    private File file,history;
    private String original;
    @Before public void setup() throws Exception {
        file=new File(temp.newFolder("app","src","main","res","layout-land"),"screen.xml");
        history=temp.newFolder("history");
        original="\ufeff<FrameLayout xmlns:android='http://schemas.android.com/apk/res/android'>\r\n<!-- retained -->"
            +"<TextView android:id='@+id/hero' android:onClick='tap' android:text='Home' android:layout_margin='8dp'/></FrameLayout>";
        Files.write(file.toPath(),original.getBytes(StandardCharsets.UTF_8));
    }
    private String commit(String before,String after) {
        return NativeLayoutFiles.write(history,file,NativeLayoutFiles.sha(before),after);
    }
    @Test public void compareAndSwapWithVersionBoundHistory() throws Exception {
        String second=original.replace("Home","收藏");
        assertEquals(second,commit(original,second));
        assertThrows(IllegalArgumentException.class,()->commit(original,original));
        String third=commit(second,second.replace("收藏","歌单"));
        assertEquals(second,commit(third,null));
        assertEquals(original,commit(second,null));
        assertEquals(original,NativeLayoutFiles.read(file));
        assertArrayEquals(new String[]{"screen.xml"},file.getParentFile().list());
        assertThrows(IllegalArgumentException.class,()->commit(original,null));
    }
    @Test public void repeatedContentsCanUnwindWithoutCycling() throws Exception {
        String b=commit(original,original.replace("Home","B"));
        String c=commit(b,b.replace("B'","C'"));
        assertNotEquals(b,c);
        assertEquals(b,commit(c,b));
        assertEquals(c,commit(b,null));
        assertEquals(b,commit(c,null));
        assertEquals(original,commit(b,null));
        assertThrows(IllegalArgumentException.class,()->commit(original,null));
    }
    @Test public void malformedOrExternalChangeNeverOverwritesDisk() throws Exception {
        assertThrows(IllegalArgumentException.class,()->commit(original,"<broken>"));
        assertEquals(original,NativeLayoutFiles.read(file));
        Files.write(file.toPath(),"<View/>".getBytes(StandardCharsets.UTF_8));
        assertThrows(IllegalArgumentException.class,()->commit(original,"<LinearLayout/>"));
        assertEquals("<View/>",NativeLayoutFiles.read(file));
        assertFalse(NativeLayoutFiles.accepts(new File(history,"screen.xml")));
        assertFalse(NativeLayoutFiles.accepts(new File(file.getParentFile(),"wrong.txt")));
    }
    @Test public void rootDetectsProjectNotModuleSource() throws Exception {
        File master=temp.getRoot(),module=new File(master,"app");
        assertFalse(NativeLayoutFiles.accepts(new File(module,"AndroidManifest.xml")));
        assertTrue(new File(module,"src/main/AndroidManifest.xml").createNewFile());
        assertEquals(module.getCanonicalFile(),NativeLayoutBuild.projectRoot(file));
        assertTrue(new File(master,"settings.gradle.kts").createNewFile());
        assertEquals(module.getCanonicalFile(),NativeLayoutBuild.projectRoot(file));
        assertTrue(new File(module,"build.gradle.kts").createNewFile());
        assertEquals(master.getCanonicalFile(),NativeLayoutBuild.projectRoot(file));
    }
    @Test public void sourceSetIsNotAnIndependentProject() throws Exception {
        File master=temp.getRoot(),module=new File(master,"app"),debug=new File(module,"src/debug");
        File variant=new File(debug,"res/layout/variant.xml");
        assertTrue(variant.getParentFile().mkdirs());
        assertTrue(new File(debug,"AndroidManifest.xml").createNewFile());
        assertThrows(IllegalArgumentException.class,()->NativeLayoutBuild.projectRoot(variant));
        assertTrue(new File(master,"settings.gradle").createNewFile());
        assertTrue(new File(module,"build.gradle").createNewFile());
        assertEquals(master.getCanonicalFile(),NativeLayoutBuild.projectRoot(variant));
    }
    @Test public void unrelatedAncestorAndShadowedResourcesAreRejected() throws Exception {
        File master=temp.getRoot(),module=new File(master,"app");
        assertTrue(new File(master,"AndroidManifest.xml").createNewFile());
        assertThrows(IllegalArgumentException.class,()->NativeLayoutBuild.projectRoot(file));
        assertTrue(new File(module,"AndroidManifest.xml").createNewFile());
        File flat=new File(module,"res/layout/demo.xml");
        assertEquals(module.getCanonicalFile(),NativeLayoutBuild.projectRoot(flat));
        assertTrue(new File(module,"src/main/AndroidManifest.xml").createNewFile());
        assertThrows(IllegalArgumentException.class,()->NativeLayoutBuild.projectRoot(flat));
    }
    @Test public void dragPreservesOtherMarginsAndCallbacks() throws Exception {
        NativeLayoutDocument d=NativeLayoutDocument.parse(original);
        JSONObject attrs=NativeLayoutDrag.patch(d.find("hero"),15,2,40,40,300,600,false);
        String updated=d.edit(new JSONArray().put(obj("id","hero","attrs",attrs)));
        assertTrue(updated.contains("android:onClick='tap'"));
        NativeLayoutDocument.Node n=NativeLayoutDocument.parse(updated).find("hero");
        assertEquals("23dp",n.attrs.get("android:layout_marginStart"));
        assertEquals("10dp",n.attrs.get("android:layout_marginTop"));
        assertEquals("8dp",n.attrs.get("android:layout_marginEnd"));
        assertFalse(n.attrs.containsKey("android:layout_margin"));
        assertEquals("41dp",NativeLayoutDrag.patch(n,1,9,40,40,300,600,true).getString("android:layout_width"));
    }
    @Test public void constraintsDoNotBecomeTranslations() throws Exception {
        String xml=original.replace("FrameLayout","androidx.constraintlayout.widget.ConstraintLayout")
             .replace("android:layout_margin='8dp'","xmlns:app='http://schemas.android.com/apk/res-auto' "
                  +"app:layout_constraintStart_toStartOf='parent' app:layout_constraintEnd_toEndOf='parent'");
        JSONObject attrs=NativeLayoutDrag.patch(NativeLayoutDocument.parse(xml).find("hero"),30,9,100,40,220,400,false);
        assertEquals(1,attrs.length());
        assertEquals("0.7500",attrs.getString("app:layout_constraintHorizontal_bias"));
    }
}
