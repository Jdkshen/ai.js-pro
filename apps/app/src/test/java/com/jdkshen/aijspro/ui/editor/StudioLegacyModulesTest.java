package com.jdkshen.aijspro.ui.editor;

import org.json.JSONObject;
import org.junit.Test;
import java.util.List;

import static org.junit.Assert.*;

public class StudioLegacyModulesTest {
    @Test public void overlayCanBeEditedBeforeShowWithoutChangingRuntimeVisibility() throws Exception {
        String src = "module.exports = function() {\r\n  this.w = $floaty.rawWindow(\r\n"
                + "<horizontal><card id='pane' w='*' h='*' visibility='gone' cardBackgroundColor='#80808080'>"
                + "<vertical><horizontal h='{{dynamic()}}px' bg='#88000000'>"
                + "<text id='title' text='日志' textColor='#FFFFFF' layout_weight='1'/>"
                + "<img id='close' w='{{width()}}px' src='@drawable/ic_close'/>"
                + "</horizontal><com.example.ConsoleView id='console'/></vertical></card>"
                + "<img id='pop' src='@drawable/open'/></horizontal>);\r\n"
                + "  this.w.close.on('click', foo);\r\n};";
        StudioLegacy layout = StudioLegacy.parse(src);
        assertEquals("$floaty.rawWindow · 第 2 行", layout.location());
        JSONObject doc = layout.design();
        assertFalse(StudioV2.find(doc,"pane").optBoolean("hidden"));
        assertTrue(StudioV2.find(doc,"title").getInt("width") > 120);
        assertEquals("ic_close", StudioV2.find(doc,"close").getString("text"));
        assertEquals("image", StudioV2.find(doc,"pop").getString("type"));
        assertTrue(StudioV2.find(doc,"console").getString("text").contains("ConsoleView"));
        assertEquals(src, layout.rewrite(doc));
        StudioV2.find(doc,"title").put("text","窗口");
        assertEquals(src.replace("text='日志'","text='窗口'"),layout.rewrite(doc));
        StudioV2.find(doc,"console").put("text","不能覆盖");
        assertThrows(IllegalArgumentException.class, () -> layout.rewrite(doc));
    }

    @Test public void targetIsSourceSpanNotFirstCallLineOrRepeatedId() throws Exception {
        String source = "ui.layout(<text id='label' text='一'/>); ui.inflate(<text id='label' text='二'/>);"
                + "\nfloaty.window('<vertical><input id=\"query\" hint=\"三\"/></vertical>');";
        List<StudioLegacy> layouts = StudioLegacy.parseAll(source);
        assertEquals(3, layouts.size());
        assertEquals("ui.inflate · 第 1 行", layouts.get(1).location());
        assertEquals(2, layouts.get(2).lineNumber());
        JSONObject flat = layouts.get(1).document();
        flat.getJSONObject("root").getJSONArray("children").getJSONObject(0).put("text","改");
        assertEquals(source.replace("二","改"),layouts.get(1).rewrite(flat));
        JSONObject v2 = layouts.get(1).canvas(layouts.get(1).document());
        StudioV2.find(v2,"label").put("text","新值");
        assertEquals(source.replace("二","新值"),layouts.get(1).rewrite(v2));
        JSONObject nested = layouts.get(2).design();
        StudioV2.find(nested,"query").put("text","四");
        assertEquals(source.replace("三","四"),layouts.get(2).rewrite(nested));
    }

    @Test public void dynamicLayoutOrUnrelatedTemplateDoesNotHideLaterLiteral() throws Exception {
        String tick = String.valueOf((char)96);
        String source = "// floaty.window(<text text='ignore'/>);\n"
                + "let t = 'ui.layout(<text/>)'; /* ui.inflate(<text/>) */\n"
                + "ui.layout(" + tick + "<text text='$" + "{name}'/>" + tick + ");\n"
                + "ui.inflate(getXml()); const view = " + tick + "<text id='a' text='好'/>" + tick
                + "\n$floaty.window(view);\nclass P { get layoutXml() { return '<text text=\"B\"/>'; }}";
        List<StudioLegacy> layouts = StudioLegacy.parseAll(source);
        assertEquals(2,layouts.size());
        assertEquals("$floaty.window · 第 5 行",layouts.get(0).location());
        assertEquals("layoutXml · 第 6 行",layouts.get(1).location());
        assertEquals(source,layouts.get(0).rewrite(layouts.get(0).design()));
    }

    @Test public void imageOnlyLayoutPreservesItsSourceAndListeners() {
        String source = "floaty.window(<img src='@drawable/ic_ok' id='icon'/>);";
        StudioLegacy layout = StudioLegacy.parse(source);
        assertEquals("image",StudioV2.find(layout.design(),"icon").optString("type"));
        assertEquals(source,layout.rewrite(layout.design()));
    }

    @Test public void recognizesExportedLiteralsWithoutRunningConsumersOrFactories() throws Exception {
        for (String prefix : new String[]{"module.exports =", "module.exports.panel =", "exports.panel =",
                "export default", "const layoutXml ="}) {
            String src="const w = width / 2; "+prefix+" '<text id=\"id\" text=\"原\"/>';";
            StudioLegacy item=StudioLegacy.parse(src);
            assertNotNull(prefix,item);
            JSONObject doc=item.document();
            doc.getJSONObject("root").getJSONArray("children").getJSONObject(0).put("text","新");
            assertEquals(src.replace("原","新"),item.rewrite(doc));
        }
        assertNull(StudioLegacy.parse("module.exports = makeLayout();"));
        assertNull(StudioLegacy.parse("module.exports = '<text/>' + dynamic();"));
        assertNull(StudioLegacy.parse("function f() { return /ui.layout(<text text='no'>)/; }"));
    }
}
