package com.jdkshen.aijspro.ui.editor;

import com.stardust.autojs.core.ui.inflater.util.StudioImageSpec;

import org.json.JSONException;
import org.json.JSONObject;

/** A local image overlays the base color/gradient. Only normalize the resolved copy. */
final class StudioBackground {
    private static final String PREFIX="image:";
    private StudioBackground() {}

    static boolean inline(JSONObject box) {
        return box.optString("background","").startsWith(PREFIX);
    }

    static String source(JSONObject box) {
        return inline(box) ? box.optString("background").substring(PREFIX.length())
                : box.optString("backgroundImage","");
    }

    static String field(JSONObject box) {
        if (inline(box) && box.has("backgroundImage")) return "backgroundImage";
        if (inline(box) && box.has("gradient")) return "background";
        if (box.has("backgroundScale") && (!StudioImageSpec.mode(box.optString("backgroundScale"))
                || !(inline(box) || box.has("backgroundImage")))) return "backgroundScale";
        return inline(box) ? "background" : "backgroundImage";
    }

    static void validate(JSONObject box) {
        boolean inline=inline(box);
        if (inline && (box.has("backgroundImage") || box.has("gradient")))
            throw new IllegalArgumentException("image: 是背景图简写。叠加底色或渐变时请改用 backgroundImage");
        if (box.has("backgroundScale") && (!(inline || box.has("backgroundImage"))
                || !StudioImageSpec.mode(box.optString("backgroundScale"))))
            throw new IllegalArgumentException("需先指定背景图片，缩放仅支持 cover、contain 或 stretch");
        if ((inline || box.has("backgroundImage")) && (!(inline || box.opt("backgroundImage") instanceof String)
                || !StudioImageSpec.valid(source(box))))
            throw new IllegalArgumentException("图片仅支持本地资源名或图片文件路径，最多 512 字符，不支持网址或上级目录");
    }

    static void resolve(JSONObject box) throws JSONException {
        if (inline(box)) {
            box.put("backgroundImage",source(box));
            box.remove("background");
        }
        if (!box.has("type") && box.has("backgroundImage") && !box.has("background"))
            box.put("background","#FFFFFF");
    }

    static String drawable(JSONObject box, String fill) {
        if (!box.has("backgroundImage")) return fill;
        return StudioImageSpec.encode(source(box),box.optString("backgroundScale","cover"),fill);
    }
}
