package com.jdkshen.xiangqi.plugin;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.text.DateFormat;
import java.util.Date;
import java.util.Locale;

/** AI.js Pro engine companion page. Examples are independent, bundled assets. */
public final class UsageActivity extends Activity {
    private static final String LOAD_CODE = "var xq = $plugins.load(\"com.jdkshen.xiangqi.plugin\");";
    static final String USAGE_PAGE_REVISION = "usage-page-r8-autojs-pro";
    private int page = 0;
    private int exampleRuntime = 0; // AI.js QuickJS, AI.js Node.js, Auto.js Pro Rhino
    private boolean codeExpanded;
    private String selectedStyle = "balanced", selectedDraw = "avoid";
    private boolean pageBuilt, resumed;
    private int[] pageScroll = new int[3];
    private boolean dark;
    private int background, surface, text, muted, border, accent, soft;
    private LinearLayout content;
    private ScrollView scroll;
    private TextView[] tabs;
    private TextView batteryValue, batteryBadge, batteryUpdated;
    private final Handler refreshHandler = new Handler(Looper.getMainLooper());
    private final Runnable refreshTemperature = new Runnable() {
        @Override public void run() {
            if (!resumed || page != 1) return;
            updateBattery();
            refreshHandler.postDelayed(this, 5000);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        selectedStyle = getPreferences(MODE_PRIVATE).getString("style", "balanced");
        selectedDraw = getPreferences(MODE_PRIVATE).getString("drawPolicy", "avoid");
        if (state != null) {
            page = Math.max(0, Math.min(2, state.getInt("page", 0)));
            exampleRuntime = Math.max(0, Math.min(2, state.getInt("exampleRuntime", 0)));
            codeExpanded = state.getBoolean("codeExpanded", false);
            int[] savedScroll = state.getIntArray("pageScroll");
            if (savedScroll != null && savedScroll.length == 3) pageScroll = savedScroll;
        }
        setTitle("象棋引擎 · AI.js Pro");
        dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        background = color(dark ? "#101B18" : "#F4F6F1");
        surface = color(dark ? "#1B2A24" : "#FFFFFF");
        text = color(dark ? "#E8F1EA" : "#182B23");
        muted = color(dark ? "#A6B8AD" : "#53665A");
        border = color(dark ? "#30443A" : "#DFE7DE");
        accent = color(dark ? "#A5D8B2" : "#235D44");
        soft = color(dark ? "#293E32" : "#E7EEE3");
        getWindow().setStatusBarColor(background);
        getWindow().setNavigationBarColor(background);
        int flags = 0;
        if (!dark && Build.VERSION.SDK_INT >= 23) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (!dark && Build.VERSION.SDK_INT >= 26) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        getWindow().getDecorView().setSystemUiVisibility(flags);
        buildShell();
        showPage(page);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putInt("page", page);
        state.putInt("exampleRuntime", exampleRuntime);
        state.putBoolean("codeExpanded", codeExpanded);
        if (scroll != null) pageScroll[page] = scroll.getScrollY();
        state.putIntArray("pageScroll", pageScroll);
        super.onSaveInstanceState(state);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (page == 1) updateBattery();
        scheduleBatteryRefresh();
    }

    @Override protected void onPause() {
        resumed = false;
        refreshHandler.removeCallbacks(refreshTemperature);
        super.onPause();
    }

    private void scheduleBatteryRefresh() {
        refreshHandler.removeCallbacks(refreshTemperature);
        if (resumed && page == 1) refreshHandler.postDelayed(refreshTemperature, 5000);
    }

    private void buildShell() {
        LinearLayout root = column();
        root.setBackgroundColor(background);
        LinearLayout header = row();
        header.setPadding(dp(20), dp(14), dp(20), dp(12));
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout brand = column();
        brand.addView(title("象棋引擎", 21));
        TextView host = label("AI.js Pro / Auto.js Pro · 本地计算", 11, muted, false);
        host.setPadding(0, dp(3), 0, 0);
        brand.addView(host);
        header.addView(brand, weighted());
        header.addView(pill("v" + versionText(), accent, soft));
        root.addView(header);

        LinearLayout segments = row();
        segments.setPadding(dp(4), dp(4), dp(4), dp(4));
        segments.setBackground(round(soft, 16, 0));
        tabs = new TextView[3];
        String[] names = {"概览", "温控", "接入"};
        for (int i = 0; i < names.length; i++) {
            final int target = i;
            tabs[i] = action(names[i], false, () -> showPage(target));
            tabs[i].setMinHeight(dp(48));
            segments.addView(tabs[i], weighted());
        }
        LinearLayout.LayoutParams segmentParams = matchWrap();
        segmentParams.setMargins(dp(20), 0, dp(20), 0);
        root.addView(segments, segmentParams);

        scroll = new ScrollView(this);
        scroll.setFillViewport(false);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        FrameLayout holder = new FrameLayout(this);
        content = column();
        content.setPadding(dp(20), dp(16), dp(20), dp(24));
        FrameLayout.LayoutParams bodyParams = new FrameLayout.LayoutParams(
                Math.min(getResources().getDisplayMetrics().widthPixels, dp(640)),
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL);
        holder.addView(content, bodyParams);
        scroll.addView(holder);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);
    }

