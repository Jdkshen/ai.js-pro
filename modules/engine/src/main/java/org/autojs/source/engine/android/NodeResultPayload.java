package org.autojs.source.engine.android;

import org.json.JSONException;
import org.json.JSONObject;

/** Bound the serialized JSON as well as the raw error. Binder transports UTF-16. */
final class NodeResultPayload {
    private NodeResultPayload() {}

    static String encode(JSONObject result) throws JSONException {
        String text = result.optString("message", "");
        if (text.length() > 8192) {
            result.put("message", prefix(text, 8192)).put("messageTruncated", true);
        }
        String json = result.toString();
        return json.length() <= 128 * 1024 ? json : compact(result);
    }

    static String compact(JSONObject result) throws JSONException {
        JSONObject out = new JSONObject();
        for (String key : new String[]{"id", "engine", "status", "success", "cancelled",
                "timedOut", "exitCode", "exitRequested", "elapsedMillis", "pid", "logsDelivered"}) {
            if (result.has(key)) out.put(key, result.get(key));
        }
        out.put("payloadTruncated", true);
        out.put("message", prefix(result.optString("message", ""), 512));
        return out.toString();
    }

    private static String prefix(String text, int limit) {
        if (text.length() <= limit) return text;
        int end = limit - 1;
        if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return text.substring(0, end) + "…";
    }
}
