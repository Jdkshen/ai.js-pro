package com.jdkshen.aijspro.ui.editor;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.mozilla.javascript.Context;
import org.mozilla.javascript.Scriptable;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static com.jdkshen.aijspro.ui.editor.StudioDesign.obj;
import static com.jdkshen.aijspro.ui.editor.StudioV2.find;
import static org.junit.Assert.*;

public class StudioComponentSizingTest {
    @Test public void explicitWidthKeepsOriginalBoundsAndScalesNestedAbsoluteBoxes() throws Exception {
        JSONObject doc = StudioV2.sample();
        find(doc, "page1").put("width", 392).put("fitMode", "width");
        find(doc, "hero").put("x", 14).put("width", 364);
        String original = doc.toString();
        JSONObject narrow = StudioLayout.resolve(doc, 280);
        assertEquals(10, find(narrow, "hero").getInt("x"));
        assertEquals(260, find(narrow, "hero").getInt("width"));
        // The card's 18dp padding remains fixed on each side.
        assertEquals(Math.round(260f * 224 / 328), find(narrow, "title").getInt("width"));
        for (boolean node : new boolean[]{false, true}) {
            JSONObject p = StudioV2Exporter.componentPayload(doc, node, "page1", 280);
            assertEquals(280, p.getInt("width"));
            assertEquals(392, p.getInt("designWidth"));
            JSONArray items = p.getJSONArray("items");
            JSONObject fit = items.getJSONObject(0).getJSONObject("fit");
            assertTrue(fit.getBoolean("wrapped"));
            assertEquals(392, fit.getInt("base"));
            assertEquals(14, fit.getInt("x"));
            assertEquals(364, fit.getInt("w"));
            assertEquals(328, items.getJSONObject(1).getJSONObject("fit").getInt("base"));
        }
        assertEquals(original, doc.toString());
        assertThrows(IllegalArgumentException.class,
                () -> StudioV2Exporter.componentPayload(doc, false, "page1", 4097));
    }

    @Test public void proportionalComponentPreservesOriginalCoordinatesAndUsesActualWidthOnce() throws Exception {
        JSONObject doc = obj("version", 2, "pages", new JSONArray().put(obj(
                "id", "panel", "name", "等比", "width", 400, "height", 600, "background", "#FFFFFF",
                "scroll", true, "children", new JSONArray().put(obj("type", "text", "id", "label",
                        "x", 40, "y", 50, "width", 320, "height", 80, "text", "标题",
                        "padding", 8, "size", 24, "radius", 12)))));
        Path path = Paths.get("src/main/assets/editor/studio/component.js");
        if (!Files.isRegularFile(path)) path = Paths.get("apps/app").resolve(path);
        String runtime = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
        Context cx = Context.enter();
        try {
            cx.setOptimizationLevel(-1);
            for (String engine : new String[]{"rhino", "quickjs", "node"}) {
                Scriptable scope = cx.initStandardObjects();
                String fixture = "var module={}, count=0, actual=0, observations=[], disposed=0, xml='';"
                        + "var v={setText:function(s){this.text=s}},root={findView:function(){return v}};"
                        + "var ui={inflate:function(s){xml=s;return root},findByStringId:function(){return v},"
                        + "run:function(f){f()}}; function require(name){return ui}"
                        + "var Java={type:function(){return {findViewByStringId:function(){return v}}}};"
                        + "var host={getContext:function(){return this},getResources:function(){return this},"
                        + "getDisplayMetrics:function(){return {density:2}},getWidth:function(){return actual},"
                        + "getPaddingLeft:function(){return 8},getPaddingRight:function(){return 12},"
                        + "addView:function(){count++},removeView:function(){count--}};\n";
                String src = StudioComponent.source(doc, engine, "panel", 280, runtime);
                cx.evaluateString(scope, fixture + src + "\ncreateSizing=function(){return {"
                        + "watchProportional:function(r,base,dp){observations.push([r===root,base,dp].join('/'))},"
                        + "watch:function(){throw Error('不能叠加宽度适配')},dispose:function(){disposed++}}};"
                        + "var one=mount(host);one.dispose();one.dispose();"
                        + "mount(host,{widthDp:320}).dispose();actual=620;mount(host,{widthDp:260}).dispose();",
                        "fit-" + engine + ".js", 1, null);
                assertEquals(engine, "true/400/280,true/400/320,true/400/300",
                        Context.toString(cx.evaluateString(scope, "observations.join(',')", "ratios.js", 1, null)));
                String xml = Context.toString(scope.get("xml", scope));
                assertTrue(xml, xml.contains("w=\"320\" h=\"80\" marginLeft=\"40\" marginTop=\"50\""));
                assertTrue(xml, xml.contains("cardCornerRadius=\"12dp\"") && xml.contains("padding=\"8\"")
                        && xml.contains("textSize=\"24sp\"") && xml.startsWith("<scroll"));
                assertEquals(engine, true, cx.evaluateString(scope,
                        "var failed=false; createSizing=function(){return {dispose:function(){disposed++}}};"
                        + "try {mount(host)}catch(e){failed=String(e).indexOf('更新宿主')>=0}"
                        + "failed && disposed===4 && count===0", "old-host.js", 1, null));
            }
        } finally {
            Context.exit();
        }
    }

