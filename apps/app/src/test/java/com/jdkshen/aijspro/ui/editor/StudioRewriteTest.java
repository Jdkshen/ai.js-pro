package com.jdkshen.aijspro.ui.editor;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class StudioRewriteTest {
    private static final String ROOT="<vertical padding=\"16\">";
    private static final String A="<text id=\"out\" text=\"剩余 2\"/>";
    private static final String B="<button id=\"add\" text=\"增加\"/>";
    private static final String END="</vertical>";
    private static final String LAYOUT=ROOT+A+B+END;
    private static final String CALLBACK="\n// 该段必须逐字保留\r\nui.add.on('click',()=>ui.out.setText(String(++score)));";
    private static final String RHINO="\"ui rhino\";\nlet score=2; ui.layout("+LAYOUT+");"+CALLBACK;

    private static JSONObject request(String action) throws Exception {
        return new JSONObject().put("action",action);
    }

    @Test public void mcpReadsMovesAndReturnsAnExecutableCopyWithoutSaving() throws Exception {
        for (String source:new String[]{RHINO,
                "\"ui quickjs\";\nui.layout(['"+ROOT+"','"+A+"','"+B+"','"+END+"'].join(''));"+CALLBACK,
                "\"ui nodejs\";\nclass Screen {get layoutXml(){return \u0060"+LAYOUT+"\u0060;}}"+CALLBACK}) {
            JSONObject d=StudioBridge.call(null,request("import_script").put("source",source).put("version",2))
                    .getJSONObject("document");
            assertEquals(2,d.getInt("version"));
            JSONObject edit=request("edit").put("document",d).put("operation",new JSONObject()
                    .put("op","update").put("id","add").put("props",new JSONObject()
                            .put("x",54).put("y",201).put("width",128).put("height",62)));
            JSONObject result=StudioBridge.call(null,edit).getJSONObject("document");
            JSONObject op=request("rewrite_script").put("document",result).put("source",source).put("limit",41);
            StringBuilder copy=new StringBuilder();
            for (int offset=0;;) {
                JSONObject part=StudioBridge.call(null,op.put("offset",offset));
                assertTrue(part.getBoolean("preserved"));
                assertFalse(part.getBoolean("written"));
                copy.append(part.getString("code"));
                if (part.isNull("nextOffset")) break;
                offset=part.getInt("nextOffset");
            }
            String changed=copy.toString();
            assertTrue(changed.endsWith(source.substring(source.indexOf(END))));
            assertTrue(changed.startsWith(source.substring(0,source.indexOf(ROOT))));
            StudioLegacy old=StudioLegacy.parse(changed);
            JSONObject reopened=old.canvas(old.document());
            assertEquals(changed,old.rewrite(reopened));
            for (String key:new String[]{"x","y","width","height"})
                assertEquals(StudioV2.find(result,"add").getInt(key),StudioV2.find(reopened,"add").getInt(key));
        }
    }

    @Test public void reorderPreservesUniqueBindingsAndAddsAnUnboundLabel() throws Exception {
        StudioLegacy old=StudioLegacy.parse(RHINO);
        JSONObject doc=StudioV2.edit(old.canvas(old.document()),new JSONObject()
                .put("op","move").put("id","out").put("index",1).put("parent","page1"));
        doc.getJSONArray("pages").getJSONObject(0).getJSONArray("children").put(new JSONObject()
                .put("id","tip").put("type","text").put("x",18).put("y",300).put("width",220)
                .put("height",40).put("text","保留 & < >"));
        String copy=old.rewrite(doc);
        assertTrue(copy.indexOf("id=\"add\"")<copy.indexOf("id=\"out\""));
        assertTrue(copy.contains("保留 &amp; &lt; &gt;"));
        assertTrue(copy.endsWith(CALLBACK));
    }

    @Test public void noReparentForPartialOrNestedXml() throws Exception {
        String source=RHINO.replace(A,"<horizontal><img src={icon}/>"+A+"</horizontal>");
        StudioLegacy old=StudioLegacy.parse(source);
        JSONObject d=old.canvas(old.document());
        JSONObject label=StudioV2.find(d,"out");
        int x=label.getInt("x");
        label.put("x",x+12).put("height",72).put("hidden",true);
        assertThrows(IllegalArgumentException.class,()->old.rewrite(d));
        label.put("x",x);
        String copy=old.rewrite(d);
        assertTrue(copy.contains("<horizontal><img src={icon}/>"));
        assertFalse(copy.contains("translationX"));
        assertTrue(copy.contains("visibility=\"gone\""));
        assertTrue(copy.contains("h=\"72\""));
        assertFalse(copy.contains("<frame"));
        assertTrue(copy.endsWith(CALLBACK));
    }

    @Test public void rejectNewBusinessLogicOrLossOfId() throws Exception {
        StudioLegacy old=StudioLegacy.parse(RHINO);
        JSONObject d=old.canvas(old.document());
        StudioV2.find(d,"add").getJSONObject("action").put("value","替换");
        assertThrows(IllegalArgumentException.class,()->old.rewrite(d));
        JSONObject deleted=StudioV2.edit(old.canvas(old.document()),new JSONObject().put("op","delete").put("id","add"));
        assertThrows(IllegalArgumentException.class,()->old.rewrite(deleted));
        JSONObject injection=old.canvas(old.document());
        StudioV2.find(injection,"out").put("text","$"+"{danger()}");
        assertThrows(IllegalArgumentException.class,()->old.rewrite(injection));
        assertThrows(IllegalArgumentException.class,()->StudioBridge.call(null,request("rewrite_script")
                .put("source","ui.layout(build());").put("document",d)));
    }

    @Test public void namedLiteralMustBeDirectlyConsumed() throws Exception {
        String src="const xml='"+LAYOUT+"'; /* UI */ ui.layout(xml);"+CALLBACK;
        StudioLegacy old=StudioLegacy.parse(src);
        JSONObject d=old.canvas(old.document());
        StudioV2.find(d,"add").put("width",199);
        assertTrue(old.rewrite(d).endsWith("'; /* UI */ ui.layout(xml);"+CALLBACK));
        assertNull(StudioLegacy.parse(src.replace("ui.layout(xml)","ui.layout(xml2)")));
        assertNull(StudioLegacy.parse(src.replace("ui.layout(xml)","xml=build(); ui.layout(xml)")));
        assertNull(StudioLegacy.parse("const xml=getLayout();ui.layout(xml);"));
    }

    @Test public void preserveBoundAndNonNumericAttributesOrRefuse() throws Exception {
        String src=RHINO.replace("<button ","<button w=\"{{binding}}\" ");
        StudioLegacy old=StudioLegacy.parse(src);
        JSONObject d=old.canvas(old.document());
        StudioV2.find(d,"out").put("text","原价 2").put("bold",true).put("alpha",82).put("padding",12);
        String copy=old.rewrite(d);
        assertTrue(copy.contains("w=\"{{binding}}\""));
        assertTrue(copy.contains("alpha=\"0.82\""));
        assertTrue(copy.endsWith(CALLBACK));
        StudioV2.find(d,"add").put("width",187);
        assertThrows(IllegalArgumentException.class,()->old.rewrite(d));
    }
}