    private void showPage(int target) {
        if (pageBuilt) pageScroll[page] = scroll.getScrollY();
        page = target;
        pageBuilt = true;
        batteryValue = batteryBadge = batteryUpdated = null;
        content.removeAllViews();
        for (int i = 0; i < tabs.length; i++) {
            boolean selected = i == page;
            tabs[i].setBackground(buttonBackground(selected ? surface : Color.TRANSPARENT, 12));
            tabs[i].setTextColor(selected ? accent : muted);
            tabs[i].setSelected(selected);
            tabs[i].setContentDescription(new String[]{"概览", "温控", "接入"}[i]
                    + "，第 " + (i + 1) + " 个标签，共 3 个" + (selected ? "，已选择" : ""));
        }
        if (page == 0) overview();
        else if (page == 1) thermal();
        else integration();
        scroll.post(() -> scroll.scrollTo(0, pageScroll[target]));
        scheduleBatteryRefresh();
    }

    private void overview() {
        boolean available = NativeEngine.isAvailable();
        LinearLayout hero = column();
        hero.setPadding(dp(18), dp(18), dp(18), dp(18));
        GradientDrawable heroBackground = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{color("#163F31"), color("#2F644C")});
        heroBackground.setCornerRadius(dp(20));
        hero.setBackground(heroBackground);
        hero.addView(label("PIKAFISH ENGINE", 10, color("#C4DFC9"), true));
        LinearLayout heroRow = row();
        heroRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout heroText = column();
        TextView headline = label(available ? "本地算棋，\n随时就绪。" : "引擎未就绪，\n检查后再试。", 25, Color.WHITE, true);
        headline.setLineSpacing(dp(1), 1f);
        if (Build.VERSION.SDK_INT >= 28) headline.setAccessibilityHeading(true);
        heroText.addView(headline);
        TextView description = label("原生引擎与模型，离线可用", 12, color("#D4E6D8"), false);
        description.setPadding(0, dp(6), 0, 0);
        heroText.addView(description);
        heroRow.addView(heroText, weighted());
        ChessMark mark = new ChessMark(this);
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams markParams = new LinearLayout.LayoutParams(dp(64), dp(80));
        markParams.leftMargin = dp(10);
        heroRow.addView(mark, markParams);
        hero.addView(heroRow, topMargin(10));
        TextView readiness = label(available ? "原生库可加载  ·  ARM64 / NNUE / UCI" : "原生库未就绪  ·  请检查安装", 11,
                color(available ? "#C4DFC9" : "#FFE0B2"), true);
        readiness.setPadding(0, dp(14), 0, 0);
        hero.addView(readiness);
        content.addView(hero, matchWrap());

