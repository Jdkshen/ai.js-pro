package com.jdkshen.aijspro.ui.editor;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.*;

public class StudioLegacyTest {
    private static JSONObject first(JSONObject doc) {
        return doc.optJSONObject("root").optJSONArray("children").optJSONObject(0);
    }

    @Test public void rhinoKeepsListenersDynamicBindingsAndNestedViews() throws Exception {
        String script = "\"ui\";\r\n// ui.layout(<text text=\"注释\"/>)\r\n"
                + "const c = \"ui.layout(<text/>)\";\r\n"
                + "$ui.layout(<frame><vertical><img src={preview}/><text text=\"{{name}}\"/>"
                + "<text id='label' color='#123456' size='15'>这里</text><button id='ok' text='原名'/>"
                + "</vertical></frame>);\r\n$ui.ok.on('click', () => run('这里'));\r\n";
        StudioLegacy legacy = StudioLegacy.parse(script);
        assertNotNull(legacy);
        JSONObject doc = legacy.document();
        assertEquals(2, doc.getJSONObject("root").getJSONArray("children").length());
        assertEquals("label", first(doc).getString("id"));
        assertEquals(script, legacy.rewrite(doc));
        first(doc).put("text", "更改").put("size", 18);
        assertEquals(script.replace("size='15'>这里", "size='18sp'>更改"), legacy.rewrite(doc));
        assertEquals("这里", first(legacy.document()).getString("text"));
    }

    @Test public void quickJsJoinedArrayPreservesEachQuoteAndJoin() throws Exception {
        String script = "ui.layout(['<vertical padding=\"16dp\">',"
                + "\"<text id=\\\"txt\\\" text=\\\"A&amp;B\\\"/>\",'</vertical>'].join('\\n'));";
        StudioLegacy legacy = StudioLegacy.parse(script);
        assertNotNull(legacy);
        JSONObject doc = legacy.document();
        assertEquals("A&B", first(doc).getString("text"));
        first(doc).put("text", "\"'`\\<>");
        assertEquals(script.replace("A&amp;B", "&quot;&apos;&#96;&#92;&lt;&gt;"), legacy.rewrite(doc));
    }

    @Test public void nodeTemplateAndConcatenationRetainJsDelimiters() throws Exception {
        String script = "class Page { get layoutXml(){ return \u0060<column>\n\u0060"
                + " + '<button id=\"btn\" text=\"确定\"/></column>'; } }";
        StudioLegacy legacy = StudioLegacy.parse(script);
        assertNotNull(legacy);
        JSONObject doc = legacy.document();
        first(doc).put("color","#AB1256").put("size", 18);
        doc.getJSONObject("root").put("background","#010203").put("padding", 12);
        String out = legacy.rewrite(doc);
        assertTrue(out.contains("bg=\"#010203\""));
        assertTrue(out.contains("textColor=\"#AB1256\""));
        assertTrue(out.contains("textSize=\"18sp\""));
        assertTrue(out.endsWith("</column>'; } }"));
    }

    @Test public void unknownOrDynamicSourcesAreNotRun() {
        assertNull(StudioLegacy.parse("ui.layout(files.read('x.xml'));"));
        assertNull(StudioLegacy.parse("ui.layout('<text/>' + getSomething());"));
        assertNull(StudioLegacy.parse("ui.layout(\u0060<text text='$" + "{danger()}'/>\u0060);"));
        assertNull(StudioLegacy.parse("ui.layout(<text text=\"@string/foo\"/>);"));
        assertNull(StudioLegacy.parse("ui.layout(<text text=\"{{a()}}\"/>);"));
        assertNull(StudioLegacy.parse("ui.layout(<script text='code'/>);"));
        assertNull(StudioLegacy.parse("ui.layout('<!DOCTYPE a><text/>')"));
        assertNull(StudioLegacy.parse("/* ui.layout(<text text='comment'/>) */"));
        assertNull(StudioLegacy.parse("const x = /ui.layout(<text text='a'>)/;"));
        assertNull(StudioLegacy.parse("ui.layout(<vertical><text></vertical>);"));
    }

    @Test public void blocksExpressionInjectionAndSplitAttributeSpans() throws Exception {
        for (String input : new String[]{"{{danger()}}", "@string/name", "$" + "{js}", "a\nb"}) {
            StudioLegacy legacy = StudioLegacy.parse("ui.layout(<text text=\"安全\"/>)");
            assertNotNull(legacy);
            JSONObject doc = legacy.document();
            first(doc).put("text", input);
            assertThrows(IllegalArgumentException.class, () -> legacy.rewrite(doc));
        }
        StudioLegacy legacy = StudioLegacy.parse("ui.layout('<text text=\"A' + 'B\"/>');");
        assertNotNull(legacy);
        JSONObject doc = legacy.document();
        first(doc).put("text", "x");
        assertThrows(IllegalArgumentException.class, () -> legacy.rewrite(doc));
    }

    @Test public void doesNotSilentlyDropStructuralOrActionChanges() throws Exception {
        StudioLegacy legacy = StudioLegacy.parse("ui.layout(<vertical><text id='status'/>"
                + "<button id='go' text='开始'/></vertical>);");
        assertNotNull(legacy);
        JSONObject doc = legacy.document();
        doc.getJSONArray("actions").getJSONObject(0).put("value","新动作");
        assertThrows(IllegalArgumentException.class, () -> legacy.rewrite(doc));
        JSONObject fresh = legacy.document();
        fresh.getJSONObject("root").getJSONArray("children").put(
                new JSONObject().put("type","text").put("text","新增").put("id","plus"));
        assertThrows(IllegalArgumentException.class, () -> legacy.rewrite(fresh));
    }
}
