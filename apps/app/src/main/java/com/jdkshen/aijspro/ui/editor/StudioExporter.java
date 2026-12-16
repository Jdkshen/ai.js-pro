package com.jdkshen.aijspro.ui.editor;

import android.content.Context;
import android.util.Base64;

import com.stardust.autojs.core.ui.inflater.util.LinearGradientSpec;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Builds a self-contained script from a validated Studio document. */
final class StudioExporter {
    private StudioExporter() {}

    static String generate(Context context, JSONObject document, String engine)
            throws IOException, JSONException {
        return generate(context, document, engine, false);
    }

    static String generate(Context context, JSONObject document, String engine, boolean legacyContrast)
            throws IOException, JSONException {
        return generate(context, document, engine, legacyContrast, false, false);
    }

    static String generate(Context context, JSONObject document, String engine, boolean legacyContrast,
                           boolean legacyHidden, boolean legacyTap) throws IOException, JSONException {
        String directive;
        switch (engine) {
            case "node": directive = "nodejs"; break;
            case "quickjs":
            case "rhino": directive = engine; break;
            default: throw new IllegalArgumentException("不支持的引擎：" + engine);
        }
        boolean advanced = document.optInt("version") == 2;
        String asset = "editor/studio/" + (advanced ? "v2-" : "") + ("node".equals(engine) ? "node.js" : "classic.js");
        String data = advanced ? StudioV2Exporter.panelSource(document, "node".equals(engine), legacyContrast,
                legacyHidden, legacyTap)
                : panelSource(document);
        String metadata = Base64.encodeToString(document.toString().getBytes(StandardCharsets.UTF_8),
                Base64.NO_WRAP);
        return "\"ui " + directive + "\";\n"
                + (advanced ? StudioFiles.MARKER_V2 : StudioFiles.MARKER) + metadata + "\n"
                + "// 编程器 → 其他 → 界面工作室，可从上面的源稿编辑并另存副本。\n"
                + data + "\n\n"
                + (advanced ? readAsset(context, "editor/studio/v2-actions.js") + "\n" : "")
                + readAsset(context, asset);
    }

    static String foreground(String background) {
        if (LinearGradientSpec.matches(background)) {
            long sum = 0;
            java.util.List<String> stops = LinearGradientSpec.parse(background).colors;
            for (String stop : stops) sum += brightness(stop);
            return sum >= 145000L * stops.size() ? "#192333" : "#F7FAFF";
        }
        return brightness(background) >= 145000 ? "#192333" : "#F7FAFF";
    }

    private static int brightness(String background) {
        int rgb = Integer.parseInt(background.substring(1), 16);
        return (rgb >> 16) * 299 + ((rgb >> 8) & 255) * 587 + (rgb & 255) * 114;
    }

    static String buttonForeground(String background) {
        return "#192333".equals(foreground(background)) ? "#192333" : "#FFFFFF";
    }

    /** Only fixed tags and restricted attribute values enter XML. All labels are plain text. */
    static String panelSource(JSONObject document) throws JSONException {
        StudioDocument.validate(document);
        JSONObject root = document.getJSONObject("root");
        JSONArray children = root.getJSONArray("children");
        JSONArray items = new JSONArray();
        String bg = root.optString("background", "");
        StringBuilder xml = new StringBuilder("<scroll w=\"*\" h=\"*\"")
                .append(bg.isEmpty() ? "" : " bg=\"" + bg + "\"")
                .append("><vertical w=\"*\" h=\"auto\" padding=\"")
                .append(root.getInt("padding")).append("\">");
        for (int i = 0; i < children.length(); i++) {
            JSONObject child = children.getJSONObject(i);
            String id = "studio_" + child.getString("id");
            String fill = child.optString("background", "");
            xml.append("button".equals(child.getString("type")) ? "<button textAllCaps=\"false\"" : "<text")
                    .append(" id=\"").append(id).append("\" w=\"*\"");
            if (!fill.isEmpty()) xml.append(" bg=\"").append(fill).append("\"");
            if (child.has("color")) {
                xml.append(" textColor=\"").append(child.getString("color")).append("\"");
            } else if (!fill.isEmpty()) {
                xml.append(" textColor=\"").append(buttonForeground(fill)).append("\"");
            } else if (!bg.isEmpty() && "text".equals(child.getString("type"))) {
                xml.append(" textColor=\"").append(foreground(bg)).append("\"");
            }
            if (child.has("size")) {
                xml.append(" textSize=\"").append(child.getInt("size")).append("sp\"");
            }
            xml.append("/>");
            items.put(new JSONObject().put("id", id).put("text", child.getString("text")));
        }
        xml.append("</vertical></scroll>");

        JSONArray actions = new JSONArray();
        JSONArray source = document.getJSONArray("actions");
        for (int i = 0; i < source.length(); i++) {
            JSONObject action = source.getJSONObject(i);
            String type = action.getString("type");
            JSONObject out = new JSONObject().put("source", "studio_" + action.getString("source"))
                    .put("type", type);
            if ("setText".equals(type)) {
                out.put("target", "studio_" + action.getString("target")).put("value", action.getString("value"));
            }
            actions.put(out);
        }
        // QuickJS also rewrites ui.layout(<...>) in string literals. Escape text '<' before
        // adding the static XML so a pasted code example always stays literal.
        JSONObject payload = new JSONObject().put("items", items).put("actions", actions);
        if (!bg.isEmpty()) payload.put("background", bg);
        String data = payload.toString(2)
                .replace("<", "\\u003c").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029");
        return "var panel = " + data + ";\npanel.xml = " + JSONObject.quote(xml.toString()) + ";";
    }

    static String readAsset(Context context, String name) throws IOException {
        try (InputStream stream = context.getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] bytes = new byte[2048];
            int n;
            while ((n = stream.read(bytes)) != -1) out.write(bytes, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }
}