    @Test public void flowUsesNativeMeasureForLongLabelsAndPreservesFixedDimensions() throws Exception {
        JSONObject doc = StudioV2.sample();
        find(doc, "page1").put("layout", "column").put("gap", 8).put("scroll", true);
        find(doc, "hero").put("layout", "column").put("autoHeight", true).put("fillWidth", true);
        find(doc, "title").put("autoHeight", true).put("fillWidth", true);
        for (boolean node : new boolean[]{false, true}) {
            JSONObject p = StudioV2Exporter.componentPayload(doc, node, "page1", 280);
            assertEquals("width", p.getString("fitMode"));
            String xml = p.getString("xml");
            assertTrue(xml.contains("<vertical w=\"*\" h=\"auto\"><card w=\"*\" h=\"auto\""));
            assertTrue(xml.contains("<vertical w=\"*\" h=\"auto\" id=\"studio_hero\""));
            assertTrue(xml.contains("<text w=\"*\" h=\"auto\" id=\"studio_title\""));
            assertTrue(xml.contains("h=\"40\" marginTop=\"8\" id=\"studio_note\""));
            assertFalse(p.getJSONArray("items").toString().contains("\"fit\""));
        }
    }

    @Test public void invalidBatchesNeverPartiallyWriteAndMountValidatesBeforeAttach() throws Exception {
        JSONObject doc = obj("version", 2, "pages", new JSONArray().put(obj(
                "id", "mine", "name", "我的", "width", 340, "height", 500, "background", "#FFFFFF",
                "layout", "column", "children", new JSONArray()
                        .put(obj("type", "text", "id", "label", "x", 0, "y", 0, "width", 240,
                                "height", 40, "text", "原值", "autoHeight", true))
                        .put(obj("type", "slider", "id", "level", "x", 0, "y", 48, "width", 240, "height", 48))
                        .put(obj("type", "switch", "id", "black", "x", 0, "y", 96, "width", 240, "height", 48)))));
        Path path = Paths.get("src/main/assets/editor/studio/component.js");
        if (!Files.isRegularFile(path)) path = Paths.get("apps/app").resolve(path);
        String runtime = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
        Context cx = Context.enter();
        try {
            cx.setOptimizationLevel(-1);
            Scriptable scope = cx.initStandardObjects();
            String fixture = "var module={}, count=0, view=function(){return {"
                    + "setText:function(v){this.text=v}, setProgress:function(v){this.level=v},"
                    + "setChecked:function(v){this.checked=v}}};"
                    + "var ui={inflate:function(){return {}},findByStringId:view};"
                    + "var noop=function(){return 0}, host={getContext:function(){return this},"
                    + "getResources:function(){return this},getDisplayMetrics:function(){return {density:3}},"
                    + "getWidth:noop,getPaddingLeft:noop,getPaddingRight:noop,"
                    + "addView:function(){count++},removeView:function(){count--}};\n";
            cx.evaluateString(scope, fixture + StudioComponent.source(doc, "rhino", "mine", 280, runtime),
                    "mounted-component.js", 1, null);
            cx.evaluateString(scope,
                    "try { mount(host,{data:{black:1}}); } catch(e){}"
                    + "var instance=mount(host,{data:{label:'挂载',level:0,black:false}});"
                    + "var v=instance.views; function check(data) {"
                    + "try { instance.update(data); return false; } catch(e){return String(e).indexOf('data.')>=0}"
                    + "}", "mount.js", 1, null);
            String[] invalid = {"black:1", "level:35.5", "level:-1", "level:101", "level:'35'",
                    "missing:0", "level:null", "black:'true'"};
            for (String value : invalid) {
                assertEquals(value, true, cx.evaluateString(scope,
                        "check({label:'不应写入'," + value + "}) && v.label.text==='挂载' && v.level.level===0",
                        "update.js", 1, null));
            }
            assertEquals(true, cx.evaluateString(scope,
                    "count===1 && check({label:null}) && check({label:new Array(514).join('a')})"
                    + "&& check({label:'\\u0000'}) && check({label:'\\ud800'}) && check({label:true})",
                    "constraints.js", 1, null));
            assertEquals(true, cx.evaluateString(scope,
                    "instance.update({label:'🌙',level:100,black:true}); instance.dispose();"
                    + "v.label.text==='🌙' && v.level.level===100 && v.black.checked && count===0",
                    "dispose.js", 1, null));
        } finally {
            Context.exit();
        }
    }
}
