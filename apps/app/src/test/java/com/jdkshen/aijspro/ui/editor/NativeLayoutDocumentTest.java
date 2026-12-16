package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static com.jdkshen.aijspro.ui.editor.NativeLayoutDocument.parse;
import static org.junit.Assert.*;

public class NativeLayoutDocumentTest {
    private static final String NS = " xmlns:android=\"http://schemas.android.com/apk/res/android\"";
    private static final String HEADER = "\ufeff<?xml version=\"1.0\" encoding=\"utf-8\"?>\r\n";
    private static final String SAMPLE = HEADER + "<LinearLayout" + NS + " android:orientation='vertical'>\r\n"
            + "<!-- 保留 <Button android:id='@+id/no'/> -->\r\n"
            + "  <com.example.FancyText android:id='@+id/title'\r\n"
            + "       android:text = 'A&amp;B &#x1F600; >' android:onClick=\"go\" />\r\n"
            + "  <Button android:id=\"@id/go\" android:text=\"@{vm.title}\" />\r\n"
            + "</LinearLayout>\r\n";

    private static JSONObject op(String id, String field, Object value) throws Exception {
        return new JSONObject().put("id", id).put("attrs", new JSONObject().put(field, value));
    }

    @Test public void editPreservesOffsetsQuotesCommentsAndBusinessBindings() throws Exception {
        NativeLayoutDocument d = parse(SAMPLE);
        assertEquals(3, d.nodes.size());
        assertEquals("0", d.root.key);
        assertEquals("com.example.FancyText",d.find("title").tag);
        assertSame(d.root, d.find("title").parent);
        assertSame(d.root.children.get(0), d.find("@id/title"));
        assertSame(d.nodes.get(2), d.find("@+id/go"));
        assertEquals("A&B 😀 >", d.find("title").attrs.get("android:text"));
        String next = d.edit(new JSONArray().put(op("title","android:text","a'b < c &\n自定义")));
        assertEquals(SAMPLE.replace("A&amp;B &#x1F600; >", "a&apos;b &lt; c &amp;&#10;自定义"), next);
        assertEquals("a'b < c &\n自定义",parse(next).find("title").attrs.get("android:text"));
        assertEquals(SAMPLE, d.source);
        assertEquals(SAMPLE, d.edit(new JSONArray().put(op("title","android:text","A&B 😀 >"))));
    }

    @Test public void resolvesNamespaceAliasesAndAddsOnlyMissingDeclarations() throws Exception {
        String text="<FrameLayout"+NS.replace("xmlns:android","xmlns:a")+"><Button a:id='@+id/play' a:text='Play' /></FrameLayout>";
        NativeLayoutDocument d=parse(text);
        String after = d.edit(new JSONArray()
                .put(op("play","android:text",JSONObject.NULL))
                .put(op("play","android:layout_marginStart","14dp"))
                .put(op("play","app:cornerRadius","12dp"))
                .put(op("play","app:layout_constraintVertical_bias","0.3")));
        assertTrue(after.contains("a:layout_marginStart=\"14dp\""));
        assertFalse(after.contains("a:text"));
        assertFalse(after.contains("xmlns:android"));
        assertEquals(after.indexOf("xmlns:app"),after.lastIndexOf("xmlns:app"));
        assertTrue(after.contains("xmlns:app=\"http://schemas.android.com/apk/res-auto\""));
        NativeLayoutDocument.Node play = parse(after).find("play");
        assertEquals("12dp",play.attrs.get("app:cornerRadius"));
        assertEquals("0.3",play.attrs.get("app:layout_constraintVertical_bias"));
        assertFalse(play.attrs.containsKey("android:text"));
    }

