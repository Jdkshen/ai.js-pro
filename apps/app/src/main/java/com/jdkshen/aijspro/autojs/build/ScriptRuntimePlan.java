package com.jdkshen.aijspro.autojs.build;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.Set;

/** Resolve once from the staged plaintext graph, before bytecode or encryption hides references. */
final class ScriptRuntimePlan {
    final boolean node;
    final boolean vision;
    final boolean ocr;
    final boolean conservative;
    final boolean quickJs;
    final boolean cascades;

    private ScriptRuntimePlan(boolean node, boolean vision, boolean ocr, boolean conservative, boolean quickJs, boolean cascades) {
        this.node = node;
        this.vision = vision;
        this.ocr = ocr;
        this.conservative = conservative;
        this.quickJs = quickJs;
        this.cascades = cascades;
    }

    static ScriptRuntimePlan resolve(JSONObject project, String engine, JSONObject graph, Set<String> ids)
            throws IOException {
        JSONObject features = project.optJSONObject("features");
        if (features == null) features = new JSONObject();
        JSONObject optim = project.optJSONObject("optimization");
        if (optim == null) optim = new JSONObject();
        JSONArray external = graph.optJSONArray("externalPlugins");
        boolean fallback = !graph.optBoolean("complete", false) || (external != null && external.length() > 0)
                || "full".equalsIgnoreCase(features.optString("runtimeModules"))
                || enabled(features, "activityIntentTasks") || project.has("sjbc");
        String nodeMode = features.optString("nodejs", "auto");
        boolean nodeRequired = "nodejs".equals(engine) || graph.optBoolean("usesNode")
                || Node24PackagingAssets.isNodeProject(project);
        if (nodeRequired && disabled(nodeMode)) {
            throw new IOException("入口或子脚本需要 Node.js，请将「Node.js 运行库」改为自动或包含");
        }
        boolean node = nodeRequired || (!disabled(nodeMode) && (fallback || enabled(features, "nodejs")));
        boolean quickJs = "quickjs".equals(engine) || graph.optBoolean("usesQuickJs")
                || enabled(features, "quickjs");
        String ocrMode = features.optString("builtInOCR", "auto");
        boolean wantsOcr = ids.contains("ocr") || !disabled(ocrMode) && !"auto".equalsIgnoreCase(ocrMode);
        boolean ocr = !optim.optBoolean("removeOcr") && (wantsOcr || fallback && !disabled(ocrMode));
        // libquickjs_jni.so links libopencv_java5.so directly, including when JS never calls images.
        boolean imageApi = graph.optBoolean("usesImages")
                || enabled(features, "images") || enabled(features, "opencv")
                || ids.contains("xiangqi") || ids.contains("apkbuilder") || ids.contains("yolo-sample");
        boolean needsVision = quickJs || wantsOcr || imageApi;
        boolean excluded = optim.optBoolean("removeOpenCv");
        if (excluded && needsVision) {
            throw new IOException((quickJs ? "QuickJS 原生桥依赖 OpenCV" : "图色 API 或组件依赖 OpenCV")
                    + "，请取消「移除 OpenCV」后重新编译");
        }
        return new ScriptRuntimePlan(node, needsVision || fallback && !excluded, ocr && !excluded, fallback, quickJs,
                !excluded && (imageApi || fallback));
    }

    private static boolean disabled(String mode) {
        return "disabled".equalsIgnoreCase(mode) || "false".equalsIgnoreCase(mode);
    }

    private static boolean enabled(JSONObject features, String key) {
        String mode = features.optString(key, "");
        return "true".equalsIgnoreCase(mode) || "enabled".equalsIgnoreCase(mode);
    }

    JSONObject report() throws JSONException {
        return new JSONObject().put("nodejs", node).put("openCv", vision).put("quickJsBridge", vision)
                .put("ocr", ocr).put("cascadeModels", cascades).put("conservative", conservative)
                .put("description", (conservative ? "保留运行库" : "按需打包")
                        + " · Node.js " + (node ? "包含" : "省略")
                        + " · OpenCV " + (vision ? quickJs ? "包含（QuickJS 依赖）" : "包含" : "省略")
                        + " · OCR " + (ocr ? "保留" : "省略"));
    }
}