        section("引擎状态", null);
        LinearLayout status = card();
        String variant = !available ? "未加载" : "armv8-dotprod".equals(NativeEngine.variant())
                ? "dotprod 优化版" : "通用版";
        detail(status, "同步计算", variant, available);
        divider(status);
        detail(status, "原生温控", "策略已启用", false);
        if (!available) {
            paragraph(status, NativeEngine.restartRequired() ? "请结束正在使用的宿主进程后重新打开，再加载插件。"
                    : "请使用 ARM64 设备，并确认已安装完整插件。", 12);
            addButton(status, "查看加载原因", false,
                    () -> showText("原生库加载信息", NativeEngine.loadError(), false));
        }
        content.addView(status, matchWrap());
        addButton(content, "查看接入示例  →", true, () -> showPage(2));
        LinearLayout shortcuts = row();
        shortcuts.addView(action("复制加载代码", false,
                () -> copy(LOAD_CODE, "同步加载代码已复制")), weighted());
        LinearLayout.LayoutParams right = weighted();
        right.leftMargin = dp(10);
        shortcuts.addView(action("温控详情", false, () -> showPage(1)), right);
        content.addView(shortcuts, topMargin(10));
        TextView footer = label("在 AI.js Pro 或 Auto.js Pro 中运行对应示例", 12, muted, false);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(0, dp(16), 0, 0);
        content.addView(footer);
    }

    private void thermal() {
        heading("温控状态", "原生保护默认开启，计算负载随热状态调整。");
        LinearLayout battery = card();
        battery.addView(label("电池温度参考值", 13, muted, false));
        batteryValue = label("—", 38, text, true);
        batteryValue.setPadding(0, dp(6), 0, dp(6));
        battery.addView(batteryValue);
        batteryBadge = pill("读取中", accent, soft);
        LinearLayout badgeRow = row();
        badgeRow.addView(batteryBadge);
        battery.addView(badgeRow);
        batteryUpdated = label("", 11, muted, false);
        batteryUpdated.setPadding(0, dp(12), 0, 0);
        battery.addView(batteryUpdated);
        addButton(battery, "立即刷新读数", false, () -> {
            updateBattery();
            if (batteryValue != null) batteryValue.announceForAccessibility(
                    "电池温度 " + batteryValue.getText() + "，" + batteryBadge.getText());
        });
        paragraph(battery, "电池温度不代表 CPU 温度。引擎还会参考系统热状态，采用更严格的保护。", 12);
        content.addView(battery, matchWrap());
        updateBattery();

        section("默认保护阈值", "以下为电池温度触发规则，并非引擎当前档位。");
        LinearLayout policy = card();
        policyRow(policy, "≥40℃", "温热", "后台最多 1 线程、3 秒", "#8B6518");
        divider(policy);
        policyRow(policy, "≥43℃", "过热", "前台最多 1 线程、4 秒；停止后台思考", "#9D5527");
        divider(policy);
        policyRow(policy, "≥46℃", "暂停", "停止计算，等待持续降温", "#A2453E");
        content.addView(policy, matchWrap());
        LinearLayout note = card();
        note.addView(title("稳定降温后逐档恢复", 15));
        paragraph(note, "连续降温 60 秒后逐档恢复，电池恢复滞回为 2℃。读数失联不会解除已触发的保护。", 12);
        paragraph(note, "示例已启用 threads: \"auto\"：正常 3 / 温热 2 / 过热 1 / 未知 2 线程，原生保护还可进一步限载。", 12);
        content.addView(note, topMargin(12));
    }

    private void integration() {
        heading("接入自己的工程", "选择宿主和脚本引擎，复制完整示例到新脚本运行。");
        TextView runtime = label("宿主 / 脚本引擎", 12, muted, true);
        runtime.setPadding(0, 0, 0, dp(8));
        content.addView(runtime);
        LinearLayout choices = row();
        choices.setPadding(dp(4), dp(4), dp(4), dp(4));
        choices.setBackground(round(soft, 14, 0));
        TextView quick = action("AI.js\nQuickJS", false, () -> switchExample(0));
        TextView node = action("AI.js\nNode.js", false, () -> switchExample(1));
        TextView aj = action("Auto.js Pro\n普通脚本", false, () -> switchExample(2));
        selectRuntime(quick, exampleRuntime == 0);
        selectRuntime(node, exampleRuntime == 1);
        selectRuntime(aj, exampleRuntime == 2);
        choices.addView(quick, weighted());
        choices.addView(node, weighted());
        choices.addView(aj, weighted());
        content.addView(choices, matchWrap());
        String runtimeName = exampleRuntime == 2 ? "Auto.js Pro" : exampleRuntime == 1 ? "Node.js" : "QuickJS";
        TextView runtimeHint = label(exampleRuntime == 2 ? "Auto.js Pro 普通 JavaScript 脚本，使用 plugins.load()"
                : exampleRuntime == 1 ? "AI.js Pro：使用 require(\"plugins\").load()" : "AI.js Pro：使用 $plugins.load()", 12, muted, false);
        runtimeHint.setPadding(0, dp(10), 0, dp(14));
        content.addView(runtimeHint);

        String example = readAsset("examples/" + (exampleRuntime == 2 ? "autojs.js" : exampleRuntime == 1 ? "nodejs.js" : "quickjs.js"))
                .replace("style: \"balanced\"", "style: \"" + selectedStyle + "\"")
                .replace("drawPolicy: \"avoid\"", "drawPolicy: \"" + selectedDraw + "\"");
        LinearLayout codeCard = card();
        codeCard.addView(title("开局算一步", 17));
        paragraph(codeCard, "自适应线程 · 64 MB Hash · 运行结束自动释放", 12);
        addButton(codeCard, "棋风：" + styleLabel() + "  ·  和棋：" + drawLabel() + "  ›", false, this::showStrategy);
        paragraph(codeCard, "防重复走棋需传入从开局开始的完整 moves。", 12);
        addButton(codeCard, "复制完整 " + runtimeName + " 示例", true,
                () -> copy(example, "完整示例已复制，请粘贴到" + (exampleRuntime == 2 ? " Auto.js Pro 普通脚本" : " AI.js Pro 对应脚本")));
        TextView code = label(codeExpanded ? example : codePreview(example), 12, text, false);
        code.setTypeface(Typeface.MONOSPACE);
        code.setLineSpacing(dp(3), 1f);
        code.setPadding(dp(12), dp(12), dp(12), dp(12));
        code.setBackground(round(background, 12, 0));
        codeCard.addView(code, topMargin(12));
        TextView expand = action(codeExpanded ? "收起代码" : "展开完整代码", false, () -> { });
        expand.setOnClickListener(v -> {
            codeExpanded = !codeExpanded;
            code.setText(codeExpanded ? example : codePreview(example));
            expand.setText(codeExpanded ? "收起代码" : "展开完整代码");
        });
        codeCard.addView(expand, topMargin(8));
        content.addView(codeCard, matchWrap());

        section("使用说明", "示例只计算一步棋，由你自己的工程使用结果。");
        LinearLayout help = card();
        navigation(help, "结果与暂停处理", "查看 move、error 和 thermalPaused 的用法", this::showResults);
        divider(help);
        navigation(help, "重复走棋与规则和棋", "完整历史、避和偏好与终局返回", this::showDrawHelp);
        divider(help);
        navigation(help, "按棋钟分配用时", "传入双方剩余时间、加秒和操作预留", this::showClock);
        divider(help);
        navigation(help, "插件信息与开源许可", "版本、插件包名及 Pikafish 许可", this::showAbout);
        content.addView(help, matchWrap());
    }

    private String styleLabel() {
        return "aggressive".equals(selectedStyle) ? "进攻" : "conservative".equals(selectedStyle) ? "保守" : "稳健";
    }
    private String drawLabel() {
        return "avoid".equals(selectedDraw) ? "避和" : "seek".equals(selectedDraw) ? "保和" : "中性";
    }
    private void showStrategy() {
        LinearLayout body = column();
        body.setPadding(dp(20), dp(12), dp(20), dp(12));
        body.addView(title("棋风", 16));
        profileChoices(body, new String[]{"aggressive", "balanced", "conservative"},
                new String[]{"进攻", "稳健", "保守"}, false);
        paragraph(body, "稳健沿用原引擎最佳着法。进攻与保守会比较最多 3 条候选，在评分接近时偏向主动攻势或安全，可能增加计算开销。", 12);
        TextView drawTitle = title("和棋偏好", 16);
        body.addView(drawTitle, topMargin(18));
        profileChoices(body, new String[]{"avoid", "neutral", "seek"}, new String[]{"避和", "中性", "保和"}, true);
        paragraph(body, "避和会降低搜索中确认和棋的偏好；保和更愿意接受和棋。已经按规则结束的局面仍会停止走棋。", 12);
        paragraph(body, "选择会写入复制的示例。已有脚本请在 start/createUci 中显式设置 style 与 drawPolicy；仅传当前 FEN 无法恢复过去的重复历史。", 12);
        showDialog("棋风与和棋偏好", body);
    }
    private void profileChoices(LinearLayout parent, String[] keys, String[] labels, boolean draw) {
        LinearLayout line = row();
        TextView[] buttons = new TextView[keys.length];
        for (int i = 0; i < keys.length; i++) {
            final int choice = i;
            buttons[i] = action(labels[i], false, () -> {
                if (draw) selectedDraw = keys[choice]; else selectedStyle = keys[choice];
                getPreferences(MODE_PRIVATE).edit().putString("style", selectedStyle).putString("drawPolicy", selectedDraw).apply();
                showPage(2);
                for (int j = 0; j < buttons.length; j++) {
                    boolean selected = keys[j].equals(draw ? selectedDraw : selectedStyle);
                    selectRuntime(buttons[j], selected);
                    buttons[j].setContentDescription(labels[j] + (selected ? "，已选择" : ""));
                }
            });
            selectRuntime(buttons[i], keys[i].equals(draw ? selectedDraw : selectedStyle));
            LinearLayout.LayoutParams params = weighted();
            if (i > 0) params.leftMargin = dp(6);
            line.addView(buttons[i], params);
        }
        parent.addView(line, topMargin(10));
    }
    private void showDrawHelp() {
        showText("重复走棋与规则和棋", "防重复必须保留历史\n每次把已确认的全部着法传给 analyzePosition：\nposition startpos moves h2e2 h7e7 ...\n省略号需替换成真实着法，不要照抄。\n\n避和偏好\nstart/createUci 设置 drawPolicy: \"avoid\"，只影响搜索取舍，不改判和规则。\n\n终局返回\n规则终局会返回 gameOver: true、outcome: draw/win/loss，move 为 null，此时停止走棋。长将、长捉可能判负，不能一律当作和棋。\n\n历史不完整\nstrategy.history.complete 为 false 时，无法可靠判断更早的重复；对局平台的规则也可能不同。", false);
    }

    private void switchExample(int target) {
        if (exampleRuntime == target) return;
        exampleRuntime = target;
        showPage(2);
    }

    private void selectRuntime(TextView view, boolean selected) {
        view.setBackground(buttonBackground(selected ? surface : Color.TRANSPARENT, 10));
        view.setTextColor(selected ? accent : muted);
        view.setSelected(selected);
    }

    private String codePreview(String example) {
        String[] lines = example.split("\n");
        if (lines.length <= 5) return example;
        StringBuilder preview = new StringBuilder();
        int shown = 0;
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.startsWith("//") || trimmed.startsWith("var fen =") || trimmed.startsWith("const fen =")) continue;
            preview.append(line).append('\n');
            if (++shown == 5) break;
        }
        return preview.append("… 展开可查看完整代码").toString();
    }

    private void policyRow(LinearLayout parent, String temperature, String name, String description, String tint) {
        LinearLayout line = column();
        line.setPadding(0, dp(10), 0, dp(10));
        TextView rule = label(temperature + "  ·  " + name, 15,
                dark ? color("#E6C58D") : color(tint), true);
        line.addView(rule);
        paragraph(line, description, 12);
        parent.addView(line);
    }

    private void updateBattery() {
        if (batteryValue == null) return;
        float degrees = batteryDegrees();
        boolean known = !Float.isNaN(degrees);
        batteryValue.setText(known ? String.format(Locale.ROOT, "%.1f℃", degrees) : "暂不可读");
        String tier = !known ? "读数未知" : degrees >= 46 ? "达到暂停阈值" : degrees >= 43 ? "电池过热"
                : degrees >= 40 ? "电池温热" : "低于温热阈值";
        int tint = !known ? muted : degrees >= 43 ? color(dark ? "#F0B4A4" : "#A2453E")
                : degrees >= 40 ? color(dark ? "#E6C58D" : "#8B6518") : accent;
        batteryBadge.setText(tier);
        batteryBadge.setTextColor(tint);
        batteryUpdated.setText("更新于 " + DateFormat.getTimeInstance(DateFormat.MEDIUM).format(new Date())
                + " · 本页每 5 秒刷新");
    }

    private void showResults() {
        showText("结果与暂停处理", "gameOver = true\n规则已结束：读取 outcome，停止走棋。\n\nok = true\nmove 是 ICCS 着法，例如 h2e2。\n\nthermalPaused = true\n等待降温后重新请求，不执行空着或旧结果。\n\nok = false\n检查 error 字段的具体原因。\n\n一局内可复用引擎；新对局先 quit()，再 start()。", false);
    }

    private void showClock() {
        String snippet = "var options = {\n  clock: {\n    wtime: redRemainingMs,\n    btime: blackRemainingMs,\n    winc: redIncrementMs,\n    binc: blackIncrementMs\n  },\n  moveOverheadMs: 100\n};";
        LinearLayout body = column();
        body.setPadding(dp(20), dp(12), dp(20), dp(12));
        paragraph(body, "每次算棋前传入真实读数，单位毫秒。红方对应 wtime，黑方对应 btime；下方是参数片段，变量由自己的工程提供。", 13);
        TextView code = label(snippet, 12, text, false);
        code.setTypeface(Typeface.MONOSPACE);
        code.setTextIsSelectable(true);
        body.addView(code, topMargin(14));
        paragraph(body, "同步：xq.engine.analyze(fen, options)\n异步：await engine.analyze(fen, options)", 13);
        paragraph(body, "操作预留按实际点击与通信耗时调整。不要与固定用时或深度混用；原固定用时示例仍可使用。", 12);
        addButton(body, "复制棋钟参数片段", true, () -> copy(snippet, "棋钟参数已复制，请填入实际变量"));
        showDialog("按棋钟分配用时", body);
    }

    private void showAbout() {
        LinearLayout body = column();
        body.setPadding(dp(20), dp(12), dp(20), dp(12));
        body.addView(title("象棋引擎 · " + versionText(), 18));
        paragraph(body, "AI.js Pro 象棋引擎插件，兼容 Auto.js Pro 普通脚本。提供 Pikafish 原生计算与 NNUE；盘面、识别和走棋流程由自己的工程负责。", 13);
        paragraph(body, getPackageName(), 12);
        addButton(body, "复制插件包名", false, () -> copy(getPackageName(), "插件包名已复制"));
        addButton(body, "Pikafish · GPL v3  ↗", false,
                () -> showLicense("Pikafish · GPL v3", "engine-licenses/Copying.txt"));
        addButton(body, "作者与贡献者  ↗", false,
                () -> showLicense("Pikafish · 作者与贡献者", "engine-licenses/AUTHORS"));
        showDialog("插件信息与开源许可", body);
    }

    private void navigation(LinearLayout parent, String name, String description, Runnable click) {
        LinearLayout line = row();
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(0, dp(12), 0, dp(12));
        line.setMinimumHeight(dp(64));
        LinearLayout words = column();
        words.addView(label(name, 14, text, true));
        paragraph(words, description, 12);
        line.addView(words, weighted());
        TextView arrow = label("›", 24, muted, false);
        arrow.setPadding(dp(12), 0, 0, 0);
        line.addView(arrow);
        line.setBackground(buttonBackground(Color.TRANSPARENT, 10));
        line.setContentDescription(name + "，" + description);
        words.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        makeButton(line, click);
        parent.addView(line, matchWrap());
    }

    private void heading(String title, String subtitle) {
        content.addView(title(title, 24));
        TextView desc = label(subtitle, 14, muted, false);
        desc.setLineSpacing(dp(3), 1f);
        desc.setPadding(0, dp(8), 0, dp(16));
        content.addView(desc);
    }

    private void section(String title, String subtitle) {
        TextView heading = title(title, 17);
        heading.setPadding(0, dp(20), 0, subtitle == null ? dp(12) : 0);
        content.addView(heading);
        if (subtitle == null) return;
        TextView description = label(subtitle, 12, muted, false);
        description.setLineSpacing(dp(3), 1f);
        description.setPadding(0, dp(7), 0, dp(13));
        content.addView(description);
    }

    private void detail(LinearLayout parent, String key, String value, boolean positive) {
        LinearLayout line = row();
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setPadding(0, dp(8), 0, dp(8));
        line.setMinimumHeight(dp(42));
        line.addView(label(key, 13, muted, false), weighted());
        TextView valueView = label(value, 13, positive ? accent : text, true);
        valueView.setGravity(Gravity.END);
        line.addView(valueView, weighted());
        parent.addView(line);
    }

    private void divider(LinearLayout parent) {
        View line = new View(this);
        line.setBackgroundColor(border);
        parent.addView(line, new LinearLayout.LayoutParams(-1, dp(1)));
    }

    private void paragraph(LinearLayout parent, String value, int size) {
        TextView description = label(value, size, muted, false);
        description.setLineSpacing(dp(3), 1f);
        description.setPadding(0, dp(8), 0, 0);
        parent.addView(description);
    }

    private void addButton(LinearLayout parent, String title, boolean primary, Runnable click) {
        TextView button = action(title, primary, click);
        parent.addView(button, topMargin(12));
    }

    private TextView action(String value, boolean primary, Runnable click) {
        TextView view = label(value, 14, primary ? (dark ? background : Color.WHITE) : accent, true);
        view.setGravity(Gravity.CENTER);
        view.setMinHeight(dp(48));
        view.setPadding(dp(12), dp(12), dp(12), dp(12));
        view.setBackground(buttonBackground(primary ? accent : soft, 12));
        makeButton(view, click);
        return view;
    }

    private void makeButton(View view, Runnable click) {
        view.setClickable(true);
        view.setFocusable(true);
        view.setOnClickListener(v -> click.run());
        view.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host,
                    android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.Button");
            }
        });
    }

    private android.graphics.drawable.Drawable buttonBackground(int fill, int radius) {
        return new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(dark ? 0x28FFFFFF : 0x20235D44),
                round(fill, radius, 0), round(Color.WHITE, radius, 0));
    }

    private TextView pill(String value, int tint, int fill) {
        TextView view = label(value, 11, tint, true);
        view.setPadding(dp(10), dp(6), dp(10), dp(6));
        view.setBackground(round(fill, 20, 0));
        return view;
    }

    private TextView title(String value, int size) {
        TextView view = label(value, size, text, true);
        if (Build.VERSION.SDK_INT >= 28) view.setAccessibilityHeading(true);
        return view;
    }

    private LinearLayout card() {
        LinearLayout box = column();
        box.setPadding(dp(16), dp(14), dp(16), dp(14));
        box.setBackground(round(surface, 18, border));
        return box;
    }
    private LinearLayout column() { LinearLayout v = new LinearLayout(this); v.setOrientation(1); return v; }
    private LinearLayout row() { LinearLayout v = new LinearLayout(this); v.setOrientation(0); return v; }
    private LinearLayout.LayoutParams weighted() { return new LinearLayout.LayoutParams(0, -2, 1f); }
    private LinearLayout.LayoutParams matchWrap() { return new LinearLayout.LayoutParams(-1, -2); }
    private LinearLayout.LayoutParams topMargin(int margin) { LinearLayout.LayoutParams p = matchWrap(); p.topMargin = dp(margin); return p; }
    private TextView label(String value, int size, int tint, boolean bold) {
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        v.setTextColor(tint);
        v.setFontFeatureSettings("kern");
        if (bold) v.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return v;
    }
    private GradientDrawable round(int fill, int radius, int stroke) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radius));
        if (stroke != 0) d.setStroke(dp(1), stroke);
        return d;
    }
    private int dp(float n) { return Math.round(n * getResources().getDisplayMetrics().density); }
    private static int color(String hex) { return Color.parseColor(hex); }

    private void copy(String value, String message) {
        if (value == null || value.isEmpty()) {
            Toast.makeText(this, "内容未能读取，请重新安装插件", Toast.LENGTH_LONG).show();
            return;
        }
        ClipboardManager cm = (ClipboardManager)getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("AI.js Pro 象棋引擎", value));
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        }
    }
    private String readAsset(String path) {
        try (InputStream input = getAssets().open(path); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int length;
            while ((length = input.read(buffer)) != -1) output.write(buffer, 0, length);
            return output.toString("UTF-8");
        } catch (Exception failure) { return ""; }
    }
    private float batteryDegrees() {
        try {
            Intent battery = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            int value = battery == null ? -1 : battery.getIntExtra("temperature", -1);
            if (value >= 0 && value <= 1000) return value / 10.0f;
        } catch (Exception ignored) { }
        return Float.NaN;
    }
    private String versionText() {
        try {
            PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            return info.versionName;
        } catch (Exception ignored) { return "—"; }
    }
    private void showLicense(String title, String asset) {
        showText(title, readAsset(asset), true);
    }

    private void showText(String title, String value, boolean license) {
        TextView body = label(value, license ? 12 : 14, text, false);
        body.setPadding(dp(20), dp(14), dp(20), dp(14));
        body.setLineSpacing(dp(4), 1f);
        body.setTextIsSelectable(true);
        showDialog(title, body);
    }

    private void showDialog(String title, View body) {
        body.setBackgroundColor(surface);
        ScrollView view = new ScrollView(this);
        view.addView(body);
        int theme = dark ? android.R.style.Theme_Material_Dialog_Alert
                : android.R.style.Theme_Material_Light_Dialog_Alert;
        new AlertDialog.Builder(this, theme).setTitle(title).setView(view).setPositiveButton("关闭", null).show();
    }

    private static final class ChessMark extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        ChessMark(Context context) { super(context); }
        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight(), radius = w * .43f;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(w / 100f);
            paint.setColor(Color.parseColor("#5D876B"));
            for (int i = 0; i < 4; i++) {
                float x = w * (.08f + i * .28f);
                canvas.drawLine(x, 0, x, h, paint);
                float y = h * (.08f + i * .28f);
                canvas.drawLine(0, y, w, y, paint);
            }
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.parseColor("#ECE8D4"));
            canvas.drawCircle(w / 2, h / 2, radius, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(Color.parseColor("#A8AD87"));
            paint.setStrokeWidth(w / 60f);
            canvas.drawCircle(w / 2, h / 2, radius * .83f, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.parseColor("#28573E"));
            paint.setTypeface(Typeface.create("serif", Typeface.BOLD));
            paint.setTextAlign(Paint.Align.CENTER);
            paint.setTextSize(w * .44f);
            Paint.FontMetrics metrics = paint.getFontMetrics();
            canvas.drawText("帥", w / 2, h / 2 - (metrics.ascent + metrics.descent) / 2, paint);
        }
    }
}
