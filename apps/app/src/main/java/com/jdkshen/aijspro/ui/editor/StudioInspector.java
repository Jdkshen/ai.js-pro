package com.jdkshen.aijspro.ui.editor;

import com.jdkshen.aijspro.R;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import androidx.appcompat.widget.SwitchCompat;
import android.widget.TextView;

import com.jdkshen.aijspro.theme.AppThemePalette;
import com.jdkshen.aijspro.ui.editor.StudioDesign.Layer;
import com.stardust.autojs.core.ui.inflater.util.LinearGradientSpec;
import com.stardust.autojs.core.ui.inflater.util.StudioImageSpec;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** Keep field state local until the entire property edit can be applied as one undo step. */
final class StudioInspector {
    private interface Field { void read(JSONObject props) throws JSONException; }

    private final StudioDesign design;
    private final Layer layer;
    private final JSONObject node;
    private final AppThemePalette colors;
    private final Dialog dialog;
    private final Context context;
    private final List<Field> fields = new ArrayList<>();
    private final LinearLayout content;
    private final TextView error;

    static void show(Activity host, AppThemePalette colors, StudioDesign design, Runnable onSuccess) {
        new StudioInspector(host, colors, design).open(onSuccess);
    }

    private StudioInspector(Activity host, AppThemePalette colors, StudioDesign design) {
        this.design = design;
        this.layer = design.selected;
        this.node = layer.node;
        this.colors = colors;
        dialog = new Dialog(host, colors.isDark ? android.R.style.Theme_Material_Dialog_NoActionBar
                : android.R.style.Theme_Material_Light_Dialog_NoActionBar);
        context = dialog.getContext();
        content = column();
        error = label("", 13, colors.danger);
        error.setVisibility(View.GONE);
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    }

    private void open(Runnable done) {
        LinearLayout root = column();
        root.setBackground(shape(colors.windowBackground, 24));
        root.setPadding(dp(16), dp(16), dp(16), dp(12));
        LinearLayout heading = row();
        TextView title = label(StudioDesign.title(layer.type) + "属性", 19, colors.textPrimary);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        TextView id = label("#" + layer.id, 13, colors.textSecondary);
        id.setGravity(Gravity.END);
        id.setSingleLine();
        id.setEllipsize(TextUtils.TruncateAt.END);
        heading.addView(title);
        heading.addView(id, weight(8));
        root.addView(heading);

        ScrollView scroll = new ScrollView(context);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.addView(content);
        content.setPadding(0, 0, 0, dp(4));
        root.addView(scroll, new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, 1f));
        buildFields();
        root.addView(error, gap(6));