    @Test public void duplicateIdsAddressOnlyExactPathsAndStayStableAfterEdits() throws Exception {
        String element="<TextView android:id='@+id/hint'/>";
        NativeLayoutDocument d=parse("<FrameLayout"+NS+">"+element+"<LinearLayout>"+element+"</LinearLayout></FrameLayout>");
        assertNull(d.find("hint"));
        assertNotNull(d.find("0.0"));
        assertNotNull(d.find("0.1.0"));
        assertThrows(IllegalArgumentException.class, () -> d.edit(new JSONArray().put(op("hint","android:text","bad"))));
        String next=d.edit(new JSONArray().put(op("0.1.0","android:text","新内容")));
        assertNull(parse(next).find("0.0").attrs.get("android:text"));
        assertEquals("新内容",parse(next).find("0.1.0").attrs.get("android:text"));
    }

    @Test public void rejectsListenersBindingsAndDuplicateChangesAtomically() throws Exception {
        NativeLayoutDocument d=parse(SAMPLE);
        for (JSONObject bad:new JSONObject[]{
                op("go","android:text",JSONObject.NULL), op("title","android:id","@id/other"),
                op("go","android:onClick","bad"), op("title","app:callback","bad"),
                op("title","android:hint","@={data.raw}"), op("title","android:text",false),
                op("title","android:hint","bad\u0001"),op("0","android:orientation","horizontal"),
                op("missing","android:text","x"),op("title","xmlns:android","urn:fake")}) {
            assertThrows(IllegalArgumentException.class, () -> d.edit(new JSONArray()
                    .put(op("0","android:orientation","vertical")).put(bad)));
            assertEquals(SAMPLE,d.source);
        }
        assertThrows(UnsupportedOperationException.class, () -> d.find("title").attrs.clear());
        assertThrows(UnsupportedOperationException.class, () -> d.root.children.clear());
    }

    @Test public void readsValuesCdataAndInheritedNamespacesWithoutResolvingResources() {
        NativeLayoutDocument d = parse("<resources><!-- mock <!DOCTYPE> -->"
                + "<item name='brand' type='color'>#03A9F4</item>"
                + "<string name='name'>公开 &amp; <![CDATA[<内容>]]></string>"
                + "<style name='Main'><item name='android:textSize'>14sp</item></style></resources>");
        assertEquals("#03A9F4",d.find("0.0").text);
        assertEquals("brand",d.find("0.0").attrs.get("name"));
        assertEquals("公开 & <内容>",d.find("0.1").text);
        assertEquals("",d.find("0.2").text);
        assertEquals("14sp",d.find("0.2.0").text);
    }

    @Test public void rejectsUnsafeOrAmbiguousXmlBeforeEditing() {
        for(String input:new String[]{"",null,"<?xml version='1.0'?>", "<!DOCTYPE a SYSTEM 'file:///none'><a/>",
                "<!DOCTYPE a [<!ENTITY s 'secret'>]><a>&s;</a>", "<a b='&unknown;'/>", "<a/><b/>",
                "<a b='1' b='2'/>","<a><!-- bad</a>", "<a><b></a>", "<a foo:attr='x'/>",
                "<a xmlns:android='urn:spoof' android:text='x'/>",
                "<a>"+copies("<b/>",1024)+"</a>",copies("<a>",65)+copies("</a>",65)}) {
            assertThrows(IllegalArgumentException.class, () -> parse(input));
        }
    }

    @Test public void boundedDiffHighlightsChangedLinesOfLongAndShortLayouts() {
        assertEquals("",NativeLayoutDocument.diff(SAMPLE,SAMPLE));
        String changed=NativeLayoutDocument.diff(SAMPLE,SAMPLE.replace("vertical","horizontal"));
        assertTrue(changed.contains("@@ 2 @@"));
        assertTrue(changed.contains("horizontal"));
        assertFalse(changed.contains("android:onClick"));
        String large=copies("1234567890",400);
        String snippet=NativeLayoutDocument.diff(large+"x",large+"y");
        assertTrue(snippet.endsWith("y\n"));
        assertTrue(snippet.length()<400);
        assertTrue(NativeLayoutDocument.diff(copies("x\n",1200),copies("y\n",1200)).length()<8192);
    }
    private static String copies(String piece,int n) {
        StringBuilder s = new StringBuilder();
        for(int i=0;i<n;i++) s.append(piece);
        return s.toString();
    }
}
