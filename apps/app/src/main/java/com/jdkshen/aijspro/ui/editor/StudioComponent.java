package com.jdkshen.aijspro.ui.editor;

import android.content.Context;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;

/** A component is data plus a CommonJS mount function. It never owns an Activity. */
final class StudioComponent {
    private StudioComponent() {}

    static String export(Context context, JSONObject document, String engine, String pageId, int widthDp)
            throws JSONException, IOException {
        return export(context, document, engine, pageId, widthDp, false);
    }

    static String export(Context context, JSONObject document, String engine, String pageId, int widthDp,
                         boolean includeActions) throws JSONException, IOException {
        return source(document, engine, pageId, widthDp, StudioExporter.readAsset(context,
                "editor/studio/component.js"), includeActions);
    }

    static String source(JSONObject document, String engine, String pageId, int widthDp, String runtime)
            throws JSONException {
        return source(document, engine, pageId, widthDp, runtime, false);
    }

    static String source(JSONObject document, String engine, String pageId, int widthDp, String runtime,
                         boolean includeActions) throws JSONException {
        if (!"rhino".equals(engine) && !"quickjs".equals(engine) && !"node".equals(engine))
            throw new IllegalArgumentException("不支持的引擎：" + engine);
        if (pageId == null || pageId.isEmpty()) throw new IllegalArgumentException("组件导出需要 pageId");
        JSONObject payload = StudioV2Exporter.componentPayload(document, "node".equals(engine), pageId, widthDp, includeActions)
                .put("engine", engine);
        // Only the selected page's allowlisted render fields are included. Text remains
        // separate from XML. Actions are opt-in and never embed other pages or project code.
        String json = payload.toString().replace("<", "\\u003c")
                .replace("\u2028", "\\u2028").replace("\u2029", "\\u2029");
        return "// AI.js Pro · 在原项目的 UI 线程中调用 mount(container, {data, on, theme})。\n"
                + "var studioPage = " + json + ";\n" + runtime;
    }
}