        LinearLayout buttons = row();
        buttons.addView(chip("取消", colors.surfaceSecondary, colors.textPrimary, v -> dialog.dismiss()), weight(0));
        buttons.addView(chip("应用", colors.fabBackground, colors.fabForeground, v -> apply(done)), weight(10));
        root.addView(buttons, gap(10));
        root.setFocusableInTouchMode(true);
        root.requestFocus();
        dialog.setContentView(root);
        Window window = dialog.getWindow();
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dialog.show();
        int width = context.getResources().getDisplayMetrics().widthPixels;
        window.setLayout(Math.min(dp(480), width - dp(24)), WRAP_CONTENT);
    }

    private void apply(Runnable done) {
        error.setVisibility(View.GONE);
        JSONObject props = new JSONObject();
        try {
            if (design.selected != layer) throw new IllegalArgumentException("选中控件已变化，请重新打开属性");
            for (Field field : fields) field.read(props);
            if (props.length() > 0) design.update(design.selected, props);
        } catch (JSONException | IllegalArgumentException e) {
            error.setText(e.getMessage());
            error.setVisibility(View.VISIBLE);
            return;
        }
        dialog.dismiss();
        if (props.length() > 0) done.run();
    }

    private void buildFields() {
        String type = layer.type;
        boolean page = layer.parent == null;
        boolean button = type.equals("button") || type.equals("materialButton") || type.equals("fab");
        boolean meter = type.equals("slider") || type.equals("progress");
        boolean image = type.equals("image");
        boolean toggle = type.equals("switch") || type.equals("checkbox");
        boolean text = button || toggle || type.equals("text") || type.equals("input");
        if (page || text || image || meter) {
            LinearLayout panel = section("内容");
            if (meter) number(panel, "value", "进度  ·  %", 0, 0, 100);
            else {
                String field = page ? "name" : "text";
                String caption = page ? "页面名称" : image ? "图片资源名或绝对路径"
                        : type.equals("input") ? "输入提示" : button ? "按钮文案" : "文字";
                EditText edit = input(panel, caption, node.optString(field, ""), !page && !image);
                if (image) edit.setHint("ic_launcher 或 /sdcard/image.png");
                fields.add(props -> {
                    String value = edit.getText().toString();
                    if (image || page) value = value.trim();
                    if (page && value.isEmpty()) throw invalid(edit, "请填写页面名称");
                    if (value.length() > StudioDocument.MAX_TEXT) throw invalid(edit, caption + "不能超过 512 个字符");
                    if (!value.equals(node.optString(field, ""))) props.put(field, value);
                });
            }
            if (toggle) toggle(panel, "checked", "默认选中");
            if (type.equals("input")) {
                String original = node.optString("value", "");
                EditText initial = input(panel, "初始文字", original, false);
                initial.setHint("留空显示输入提示，请勿填写真实密码");
                if (node.optBoolean("password"))
                    initial.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance());
                fields.add(props -> {
                    String value = initial.getText().toString();
                    if (value.length() > StudioDocument.MAX_TEXT) throw invalid(initial, "初始文字不能超过 512 个字符");
                    if (!value.equals(original)) props.put("value", value);
                });
                toggle(panel, "password", "隐藏输入内容");
            }
        }
        if (!page) action(section("点击动作"));

        LinearLayout position = section(page ? "页面尺寸  ·  dp" : "位置与尺寸  ·  dp");
        if (!page && !layer.parent.flow())
            pair(position, "x", "横坐标 X", 0, 0, 2400, "y", "纵坐标 Y", 0, 0, 2400);
        pair(position, "width", "宽度", 0, page ? 240 : 8, page ? 800 : 2400,
                "height", "高度", 0, page ? 240 : 8, 2400);
        if (!page && layer.parent.flow()) {
            boolean row = "row".equals(layer.parent.node.optString("layout"));
            number(position, "weight", row ? "等分宽度 · 权重，0 为固定宽" : "等分高度 · 权重，0 为固定高",
                    0, 0, 100);
        }
        if (!page && !"row".equals(layer.parent.node.optString("layout"))) toggle(position,"fillWidth","填满可用宽度");
        if (layer.children()!=null || text || type.equals("slider")) toggle(position, "autoHeight", "根据内容调整高度");
        if (!page) toggle(position, "allowOverlap", "允许有意叠放");
        if (layer.children()!=null) {
            if (page) choices(section("容器宽度变化时"), "fitMode",
                    new String[]{"auto", "proportional", "width"},
                    new String[]{"自动", "等比缩放", "宽度重排"}, "auto");
            LinearLayout flow = section("子控件排列");
            choices(flow, "layout", new String[]{"absolute","row","column"},
                    new String[]{"自由","横排","竖排"}, "absolute");
            if (page) pair(flow, "gap", "间距 · dp", 0, 0, 96, "padding", "内边距 · dp", 0, 0, 96);
            else number(flow, "gap", "间距 · dp", 0, 0, 96);
            toggle(flow, "scroll", "内容超出时纵向滚动");
        }

        if (text) {
            LinearLayout font = section("文字样式");
            LinearLayout line = row();
            font.addView(line, gap(8));
            LinearLayout size = column();
            line.addView(size, weight(0));
            number(size, "size", "字号  ·  sp", 16, 10, 48);
            LinearLayout bold = column();
            line.addView(bold, weight(12));
            toggle(bold, "bold", "粗体");
            align(font, button ? "center" : "start");
            if (type.equals("text")) {
                number(font, "maxLines", "最多行数 · 0 随高度，2 为两行", 0, 0, 64);
                choices(font, "ellipsize", new String[]{"end", "none"},
                        new String[]{"末尾省略", "直接截断"}, "end");
            }
            color(font, "color", "文字颜色", button ?
                    StudioExporter.buttonForeground(layer.resolved.optString("background","#2962FF")) : "#192333");
        }
        LinearLayout style = section("外观");
        String bg = button ? "#2962FF" : type.equals("card") ? "#FFFFFF"
                : type.equals("divider") ? "#D4D9E2" : "";
        if (meter) color(style, "color", "进度颜色", "#2962FF");
        if (type.equals("image")) color(style,"color","图标着色","");
        color(style, "background", "背景颜色或线性渐变", bg);
        imageBackground(style);
        if (!type.equals("divider")) insets(style);
        if (page) return;
        int radius = type.equals("fab") ? Math.min(200, Math.min(layer.w(), layer.h()) / 2)
                : button ? 12 : type.equals("card") ? 16 : 0;
        if (type.equals("divider")) number(style, "radius", "圆角  ·  dp", radius, 0, 200);
        else pair(style, "padding", "内边距  ·  dp", 0, 0, 96, "radius", "圆角  ·  dp", radius, 0, 200);
        number(style, "alpha", "不透明度  ·  %", 100, 0, 100);
    }

    private void imageBackground(LinearLayout parent) {
        boolean inline=StudioBackground.inline(node);
        String original=StudioBackground.source(node);
        EditText file=input(parent,"背景图片 · 留空移除",original,false);
        file.setHint("ic_launcher 或 /sdcard/cover.png");
        choices(parent,"backgroundScale",new String[]{"cover","contain","stretch"},
                new String[]{"裁切填满","完整显示","拉伸"},"cover");
        fields.add(props -> {
            String next=file.getText().toString().trim();
            if (!next.isEmpty() && !StudioImageSpec.valid(next))
                throw invalid(file,"请使用本地图片路径或资源名");
            if (next.isEmpty()) {
                if (node.has("backgroundScale")) props.put("backgroundScale",JSONObject.NULL);
                else props.remove("backgroundScale");
                if (node.has("backgroundImage")) props.put("backgroundImage",JSONObject.NULL);
            } else if (!next.equals(original) || inline && props.has("background")) {
                props.put("backgroundImage",next);
            }
            if ((inline && !next.equals(original) && !props.has("background"))
                    || (layer.parent==null && next.isEmpty() && !node.has("background")
                    && !node.has("gradient") && !props.has("background")))
                props.put("background",layer.parent==null?"#FFFFFF":JSONObject.NULL);
        });
    }

    private void insets(LinearLayout parent) {
        LinearLayout panel = column();
        boolean expanded = layer.insets.custom;
        panel.setVisibility(expanded ? View.VISIBLE : View.GONE);
        Button show = chip(expanded ? "收起四向内边距" : "分别设置四向内边距",
                colors.surfaceSecondary, colors.textPrimary, v -> {
            boolean open = panel.getVisibility() != View.VISIBLE;
            panel.setVisibility(open ? View.VISIBLE : View.GONE);
            ((Button)v).setText(open ? "收起四向内边距" : "分别设置四向内边距");
        });
        parent.addView(show, gap(10));
        parent.addView(panel);
        pair(panel, "paddingLeft", "左 · dp", 0, 0, 96, "paddingRight", "右 · dp", 0, 0, 96);
        pair(panel, "paddingTop", "上 · dp", 0, 0, 96, "paddingBottom", "下 · dp", 0, 0, 96);
    }

    private void pair(LinearLayout parent, String keyA, String labelA, int valA, int minA, int maxA,
            String keyB, String labelB, int valB, int minB, int maxB) {
        LinearLayout row = row(), a = column(), b = column();
        parent.addView(row, gap(4));
        row.addView(a, weight(0));
        row.addView(b, weight(10));
        number(a, keyA, labelA, valA, minA, maxA);
        number(b, keyB, labelB, valB, minB, maxB);
    }

    private void number(LinearLayout parent, String key, String caption, int fallback, int min, int max) {
        int original = node.optInt(key, fallback);
        boolean side = key.startsWith("padding") && !"padding".equals(key);
        EditText field = input(parent, caption, side && !node.has(key) ? "" : String.valueOf(original), false);
        field.setInputType(InputType.TYPE_CLASS_NUMBER);
        field.setHint(side ? "沿用内边距" : min + "–" + max);
        fields.add(props -> {
            String input = field.getText().toString().trim();
            if (side && input.isEmpty()) {
                if (node.has(key)) props.put(key, JSONObject.NULL);
                return;
            }
            int value;
            try { value = Integer.parseInt(input); }
            catch (NumberFormatException e) { throw invalid(field, caption + "需要整数"); }
            if (value < min || value > max) throw invalid(field, caption + "范围为 " + min + "–" + max);
            if (value != original || (side && !node.has(key))) {
                if (value == 0 && ("weight".equals(key) || "maxLines".equals(key))) props.put(key, JSONObject.NULL);
                else props.put(key, value);
            }
        });
    }

    private void toggle(LinearLayout parent, String key, String caption) {
        SwitchCompat toggle = new SwitchCompat(new android.view.ContextThemeWrapper(context,
                colors.isDark ? androidx.appcompat.R.style.Theme_AppCompat : androidx.appcompat.R.style.Theme_AppCompat_Light));
        toggle.setText(caption);
        toggle.setTextColor(colors.textPrimary);
        toggle.setTextSize(15);
        toggle.setMinHeight(dp(48));
        toggle.setChecked(node.optBoolean(key));
        int[][] states = {{android.R.attr.state_checked}, {}};
        toggle.setThumbTintList(new ColorStateList(states, new int[]{colors.accent, colors.textSecondary}));
        toggle.setTrackTintList(new ColorStateList(states, new int[]{colors.accentMuted, colors.divider}));
        parent.addView(toggle, gap(8));
        fields.add(props -> {
            if (node.optBoolean(key) != toggle.isChecked()) props.put(key, toggle.isChecked());
        });
    }

    private void align(LinearLayout parent, String fallback) {
        choices(parent, "align", new String[]{"start", "center", "end"},
                new String[]{"居左", "居中", "居右"}, fallback);
    }

    private void choices(LinearLayout parent, String field, String[] keys, String[] names, String fallback) {
        String original = node.optString(field, fallback);
        String[] current = {original};
        LinearLayout row = row();
        parent.addView(row, gap(10));
        for (int index = 0; index < keys.length; index++) {
            String key = keys[index];
            row.addView(chip(names[index], colors.surfaceSecondary, colors.textPrimary, v -> {
                current[0] = key;
                markAlignment(row, keys, key);
            }), weight(index == 0 ? 0 : 6));
        }
        markAlignment(row, keys, original);
        fields.add(props -> { if (!original.equals(current[0])) props.put(field, current[0]); });
    }

    private void markAlignment(LinearLayout row, String[] keys, String selected) {
        for (int i = 0; i < keys.length; i++) {
            Button choice = (Button) row.getChildAt(i);
            boolean active = selected.equals(keys[i]);
            choice.setSelected(active);
            choice.setTextColor(active ? colors.fabForeground : colors.textPrimary);
            choice.setBackground(ripple(active ? colors.fabBackground : colors.surfaceSecondary));
        }
    }

    private void color(LinearLayout parent, String key, String caption, String fallback) {
        boolean background = key.equals("background");
        String original = background ? (StudioBackground.inline(node)?"":StudioGradient.background(node, "")) : node.optString(key, "");
        EditText edit = input(parent, caption, original, false);
        edit.setHint(fallback.isEmpty() ? "透明 · #RRGGBB" : "默认 " + fallback);
        JSONObject theme = design.doc.optJSONObject("theme");
        if (background) {
            parent.addView(chip("线性渐变", colors.surfaceSecondary, colors.textPrimary, v -> {
                if (!LinearGradientSpec.matches(edit.getText().toString().trim()))
                    edit.setText(R.string.host_gradient_default);
                edit.requestFocus();
                edit.setSelection(edit.length());
            }), gap(4));
        }
        if (theme != null && theme.length() > 0) {
            String[] tokens = new String[theme.length()];
            java.util.Iterator<String> names = theme.keys();
            for (int i=0; i<tokens.length; i++) tokens[i] = "$" + names.next();
            java.util.Arrays.sort(tokens);
            parent.addView(chip("使用主题色", colors.surfaceSecondary, colors.textPrimary, v ->
                    new AlertDialog.Builder(context).setTitle("主题色").setItems(tokens,
                            (d,i) -> edit.setText(tokens[i])).show()), gap(4));
        }
        LinearLayout row = row();
        parent.addView(row, gap(4));
        String[] swatches = {"#192333", "#FFFFFF", "#2962FF", "#7651CF", "#048574", "#DB4356"};
        for (String value : swatches) {
            TextView circle = label("", 12, colors.textPrimary);
            circle.setContentDescription(caption + " " + value);
            circle.setGravity(Gravity.CENTER);
            GradientDrawable dot = shape(Color.parseColor(value), 18);
            dot.setSize(dp(25), dp(25));
            dot.setStroke(dp(1), colors.divider);
            circle.setCompoundDrawablesWithIntrinsicBounds(null, dot, null, null);
            circle.setPadding(0, dp(9), 0, 0);
            circle.setMinHeight(dp(44));
            circle.setFocusable(true);
            circle.setBackground(ripple(Color.TRANSPARENT));
            circle.setOnClickListener(v -> {
                edit.setText(value);
                edit.setSelection(value.length());
                edit.setError(null);
            });
            row.addView(circle, weight(0));
        }
        if (layer.parent != null) {
            Button reset = chip("默认", colors.surfaceSecondary, colors.textSecondary, v -> {
                edit.setText("");
                edit.setError(null);
            });
            reset.setTextSize(13);
            row.addView(reset);
        }
        fields.add(props -> {
            String next = edit.getText().toString().trim();
            if (next.equals(original)) return;
            if (background && node.has("gradient")) props.put("gradient", JSONObject.NULL);
            if (background && LinearGradientSpec.matches(next)) {
                try { StudioGradient.resolve(next, theme); }
                catch (IllegalArgumentException ex) { throw invalid(edit, ex.getMessage()); }
                props.put(key, next);
                return;
            }
            if (next.startsWith("$")) {
                if (theme == null || !theme.has(next.substring(1))) throw invalid(edit, "找不到主题色 " + next);
                if (!next.equals(original)) props.put(key, next);
                return;
            }
            next = next.toUpperCase(Locale.ROOT);
            if (next.isEmpty() && layer.parent != null) {
                if (node.has(key)) props.put(key, JSONObject.NULL);
                return;
            }
            if (next.matches("[0-9A-F]{6}")) next = "#" + next;
            if (!next.matches("#[0-9A-F]{6}")) throw invalid(edit, caption + "请使用 #RRGGBB");
            if (!next.equalsIgnoreCase(original)) props.put(key, next);
        });
    }

    private void action(LinearLayout panel) {
        JSONObject old = node.optJSONObject("action");
        String[] keys = {"none", "page", "setText", "close"};
        String[] names = {"不绑定", "跳转页面", "修改文本", "关闭界面"};
        String original = old == null ? "none" : old.optString("type");
        String oldTarget = old == null ? "" : old.optString("target", "");
        String oldValue = old == null ? "" : old.optString("value", "");
        List<Layer> texts = new ArrayList<>();
        for (Layer candidate : design.layers) {
            if (candidate.page == layer.page && candidate.type.equals("text")) texts.add(candidate);
        }
        int[] mode = {0};
        for (int i = 0; i < keys.length; i++) if (keys[i].equals(original)) mode[0] = i;
        Layer[] destinations = new Layer[3];
        for (Layer page : design.pages) {
            if (destinations[1] == null || destinations[1] == layer.page) destinations[1] = page;
            if (page.id.equals(oldTarget)) { destinations[1] = page; break; }
        }
        for (Layer text : texts) {
            if (destinations[2] == null || text.id.equals(oldTarget)) destinations[2] = text;
        }
        Button event = chip("", colors.surfaceSecondary, colors.textPrimary, null);
        Button target = chip("", colors.surfaceSecondary, colors.textPrimary, null);
        panel.addView(event, gap(10));
        panel.addView(target, gap(8));
        LinearLayout result = column();
        panel.addView(result);
        EditText value = input(result, "点击后显示", original.equals("setText") ? oldValue : "已点击控件", true);
        Runnable showMode = () -> {
            event.setText(context.getString(R.string.host_event_mode, names[mode[0]]));
            boolean needsTarget = mode[0] == 1 || mode[0] == 2;
            target.setVisibility(needsTarget ? View.VISIBLE : View.GONE);
            result.setVisibility(mode[0] == 2 ? View.VISIBLE : View.GONE);
            if (!needsTarget) return;
            Layer selected = destinations[mode[0]];
            target.setEnabled(selected != null);
            target.setText(selected == null ? "请先在本页添加文本控件" : reference(selected) + "  ﹀");
        };
        event.setOnClickListener(v -> choose("点击控件时", names, i -> {
            mode[0] = i;
            showMode.run();
        }));
        target.setOnClickListener(v -> {
            List<Layer> options = mode[0] == 1 ? design.pages : texts;
            String[] entries = new String[options.size()];
            for (int i = 0; i < options.size(); i++) entries[i] = reference(options.get(i));
            choose(mode[0] == 1 ? "跳转至" : "要修改的文本", entries, i -> {
                destinations[mode[0]] = options.get(i);
                showMode.run();
            });
        });
        showMode.run();
        fields.add(props -> {
            String kind = keys[mode[0]];
            if (mode[0] == 0) {
                if (old != null) props.put("action", JSONObject.NULL);
                return;
            }
            JSONObject changed = StudioDesign.obj("type", kind);
            String targetId = "", label = "";
            if (mode[0] == 1 || mode[0] == 2) {
                Layer dest = destinations[mode[0]];
                if (dest == null) throw new IllegalArgumentException("请先添加本页文本，或选择其他点击动作");
                targetId = dest.id;
                changed.put("target", targetId);
                if (mode[0] == 2) {
                    label = value.getText().toString();
                    if (label.length() > StudioDocument.MAX_TEXT) throw invalid(value, "点击后显示的内容不能超过 512 个字符");
                    changed.put("value", label);
                }
            }
            if (!kind.equals(original) || !oldTarget.equals(targetId) || !oldValue.equals(label))
                props.put("action", changed);
        });
    }

    private String reference(Layer other) {
        String text = other.node.optString(other.parent == null ? "name" : "text", "").replace('\n', ' ').trim();
        if (text.length() > 20) text = text.substring(0, Character.isHighSurrogate(text.charAt(19)) ? 19 : 20) + "…";
        return text.isEmpty() ? "#" + other.id : text + "  ·  #" + other.id;
    }

    private interface Choose { void pick(int index); }

    private void choose(String title, String[] options, Choose onPick) {
        new AlertDialog.Builder(context, colors.isDark ? AlertDialog.THEME_DEVICE_DEFAULT_DARK
                : AlertDialog.THEME_DEVICE_DEFAULT_LIGHT).setTitle(title)
                .setItems(options, (d, i) -> onPick.pick(i)).setNegativeButton("取消", null).show();
    }

    private IllegalArgumentException invalid(EditText input, String message) {
        input.requestFocus();
        input.setError(message);
        return new IllegalArgumentException(message);
    }

    private LinearLayout section(String caption) {
        LinearLayout panel = column();
        panel.setPadding(dp(12), dp(12), dp(12), dp(12));
        panel.setBackground(shape(colors.surfacePrimary, 16));
        TextView label = label(caption, 14, colors.accent);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        panel.addView(label);
        content.addView(panel, gap(12));
        return panel;
    }

    private EditText input(LinearLayout parent, String caption, String initial, boolean multiline) {
        parent.addView(label(caption, 13, colors.textSecondary), gap(6));
        EditText input = new EditText(context);
        input.setTextSize(15);
        input.setTextColor(colors.textPrimary);
        input.setHintTextColor(colors.textSecondary);
        input.setSingleLine(!multiline);
        if (multiline) input.setMaxLines(4);
        input.setText(initial);
        input.setContentDescription(caption);
        input.setSelectAllOnFocus(!multiline);
        input.setMinHeight(dp(44));
        input.setPadding(dp(10), dp(8), dp(10), dp(8));
        input.setBackground(shape(colors.surfaceSecondary, 11));
        input.setOnFocusChangeListener((v, focused) -> {
            GradientDrawable bg = shape(colors.surfaceSecondary, 11);
            if (focused) bg.setStroke(dp(1), colors.accent);
            input.setBackground(bg);
        });
        parent.addView(input, gap(4));
        return input;
    }

    private Button chip(String title, int fill, int ink, View.OnClickListener tap) {
        Button button = new Button(context);
        button.setText(title);
        button.setAllCaps(false);
        button.setTextColor(ink);
        button.setTextSize(15);
        button.setStateListAnimator(null);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(dp(44));
        button.setPadding(dp(10), dp(6), dp(10), dp(6));
        button.setBackground(ripple(fill));
        button.setMaxLines(2);
        button.setEllipsize(TextUtils.TruncateAt.END);
        button.setOnClickListener(tap);
        return button;
    }

    private TextView label(String title, int size, int color) {
        TextView text = new TextView(context);
        text.setText(title);
        text.setTextSize(size);
        text.setTextColor(color);
        return text;
    }

    private GradientDrawable shape(int fill, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private RippleDrawable ripple(int fill) {
        return new RippleDrawable(ColorStateList.valueOf(colors.accentMuted), shape(fill, 12), shape(Color.WHITE, 12));
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private LinearLayout.LayoutParams gap(int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
        p.topMargin = dp(top);
        return p;
    }

    private LinearLayout.LayoutParams weight(int start) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, WRAP_CONTENT, 1);
        p.setMarginStart(dp(start));
        return p;
    }

    private int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
