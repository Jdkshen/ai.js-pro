package com.jdkshen.aijspro.ui.floating.layoutinspector;

import com.stardust.view.accessibility.NodeInfo;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/** Only these scalar properties are displayed and persisted; never parent links or resources. */
final class NodeProperties {
    private static final String[] SELECTOR_FIELDS = {"id", "idHex", "fullId", "bounds", "depth", "desc", "className",
            "packageName", "text", "drawingOrder", "accessibilityFocused", "checked", "checkable",
            "clickable", "contextClickable", "dismissable", "editable", "enabled", "focusable",
            "focused", "visibleToUser", "indexInParent", "longClickable", "row", "rowCount",
            "rowSpan", "column", "columnCount", "columnSpan", "selected", "scrollable"};
    private static final String[] INSPECTION_FIELDS = {"windowId", "reportedChildCount",
            "hintText", "paneTitle", "stateDescription", "actionLabels", "accessibilityDataSensitive", "truncated"};
    private static final Map<String, Field> FIELDS = new LinkedHashMap<>();

    static {
        Arrays.sort(SELECTOR_FIELDS);
        try {
            for (String[] names : new String[][]{SELECTOR_FIELDS, INSPECTION_FIELDS}) {
                for (String name : names) {
                    Field field = NodeInfo.class.getDeclaredField(name);
                    field.setAccessible(true);
                    FIELDS.put(name, field);
                }
            }
        } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }

    static boolean isSelectorProperty(String name) {
        return !name.equals("idHex") && Arrays.binarySearch(SELECTOR_FIELDS, name) >= 0;
    }

    static Map<String, Object> read(NodeInfo node) {
        Map<String, Object> values = new LinkedHashMap<>();
        try {
            for (Map.Entry<String, Field> entry : FIELDS.entrySet()) {
                String name = entry.getKey();
                Object value = name.equals("idHex") ? node.getIdHex() : entry.getValue().get(node);
                if (name.equals("truncated") && Boolean.FALSE.equals(value)) continue;
                if ((name.equals("windowId") || name.equals("reportedChildCount")) && (Integer) value < 0) continue;
                values.put(name, value);
            }
        } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
        return values;
    }

    static Map<String, Object> readForDisplay(NodeInfo node) {
        Map<String, Object> values = read(node);
        values.put("boundsInParent", NodeInfo.Companion.boundsToString(node.getBoundsInParent()));
        values.put("sizeOnScreen", node.getBoundsInScreen().width() + " × " + node.getBoundsInScreen().height() + " px");
        values.put("capturedChildCount", node.getChildren().size());
        NodeInfo root = node;
        while (root.getParent() != null) root = root.getParent();
        values.put("truncated", root.getTruncated());
        return values;
    }

    static void restore(NodeInfo node, Map<String, Object> values) {
        try {
            for (Map.Entry<String, Field> entry : FIELDS.entrySet()) {
                String name = entry.getKey();
                if (!values.containsKey(name)) continue;
                Field field = entry.getValue();
                Object value = values.get(name);
                if (field.getType() == int.class) {
                    if (!(value instanceof Number)) throw new IllegalArgumentException("无效整数属性: " + name);
                    double number = ((Number) value).doubleValue();
                    if (!Double.isFinite(number) || number != (int) number)
                        throw new IllegalArgumentException("无效整数属性: " + name);
                    field.setInt(node, (int) number);
                } else if (field.getType() == boolean.class) {
                    if (!(value instanceof Boolean)) throw new IllegalArgumentException("无效布尔属性: " + name);
                    field.setBoolean(node, (Boolean) value);
                } else if (field.getType() == Boolean.class) {
                    if (value != null && !(value instanceof Boolean))
                        throw new IllegalArgumentException("无效布尔属性: " + name);
                    field.set(node, value);
                } else {
                    if (value != null && !(value instanceof String))
                        throw new IllegalArgumentException("无效文本属性: " + name);
                    if (value != null || (!name.equals("text") && !name.equals("bounds"))) field.set(node, value);
                }
            }
            node.setIdHex((String) values.get("idHex"));
        } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }
}
