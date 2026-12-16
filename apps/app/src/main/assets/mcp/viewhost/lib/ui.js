/* ui.js —— 浮窗控制条：分层底色、拖拽/缩放/还原按钮、多托管项列表 */
/* 分层刷底色 —— "什么该透、什么不该透"的唯一出处：
 *   root 及包住 bar+panel 的外层：全透明，否则内层再透明也不透；
 *   bar（顶栏）：实底（折叠时只剩它，透了看不清文字）；
 *   panel / hostArea：glass 档透明、solid 档实底；tabRow：半透明。
 * ⚠ 颜色必须用 C() 转 32 位整数：0xff0b0f14 = 4279890708 > 2^31，直接传 java int 会转换失败，
 *   异常被 try 吃掉 → 表现是"刷了没效果"（getBackground() 一直 null）。 */
function paintWinBg() {
    postToWin(function () {
        try {
            var cBar, cPanel, cTab, lightText;
            if (skin === "white") {          // 白底（备用）
                cBar = C(0xffffffff); cPanel = C(0xffffffff); cTab = C(0xfff3f3f5); lightText = false;
            } else if (skin === "solid") {   // 暗色实底
                cBar = C(0xff0b0f14); cPanel = C(0xff0b0f14); cTab = C(0xff111a22); lightText = true;
            } else {                          // dark（默认）：暗色 + 半透明
                cBar = C(0xe60b0f14);           // 顶栏 90% 暗（折叠时只剩它，要看得清）
                cPanel = C(0x990b0f14);           // 面板 60% 暗 —— 底下能看到，但被压暗
                cTab = C(0xcc0b0f14);
                lightText = true;
            }
            try { win.root.setBackgroundColor(C(0x00000000)); } catch (e1) { }
            try { var cOuter = win.bar.getParent(); if (cOuter) cOuter.setBackgroundColor(C(0x00000000)); } catch (e2) { }
            try { win.bar.setBackgroundColor(cBar); } catch (e3) { logAlways("顶栏底色失败: " + e3); }
            try { win.panel.setBackgroundColor(cPanel); } catch (e4) { logAlways("panel 底色失败: " + e4); }
            try { win.hostArea.setBackgroundColor(cPanel); } catch (e5) { logAlways("hostArea 底色失败: " + e5); }
            try { win.tabRow.setBackgroundColor(cTab); } catch (e6) { }
            /* 字色跟着底色走：深底用浅字，白底用深字 */
            try {
                var c1 = lightText ? C(0xff8fa6b8) : C(0xff3c3c43),
                    c2 = lightText ? C(0xffcfe0ee) : C(0xff111114),
                    c3 = lightText ? C(0xff7fb0d6) : C(0xff1b62d6),
                    c4 = lightText ? C(0xffff9a90) : C(0xffd93036);
                ["bDrag", "bZoomOut", "bZoomIn", "bRestore", "bResize"].forEach(function (id) { try { win[id].setTextColor(c1); } catch (e) { } });
                win.bTitle.setTextColor(c2);
                win.bFit.setTextColor(c3);
                win.bExit.setTextColor(c4);
            } catch (e7) { logAlways("顶栏文字上色失败: " + e7); }
        } catch (e) { logAlways("刷底色失败: " + e); }
    });
}
function applyBar() {
    postToWin(function () {
        try {
            var cDot = (barMode === "dot");
            if (cDot && typeof vhReleaseEditor === "function") vhReleaseEditor();
            var hideZoom = !cDot && zoomBtnsHidden();          // 窄窗：− / + 让位给标题
            ["bTitle", "bFit", "bRestore", "bExit", "barLine"].forEach(function (id) {   // win[id] 走浮窗代理的 findView ✓
                try { win[id].setVisibility(cDot ? 8 : 0); } catch (e0) { }
            });
            try { win.bZoomOut.setVisibility((cDot || hideZoom) ? 8 : 0); } catch (eZ1) { }
            try { win.bZoomIn.setVisibility((cDot || hideZoom) ? 8 : 0); } catch (eZ2) { }
            /* 面板只在"有内容可看"时才露：原来只看 collapsed/barMode，空面板就是一块 400dp 的黑砖，
               启动/清空/还原后先在屏幕上闪一下黑的，等内容挂上来才变页面。 */
            var hasContent = panelShouldShow();
            try { win.panel.setVisibility((cDot || collapsed || !hasContent) ? 8 : 0); } catch (e6) { }
            try { win.bDrag.setTextSize((cDot ? 15 : 12) * uiScaleF()); } catch (e12) { }
            try { styleDrag(cDot); } catch (eD) { }
            try { paintWinBg(); } catch (e11) { logAlways("applyBar 底色失败: " + e11); }
            var lp = win.root.getLayoutParams();
            var dotPx = u(barDotPx);                                   // 方块边长也跟着窗口等比
            lp.width = cDot ? dotPx : (setW > 0 ? setW : -2);
            lp.height = cDot ? dotPx : -2;                             // ⚠ 高也必须定死：只改宽的话 wrap_content 出来是条扁的
            win.root.setLayoutParams(lp);
            try { win.root.setGravity(cDot ? android.view.Gravity.CENTER : (android.view.Gravity.TOP | android.view.Gravity.LEFT)); } catch (e10) { }
            /* 方块模式顶栏也要铺满，否则窗口是方的、里面那条还是扁的；回 full 时按 XML 原值还回去 */
            try {
                var lb = win.bar.getLayoutParams();
                if (cDot) { lb.width = dotPx; lb.height = dotPx; }
                else if (barW0) { lb.width = barW0.w; lb.height = barW0.h; }
                win.bar.setLayoutParams(lb);
                win.bar.setGravity(cDot ? android.view.Gravity.CENTER : android.view.Gravity.CENTER_VERTICAL);
            } catch (e11) { logAlways("顶栏尺寸切换失败: " + e11); }
            try { win.bDrag.setTextSize((cDot ? 15 : 12) * uiScaleF()); } catch (e12) { }
            try { styleDrag(cDot); } catch (eD) { }
            /* 方块模式把整条顶栏也挂上手势（▣ 只占中间那点，边缘点不到）；full 摘掉，免得空白区也能拖/切 */
            try { win.bar.setOnTouchListener(cDot ? barDragTap : null); } catch (e13) { logAlways("顶栏手势挂载失败: " + e13); }
            try { positionResizer(); } catch (e14) { }        // 方块模式/折叠态不显示 ◢（它会压在 ✕ 上）
            /* 只在真变了才发：floaty 的 setSize 是一次 WindowManager 事务，值没变照发就是白扔一帧。
             * （applyBar 在切换形态/改按钮/皮肤时都会被调到，稳态下它应该什么都不做。） */
            try { setWinSizeCached(lp.width, lp.height); } catch (e8) { }
            logVerbose("控制条 " + barMode + "(" + lp.width + ")");
        } catch (e) { logAlways("applyBar fail: " + e); }
    });
}
// Folding the title and minimizing the handle are independent gestures. An explicit
// open restores both in one UI turn. Passive scans, queries and snaps never call it.
function expandHostedPanel() {
    if (barMode !== "dot" && !collapsed) return false;
    cancelDragPreview();
    barMode = "full";
    collapsed = false;
    showPanelNow();
    applyBar();
    updateTitle();
    positionResizer();
    // A dot can be dragged much nearer the bottom/right edge than the full panel.
    // Measure after the new layout and correct only overflow, without resetting a drag.
    var oldX = win.getX(), oldY = win.getY();
    postOnWinAnimation(function () {
        postOnWinAnimation(function () {
            if (_dragActive || collapsed || barMode === "dot" || !panelShouldShow() ||
                win.getX() !== oldX || win.getY() !== oldY || !win.root.isShown()) return;
            var bounds = new android.graphics.Rect();
            win.root.getWindowVisibleDisplayFrame(bounds);
            if (bounds.isEmpty()) return;
            var pos = java.lang.reflect.Array.newInstance(java.lang.Integer.TYPE, 2);
            win.root.getLocationOnScreen(pos);
            var dx = Math.max(bounds.left, Math.min(pos[0], bounds.right - win.root.getWidth())) - pos[0];
            var dy = Math.max(bounds.top, Math.min(pos[1], bounds.bottom - win.root.getHeight())) - pos[1];
            if (dx || dy) win.setPosition(oldX + dx, oldY + dy);
        });
    });
    return true;
}
function toggleBar() {
    if (barMode === "dot") {
        expandHostedPanel();
        var it = currentItem();
        if (it) fitHosted(it);
    } else {
        barMode = "dot";
        applyBar();
    }
}

// View.getHeight() retains the last layout while GONE. Report only visible content.
// These measurements belong to the :script window, not to a Node process's window.
function localWindowState() {
    var root = win.root, area = win.hostArea;
    var visible = root.isShown() && root.getAlpha() > 0;
    var expanded = barMode !== "dot" && !collapsed && panelShouldShow();
    var content = visible && expanded && area.isShown() && area.getChildCount() > 0 &&
        area.getWidth() > 0 && area.getHeight() > 0 && area.getGlobalVisibleRect(new android.graphics.Rect());
    return {
        backend: "script_overlay",
        mode: !visible ? "hidden" : barMode === "dot" ? "dot" : collapsed ? "collapsed" : expanded ? "expanded" : "empty",
        widthPx: visible ? root.getWidth() : 0, heightPx: visible ? root.getHeight() : 0,
        contentVisible: !!content, contentWidthPx: content ? area.getWidth() : 0,
        contentHeightPx: content ? area.getHeight() : 0, autoHeight: setH === 0
    };
}

/* 面板显隐只跟"有没有托管项"走（轻量版，不动窗口尺寸，不会引起二次布局）。
 * 空面板 = 一块黑砖，必须在启动/清空/还原后立刻收起来。
 * ⚠ 判据用 hosted 标志而不是 hostArea.getChildCount()：doHost 里 hosted 先置位、视图随后才 addView，
 *   用 childCount 判会让面板在"该显了"的那一拍仍是 GONE → hostArea 宽高为 0 → 缩放又退回兜底值。 */
function panelShouldShow() {
    try {
        for (var i = 0; i < reg.length; i++) if (reg[i].hosted && !reg[i].dead && reg[i].v) return true;
    } catch (e) { }
    return false;
}
function syncPanelVisibility() {
    postToWin(function () {
        try {
            var show = panelShouldShow();
            win.panel.setVisibility((barMode === "dot" || collapsed || !show) ? 8 : 0);
        } catch (e) { }
    });
}
/* 同一件事的"当场版"：**只能在 UI 线程（postToWin 回调里）调**。
 * 托管时必须在 applyFit/applyStack **之前**先把面板放出来 —— 面板还是 GONE 时托管区的宽高是 0，
 * 那一拍算出来的缩放/落位全是兜底值，等下一帧面板显出来又得重排一次：内容先小后大、窗口先矮后高，
 * 就是"闪一下"的另一半。 */
function showPanelNow() {
    try {
        if (barMode === "dot" || collapsed) return;
        if (!panelShouldShow()) return;
        if (win.panel.getVisibility() !== 0) win.panel.setVisibility(0);
    } catch (e) { }
}

/* 首帧显形：建窗时 root 是 invisible（否则 XML 的 340dp 实黑方块 + 默认位置会先合成一帧，看着就是"闪一下"）。
 * 显形时机 = 内容真排进托管区的那一刻（applyFit/applyStack 末尾），屏幕上第一眼就是终态：
 * 窗口已经是最终尺寸、面板里已经有内容。1.5s 兜底（见 runtime.js），什么都不托管时也能看见控制条。 */
var _revealed = false;
function revealNow() {
    if (_revealed) return;
    _revealed = true;
    try {
        /* 入场动画（借自「悬浮播放器」的 animateIn）：不是"啪"一下出现，而是淡入 + 轻微放大。
         * 这一步比"等布局稳定再露脸"更讨巧 —— 即使前一帧还不够完美，160ms 的过渡也会把它盖掉，
         * 用户感知到的是"窗口滑进来"，而不是"先一条顶栏、再长成整窗"。
         * 参数取小一点（0.96 而非 0.6）：托管面板是信息界面，弹跳感太重反而显得廉价。 */
        win.root.setAlpha(0);
        win.root.setScaleX(0.96);
        win.root.setScaleY(0.96);
        win.root.setPivotX(win.root.getWidth() / 2);
        win.root.setPivotY(win.root.getHeight() / 2);
    } catch (e0) { }
    try { win.root.setVisibility(0); } catch (e) { logAlways("首帧显形失败: " + e); }
    try {
        win.root.animate().alpha(1).scaleX(1).scaleY(1).setDuration(160).start();
    } catch (e1) { try { win.root.setAlpha(1); } catch (e2) { } }
    try {
        logAlways("首帧显形 root=" + win.root.getWidth() + "x" + win.root.getHeight()
            + " hostArea=" + win.hostArea.getWidth() + "x" + win.hostArea.getHeight()
            + " panelVis=" + win.panel.getVisibility() + " 子视图=" + win.hostArea.getChildCount());
    } catch (e3) { }
}
/* ⚠ 显形必须等**布局真跑完**再露脸。
 * 实测：在 applyStack 的同一个 UI 回调里 setVisibility(0) + setVisibility(VISIBLE)，那一刻
 * hostArea 的 getHeight() 还是 0（布局还没走），root 只有顶栏那 75 高 —— 于是第一帧用户看到的是
 * "一条顶栏"，下一帧才长成整窗。这就是"托管时闪一下"最直观的那一下。
 * 做法：连拍到 hostArea 有宽有高、并且托管区里有子视图，才露脸；最多等 12 帧（约 200ms），
 * 超时就按现状露（总比一直不露强）。 */
var _revealTries = 0, _expectH = 0, _layoutSeq = 0;
/* 排布时把"这一摞应该多高"记下来（applyStack 设完托管区高度就调它）。
 * 显形判据要用它：光看"尺寸两帧不变"不够 —— 内容刚搬进来时窗口还是上一条高度，
 * 那高度也能稳住两帧，露早了就是"先矮后高"。 */
function expectHostHeight(h) { if (h > 0) _expectH = h; }
/* 每次排布（applyFit/applyStack）都敲一下：显形等待见它变了就重新等，
 * 避免"弹窗先排完就露脸、页面随后才进来把窗口撑大"这种先矮后高。 */
function bumpLayout() { _layoutSeq++; }
function revealWhenLaidOut() {
    if (_revealed) return;
    var mySeq = _layoutSeq;
    _revealTries = 0;
    (function step() {
        if (_revealed) return;
        if (_layoutSeq !== mySeq) return;                  // 又来新内容了 → 让那次排布重新发起等待
        _revealTries++;
        try {
            if (_revealTries >= 40) { logAlways("显形兜底：40 帧还没到位，按现状露"); revealNow(); return; }
            var w = 0, h = 0, n = 0, ha = 0;
            try { w = win.root.getWidth(); h = win.root.getHeight(); n = win.hostArea.getChildCount(); ha = win.hostArea.getHeight(); } catch (e0) { }
            /* 三条都满足才露：窗口有尺寸、托管区里有内容、托管区高度已达到排布时算出的那一摞高
             * （±6px 容差给缩放取整）。这样露出来的第一帧就是终态尺寸。 */
            var okH = (_expectH > 0) ? (ha >= _expectH - 6) : (ha > 0);
            if (w > 0 && h > 0 && n > 0 && okH) { revealNow(); return; }
            win.root.postDelayed(step, 16);
        } catch (e) { revealNow(); }
    })();
}
function revealWin() {
    try {                                   // 已经在 UI 线程（postToWin 回调里）就当场排，别再多排一趟
        if (android.os.Looper.myLooper() === android.os.Looper.getMainLooper()) { revealWhenLaidOut(); return; }
    } catch (e0) { }
    postToWin(revealWhenLaidOut);
}
function revealSoon(ms) { postToWin(function () { try { win.root.postDelayed(revealNow, ms); } catch (e) { revealNow(); } }); }

/* ---------------- 顶栏/图标等比缩放 ----------------
 * 窗口被拖窄或拖宽时，顶栏那排图标（≡ − + ⤢ ⟲ ✕）和右下角 ◢ 也跟着等比缩放 ——
 * 原来它们的盒子是写死的 px(44)、字号写死 sp，窗口缩到一半时图标还是原大，
 * 一排按钮把标题挤没、在窄窗里显得又大又挤。
 *
 * 基准 = 默认窗宽 px(648)，即 uiScaleF() = 1 时跟以前完全一样。
 * ⚠ 所有"图标用的 px"都要走 u()，别再用 px() —— px() 只跟屏幕分辨率有关，跟窗口宽无关。 */
var _uiBaseW = 0;
/* 缩放下限/上限。
 *   MIN_SCALE  —— **窗口**能缩到多小：0.75 → 最小窗宽 648×0.75 ≈ 486px。
 *                 一路从 0.45 试上来：0.45（292px）图标挤成一排看不清、标题只剩两个字；
 *                 0.6（389px）还是偏局促；0.75（486px）顶栏放得下完整标题 + 全部按钮，
 *                 托管内容也还读得清 —— 再小就得靠横滚了，那不是"看内容"该有的样子。
 *   ICON_MIN   —— **图标**能缩到多小，跟窗口下限同档：一路等比到底，不会出现"窗口还在缩、图标卡住"。
 *                 0.75 时按钮盒 44×0.75=33px、字形 12sp —— 舒服的点击尺寸。
 * 两个数分开保留（可各自调）：窗口尺寸由用户拖，图标尺寸是"别小到不可用"的保底。 */
var MIN_SCALE = 0.75, MAX_SCALE = 1.8, ICON_MIN_SCALE = 0.75;
/* 窄窗时把 − / + 两个按钮收起来，把位置让给标题。
 * 下限 0.75 之后窗口最窄 486px，顶栏放得下全部 7 个图标 —— 阈值压到下限之下，等于默认不隐藏。
 * 保留这段是为了以后把 MIN_SCALE 调小时它还能自动生效。 */
var HIDE_ZOOM_BTN_BELOW = 0.7;       // 窗宽/基准 < 这个值 → 隐藏 − 和 +
function zoomBtnsHidden() { return (setW > 0 ? setW : px(648)) / px(648) < HIDE_ZOOM_BTN_BELOW; }
function minWinW() { return px(648 * MIN_SCALE); }
function uiScaleF() {
    if (!(_uiBaseW > 0)) _uiBaseW = px(648);          // px(648) 依赖 device.width，缓存一次
    var w = (setW > 0) ? setW : _uiBaseW;
    var f = w / _uiBaseW;
    if (f < ICON_MIN_SCALE) f = ICON_MIN_SCALE;       // 图标下限
    if (f > MAX_SCALE) f = MAX_SCALE;
    return f;
}
function u(n) { return Math.round(n * uiScaleF()); }   // 图标尺寸：按窗口宽等比

/* 窗口宽度变了就把整套图标重新排一遍（尺寸/字号/内边距都跟着走）。
 * 只在**宽度真变了**时调用，稳态下不做事。 */
var _lastStyledW = -1;
function restyleForWidth(force) {
    var w = setW > 0 ? setW : px(648);
    if (!force && w === _lastStyledW) return;
    _lastStyledW = w;
    postToWin(function () {
        try { styleBar(); } catch (e1) { logAlways("按宽重排顶栏失败: " + e1); }
        try { applyCornerStyle(); } catch (e2) { logAlways("按宽重排手柄失败: " + e2); }
        try { applyBar(); } catch (e3) { logAlways("按宽重排控制条失败: " + e3); }
    });
}

/* ============ Material 图标（借自「悬浮播放器」的 fillIcon 思路） ============
 * 原来顶栏用字体字形（≡ − + ⤢ ⟲ ✕）：不同字形的**墨迹**天生差一倍（16sp 实测 ✕ 31×32、
 * ⟲ 26×22、+ 19×20、− 只是条 19×4 的线），一排摆着就是"不一样大"，而且笔画粗细随字号变。
 * 改用 AutoJS 自带的 Material drawable：统一 24×24 网格、统一线宽，setColorFilter 染色，
 * 缩放到任何尺寸都不糊（矢量）。
 *
 * 取法照抄播放器：getIdentifier(name, "drawable", 包名) —— 拿不到就退回文字字符，
 * 保证"要么全是图标、要么全是字"，不会一半一半。
 * 候选名给多个：不同 AutoJS 版本自带的 drawable 名字不完全一样（实测本机没有 ic_minimize_*）。 */
var ICON_NAMES = {
    drag:    ["ic_drag_handle_black_48dp", "ic_menu_black_48dp"],
    zoomOut: ["ic_remove_black_48dp", "ic_zoom_out_black_48dp"],
    zoomIn:  ["ic_add_black_48dp", "ic_zoom_in_black_48dp"],
    fit:     ["ic_settings_overscan_black_48dp", "ic_fullscreen_black_48dp"],
    restore: ["ic_restore_black_48dp", "ic_undo_black_48dp", "ic_replay_black_48dp"],
    close:   ["ic_close_black_48dp", "ic_clear_black_48dp"],
    fold:    ["ic_expand_more_black_48dp", "ic_arrow_drop_down_black_48dp"],
    foldUp:  ["ic_arrow_back_black_48dp", "ic_keyboard_arrow_left_black_48dp"],
    /* 折叠方块态（barMode=dot）那几种形状：优先 Material，没有就退回 Path 画的 */
    dot:     ["ic_open_with_black_48dp", "ic_drag_handle_black_48dp"],
    resize:  ["ic_open_with_black_48dp", "ic_settings_overscan_black_48dp"]
};
/* 文字兜底（拿不到图标时用），跟 ICON_NAMES 一一对应 */
var ICON_FALLBACK = {
    drag: "≡", zoomOut: "−", zoomIn: "+", fit: "⤢",
    restore: "⟲", close: "✕", fold: "▾", foldUp: "▸", dot: "▣", resize: "◢"
};
var _drawableCache = {};
function drawableId(name) {
    if (_drawableCache.hasOwnProperty(name)) return _drawableCache[name];
    var id = 0;
    try { id = context.getResources().getIdentifier(name, "drawable", context.getPackageName()); } catch (e) { id = 0; }
    _drawableCache[name] = id || 0;
    return id || 0;
}
function firstDrawable(names) {
    for (var i = 0; i < names.length; i++) { var id = drawableId(names[i]); if (id) return id; }
    return 0;
}
/* 全套图标是否都拿得到 —— 有一个缺就整体退回文字，避免"有的图标有的字"。 */
var USE_MATERIAL_ICONS = (function () {
    for (var k in ICON_NAMES) { if (!firstDrawable(ICON_NAMES[k])) return false; }
    return true;
})();
/* 给一个 TextView 上图标：有 Material 就设成 drawableTop/背景（这里是 compound drawable），
 * 没有就写文字字形。
 * ⚠ 用 setCompoundDrawables 而不是塞 ImageView：顶栏那些控件是 XML 里的 <text>，
 *   换成容器要动 core.js 的结构；compound drawable 直接把图标画在同一个 TextView 里，
 *   尺寸跟着 setBounds 走，能精确等比缩放。 */
function applyIcon(v, key, colorArgb, sizePx) {
    if (!v) return false;
    var id = USE_MATERIAL_ICONS ? firstDrawable(ICON_NAMES[key]) : 0;
    if (id) {
        try {
            var d = context.getResources().getDrawable(id);
            d = d.mutate();                                  // mutate 后再染色，避免多个控件共用同一份 Drawable 互相影响
            var c = (colorArgb === undefined) ? 0xffcfe0ee : colorArgb;
            d.setColorFilter(new android.graphics.PorterDuffColorFilter(
                C(c), android.graphics.PorterDuff.Mode.SRC_IN));
            var s = Math.max(8, Math.round(sizePx));
            d.setBounds(0, 0, s, s);
            v.setText("");                                   // 清掉文字，只留图标
            /* ⚠ 用 compound drawable 居中：
             *   setCompoundDrawables(left) 时图标纵向居中、横向从 paddingLeft 开始；
             *   所以横向靠 paddingLeft 推到中间，纵向不用管（TextView 自己会居中）。
             *   原来还额外设了 paddingTop —— 那会把图标整体往下推，实测图标偏下/偏上都是它造成的。 */
            var vw = 0, vh = 0;
            try { var lp0 = v.getLayoutParams(); vw = lp0.width; vh = lp0.height; } catch (e0) { }
            v.setCompoundDrawables(d, null, null, null);
            if (vw > 0) {
                var padL = Math.max(0, Math.round((vw - s) / 2));
                v.setPadding(padL, 0, 0, 0);
            } else {
                v.setPadding(0, 0, 0, 0);
            }
            v.setIncludeFontPadding(false);
            return true;
        } catch (e) { logAlways("上图标失败(" + key + "): " + e); }
    }
    /* 兜底：文字字形（关掉字体上下留白，尽量居中） */
    try {
        v.setCompoundDrawables(null, null, null, null);
        v.setText(ICON_FALLBACK[key] || "?");
        v.setTextSize(sizePx * 0.62);                        // px → 视觉上跟图标同高
        v.setIncludeFontPadding(false);
        v.setGravity(android.view.Gravity.CENTER);
        v.setPadding(0, 0, 0, 0);
        if (colorArgb !== undefined) v.setTextColor(C(colorArgb));
    } catch (e2) { }
    return false;
}

/* 拖拽 + 轻点切形态（dot 模式下整条顶栏都可点/拖）。轻点时间窗：full 400ms、dot 900ms。 */
function barDragTap(v, e) {
    switch (e.getAction()) {
        case e.ACTION_DOWN:
            dragX = e.getRawX(); dragY = e.getRawY(); winX = win.getX(); winY = win.getY(); movedFar = false; pressAt = Date.now();
            return true;
        case e.ACTION_MOVE:
            if (Math.abs(e.getRawX() - dragX) + Math.abs(e.getRawY() - dragY) > 24) movedFar = true;   // 阈值放宽：手抖不算拖
            win.setPosition(winX + (e.getRawX() - dragX), winY + (e.getRawY() - dragY));
            return true;
        case e.ACTION_UP:
            if (!movedFar && (Date.now() - pressAt) < (barMode === "dot" ? 900 : 400)) toggleBar();   // 只有"轻点"才切形态
            return true;
    }
    return true;
}
/* 顶栏化妆：按钮统一成等大圆角热区 + 居中字形（原来是一串裸文字，字号/间距都随内容飘）。
 * 只设背景和尺寸，不动 paintWinBg 管的字色 —— 两处别打架。 */
/* 右下角缩放手柄的三种"画出来的"样式（用 Path 画，不依赖字体）：
 *   corner    三条斜纹（长短递增）
 *   corner2   两条斜线
 *   cornerTri 实心角三角
 * 顶栏按钮和拖拽把手已经全部改用 Material drawable（见 applyIcon），
 * 这里只保留角标这三种 —— 其它 kind 已删除，别再往这里加。 */
function iconDrawable(kind, argb) {
    /* ⚠ 用 u() 而不是 px()：图形画在 30×30 坐标系里，盒子被 u(44) 缩小时坐标系也得一起缩，
     * 否则图形还是原大、被裁在盒子里。 */
    var S = 30, w = u(S), h = u(S), path = new android.graphics.Path();
    var col = (argb === undefined) ? 0xffcfe0ee : argb;
    var stroke = (kind !== "cornerTri");                 // 斜纹用描边，角三角用填充
    function line(x1, y1, x2, y2) { path.moveTo(u(x1), u(y1)); path.lineTo(u(x2), u(y2)); }
    function tri(x1, y1, x2, y2, x3, y3) { path.moveTo(u(x1), u(y1)); path.lineTo(u(x2), u(y2)); path.lineTo(u(x3), u(y3)); path.close(); }
    if (kind === "corner") {
        line(23, 27.5, 27.5, 23);
        line(18, 27.5, 27.5, 18);
        line(13, 27.5, 27.5, 13);
    } else if (kind === "corner2") {
        line(16, 27.5, 27.5, 16);
        line(23.5, 27.5, 27.5, 23.5);
    } else {
        tri(11, 28.5, 28.5, 28.5, 28.5, 11);
    }
    var d = new android.graphics.drawable.ShapeDrawable(new android.graphics.drawable.shapes.PathShape(path, w, h));
    if (stroke) {
        d.getPaint().setStyle(android.graphics.Paint.Style.STROKE);
        d.getPaint().setStrokeWidth(u(2.5));              /* 角纹细一点，几条挤在一起才不发闷 */
        d.getPaint().setStrokeJoin(android.graphics.Paint.Join.MITER);
    } else d.getPaint().setStyle(android.graphics.Paint.Style.FILL);
    d.getPaint().setAntiAlias(true);
    d.getPaint().setARGB((col >>> 24) & 0xff, (col >>> 16) & 0xff, (col >>> 8) & 0xff, col & 0xff);   /* ⚠ 本机 Paint.setColor 会抛异常，一律 setARGB */
    return d;
}

function styleDrag(cDot) {
    var box = u(44), ico = Math.round(u(44) * 0.56);
    try {
        var lp = win.bDrag.getLayoutParams();
        lp.width = box; lp.height = box;               /* 两种形态同尺寸（按窗口宽等比）：折叠态和展开态按钮一样大 */
        lp.leftMargin = cDot ? 0 : u(6);
        win.bDrag.setLayoutParams(lp);
    } catch (e0) { }
    try { win.bDrag.setGravity(android.view.Gravity.CENTER); } catch (e2) { }
    try {
        if (!cDot && handleMode === "glyph") {        /* 展开态且选了字体 ≡：跟 styleBar 的选择保持一致 */
            win.bDrag.setCompoundDrawables(null, null, null, null);
            win.bDrag.setText("≡");
            win.bDrag.setTextSize(btnSp * uiScaleF());
            win.bDrag.setBackground(null);
            win.bDrag.setPadding(0, 0, 0, 0);
        } else {
            /* 拖拽把手也用 Material 图标：展开态 drag_handle（三条横），折叠态 open_with。
             * 统一到 Material 后笔画粗细跟其它按钮一致。 */
            win.bDrag.setBackground(null);
            applyIcon(win.bDrag, cDot ? "dot" : "drag", 0xff8fa6b8, ico);
        }
        if (cDot) {
            /* 方块本体给一条细边框 + 半透明底：不然就是一块纯黑砖糊在屏幕上 */
            var g = new android.graphics.drawable.GradientDrawable();
            g.setShape(android.graphics.drawable.GradientDrawable.RECTANGLE);
            g.setColor(C(0xe60b0f14));
            g.setStroke(u(2), C(0xff2c3a49));
            win.bar.setBackground(g);
        } else {
            paintWinBg();          /* 展开态把底色交回皮肤那套（顺带把折叠态的边框洗掉） */
        }
    } catch (e4) { logAlways("拖拽把手样式失败: " + e4); }
}

/* 右下角缩放手柄：可选样式（用 {"op":"bar","corner":"…"} 切）—— 必须放**顶层**：
 * 塞进 postToWin 回调里就变成嵌套函数，commands.js 那边调用会报 "not defined"（踩过）。 */
var cornerStyle = "glyph";     /* glyph = ◢ 字形（默认）| ridges 三条斜纹 | lines 两条斜线 | tri 实心角三角 | none 不要 */
var cornerSp = 16;             /* 标的大小（sp）：glyph 用它当字号，画的几种用它算盒子（盒子 = sp×3，自动大于字形，不会被裁） */
function applyCornerStyle() {
    try {
        var v = win.bResize, lp = v.getLayoutParams();
        lp.gravity = android.view.Gravity.BOTTOM | android.view.Gravity.RIGHT;
        /* 手柄尺寸也按窗口宽等比（原来固定 sp×2.7，窗口缩小时它显得又大又压 ✕） */
        var sp = cornerSp * uiScaleF();
        if (cornerStyle === "glyph") {
            /* ⚠ 盒子必须装得下字形：字形高 ≈ 字号(sp)×2.55(px)，盒给 sp×2.7 留一点余量。 */
            lp.width = u(Math.round(cornerSp * 2.7));
            lp.height = u(Math.round(cornerSp * 2.7));
            lp.rightMargin = u(2); lp.bottomMargin = u(2);
            v.setText("◢");
            v.setTextSize(sp);
            v.setIncludeFontPadding(false);
            v.setGravity(android.view.Gravity.CENTER);
            v.setBackground(null);
        } else if (cornerStyle === "none") {
            v.setBackground(null); v.setText("");
            lp.width = 1; lp.height = 1; lp.rightMargin = 0; lp.bottomMargin = 0;
        } else {
            lp.width = u(Math.round(cornerSp * 3));
            lp.height = u(Math.round(cornerSp * 3));
            lp.rightMargin = 0; lp.bottomMargin = 0;
            v.setText("");
            v.setBackground(iconDrawable(cornerStyle === "ridges" ? "corner" : (cornerStyle === "lines" ? "corner2" : "cornerTri"), 0xff7fb0d6));
        }
        v.setLayoutParams(lp);
        /* 缩放手柄也统一到 Material 图标：diagonal 那个角标用 ic_open_with（四向箭头）最贴切，
         * 拿不到就退回原来画的三条斜纹 / ◢ 字形。glyph / none 两种显式选择尊重原设置。 */
        if (cornerStyle !== "none" && cornerStyle !== "glyph") {
            if (!applyIcon(v, "resize", 0xff7fb0d6, u(Math.round(cornerSp * 2.2)))) {
                v.setText("");
                v.setBackground(iconDrawable(cornerStyle === "ridges" ? "corner" : (cornerStyle === "lines" ? "corner2" : "cornerTri"), 0xff7fb0d6));
            }
        }
    } catch (e) { logAlways("缩放手柄样式失败: " + e); }
}
function setCornerStyle(k, sp) {
    if (k) cornerStyle = String(k);
    var n = parseFloat(sp);
    if (!isNaN(n) && n > 4 && n < 60) cornerSp = n;
    applyCornerStyle();
    return cornerStyle + ":" + cornerSp;
}
function getCornerStyle() { return cornerStyle + ":" + cornerSp; }

/* 顶栏按钮尺寸，用 {"op":"bar","btnSp":…} 切。
 * ⚠ 按钮本身已经改用 Material 图标（见 applyIcon），尺寸由"盒子 × 0.56"算出来，
 *   btnSp 现在只作用于 handleMode="glyph" 那个备用分支（字体 ≡ 的字号）。
 *   保留它是为了那个分支还能调，别的地方别再依赖。 */
var btnMode = "uniform", btnSp = 16;
function setBtnSize(v) {
    if (String(v) === "ink") btnMode = "ink";
    else {
        var n = parseFloat(v);
        if (!isNaN(n) && n > 4 && n < 60) { btnMode = "uniform"; btnSp = n; }
    }
    styleBar();
    return btnMode + ":" + (btnMode === "ink" ? "ink" : btnSp);
}
function getBtnSize() { return btnMode + ":" + (btnMode === "ink" ? "ink" : btnSp); }

/* 左上角把手两派，用 {"op":"bar","handle":"grip|glyph"} 切：
 *   grip（默认）= Path 画的三条细横（不挑字体、粗细自己定）；
 *   glyph        = 字体里的 "≡"（跟其它按钮同一套字体渲染，笔画最细，但大小受字体限制）。 */
var handleMode = "grip";
function setHandleMode(k) { if (k === "grip" || k === "glyph") handleMode = k; styleBar(); applyBar(); return handleMode; }
function getHandleMode() { return handleMode; }

function styleBar() {
    /* 五个按钮 + 拖拽把手全部改用 Material 图标（见 applyIcon）：统一 24×24 网格、统一线宽，
     * 缩放到任何尺寸都清晰。拿不到 Material 资源时 applyIcon 内部退回文字字形，不会一半一半。 */
    var map = [
        { id: "bZoomOut", key: "zoomOut", color: 0xff9fb3c8 },
        { id: "bZoomIn",  key: "zoomIn",  color: 0xff9fb3c8 },
        { id: "bFit",     key: "fit",     color: 0xff7fb0d6 },
        { id: "bRestore", key: "restore", color: 0xffb9cbdb },
        { id: "bExit",    key: "close",   color: 0xffff9a90 }
    ];
    var uf = uiScaleF();
    var box = u(44), ico = Math.round(u(44) * 0.56);      // 图标占盒子的 56%（Material 图标自带留白，正好）
    for (var i = 0; i < map.length; i++) {
        var v = win[map[i].id];
        try {
            var lp = v.getLayoutParams();
            lp.width = box; lp.height = box;
            lp.leftMargin = u(6);
            v.setLayoutParams(lp);
        } catch (e0) { }
        try { v.setGravity(android.view.Gravity.CENTER); } catch (e1) { }
        try { v.setBackground(null); } catch (e2) { }
        try { applyIcon(v, map[i].key, map[i].color, ico); } catch (e3) { logAlways("按钮图标失败(" + map[i].id + "): " + e3); }
    }
    /* ⚠ 标题字号也要跟着缩！原来只在 XML 里写了 textSize="9sp"，styleBar 只处理了 5 个按钮和
     * 拖拽把手，标题从头到尾没被改过 —— 窗口缩小时按钮缩小、标题字号却纹丝不动，
     * 于是"字还是那么大、按钮变小了"，比例完全对不上（实测被指出）。 */
    try { win.bTitle.setTextSize(9 * uf); } catch (eT2) { logAlways("标题字号失败: " + eT2); }
    try { win.bTitle.setPadding(u(6), 0, u(4), 0); } catch (eP2) { }
    try {
        var ld = win.bDrag.getLayoutParams();
        ld.width = box; ld.height = box; ld.leftMargin = u(6);
        win.bDrag.setLayoutParams(ld);
        win.bDrag.setGravity(android.view.Gravity.CENTER);
        win.bDrag.setIncludeFontPadding(false);
        win.bDrag.setBackground(null);
        /* handleMode=glyph 是老的"字体 ≡"选项，留着兼容；默认走 Material 的 drag_handle */
        if (handleMode === "glyph") {
            win.bDrag.setCompoundDrawables(null, null, null, null);
            win.bDrag.setText("≡");
            win.bDrag.setTextSize(btnSp * uf);
            win.bDrag.setPadding(0, 0, 0, 0);
        } else {
            applyIcon(win.bDrag, "drag", 0xff8fa6b8, ico);
        }
    } catch (e4) { }
    /* 顶栏高 = 折叠方块高（barDotPx）：按钮盒 u(44)，上下各补 (barDotPx-44)/2 的内边距就对齐了。
     * 这样两种形态高度一致，改 barDotPx 一处两边一起变。 */
    var padV = Math.max(0, Math.round((px(barDotPx) - box) / 2));
    try { win.bar.setPadding(u(8), padV, u(8), padV); } catch (e5) { logAlways("顶栏内边距失败: " + e5); }
}

postToWin(function () {       // ★ 视图初始化一律回浮窗线程：从"非 ui 模式"的脚本 execScriptFile 起来时，脚本线程直接挂监听会 CalledFromWrongThread
try { var lb0 = win.bar.getLayoutParams(); barW0 = { w: lb0.width, h: lb0.height }; } catch (e) { barW0 = null; }   // 记下顶栏原始 w/h，dot→full 要还回去
try { applyCornerStyle(); } catch (eC) { }   /* 右下角手柄：样式定义在顶层 applyCornerStyle()，用 {"op":"bar","corner":"…"} 切 */
bindResizer();
positionResizer();
styleBar();
win.bDrag.setOnTouchListener(barDragTap);
win.bTitle.setOnClickListener(function () { postToWin(fold); });
});
/* 自由缩放：每点一次 ×1.15 / ÷1.15，夹在 [5%, 上限] 内 —— 上限就是"刚好装下"，所以永远在区域内 */
/* 顶栏几个按钮"看着没反应"，多半是此刻没托管界面（缩放/比例/还原全都作用在托管内容上）→ toast 说清楚 */
function anyHosted() { for (var i = 0; i < reg.length; i++) if (reg[i].hosted && !reg[i].dead) return true; return false; }
function toastHint(s) { try { toast(s); logAlways("提示 " + s); } catch (e) { logAlways("toast 失败: " + e); } }
// Repeated taps retarget the current visual scale, without queuing a full layout per tap.
function animateContentZoom(it, from, to) {
    if (typeof VH_CONFIG === "undefined" || !(from > 0) || _dragActive || !(setW > 0)) {
        fitHosted(it);
        return;
    }
    var token = ++_zoomSeq, started = nowMs(), initialWidth = setW;
    _zoomActive = true;
    function tick() {
        if (_zoomSeq !== token) return;
        var t = Math.max(0, Math.min(1, (nowMs() - started) / 135));
        var valid = currentItem() === it && it.hosted && !it.dead && !it.restoreFailure &&
            !_dragActive && !collapsed && fitMode === "scale" && setW === initialWidth;
        if (valid && t < 1) {
            try {
                appliedScale = to + (from - to) * (1-t) * (1-t);
                applyDragGeomNow(initialWidth, 0, appliedScale);
                if (postOnWinAnimation(tick)) return;
            } catch (e) { logAlways("zoom preview: " + e); }
        }
        _zoomActive = false;
        fitHosted(currentItem());
    }
    if (!postOnWinAnimation(tick)) _zoomActive = false;
}
function nudgeZoom(f) {
    if (_dragActive) return;
    if (fitMode === "stretch") { toastHint("拉伸模式请拖动右下角，或切换为等比缩放"); return; }
    var base = (zoomV > 0 ? zoomV : zoomMax);
    var v = base * f;
    if (v > zoomMax) v = zoomMax;
    if (v < 0.05) v = 0.05;
    var next = Math.round(v * 1000) / 1000;
    if (next === zoomV || (zoomV === 0 && next === Math.round(base * 1000) / 1000)) return;
    var from = appliedScale || base;
    zoomV = next >= zoomMax ? 0 : next;
    var it = currentItem(); if (it) animateContentZoom(it, from, next);
    logVerbose("缩放 " + zoomV + "/" + zoomMax);
}
postToWin(function () {
win.bZoomOut.setOnClickListener(function () {            // − / + / ⤢ 缩的是"托管内容"，不是浮窗本身
    if (!anyHosted()) return toastHint("还没托管界面 —— 缩放只作用在托管内容上");
    postToWin(function () { nudgeZoom(1 / 1.15); });
});
win.bZoomIn.setOnClickListener(function () {
    if (!anyHosted()) return toastHint("还没托管界面 —— 缩放只作用在托管内容上");
    postToWin(function () {
        var orig_ = zoomV;
        nudgeZoom(1.15);
        if (zoomV === orig_ && fitMode !== "stretch" && !_dragActive) toastHint("已经是上限（刚好装下）");   // 上限就是"刚好装下"，到顶了再点也不动
    });
});
win.bFit.setOnClickListener(function () {
    if (!anyHosted()) return toastHint("还没托管界面 —— 比例模式只作用在托管内容上");
    postToWin(function () {
        /* 走 switchFitMode（跟 fit 指令同一条路径）：它负责在切拉伸前把当前窗口高记进 setH，
         * 否则窗口会被内容原始高撑满、底下挂一片黑。 */
        try { switchFitMode((fitMode === "scale") ? "stretch" : "scale"); }
        catch (e0) { logAlways("切比例模式失败: " + e0); }
    });
});
win.bRestore.setOnClickListener(function () {
    var pending = reg.some(function(it) { return !it.dead && (it.hosted || it.restoreRecord); });
    if (!pending && typeof vhNodeItems !== "undefined")
        pending = vhNodeItems.some(function(it) { return it.hosted || it.restorePending; });
    if (!pending) return toastHint("没有可还原的界面");
    if (typeof vhRestoreRequested !== "undefined") { vhRestoreRequested=true; signalWake(); }
    else postToWin(function () { restoreAll(); updateTitle(); });
});
/* ✕：**不在 UI 线程上收尾** —— 收尾要 sleep 等 UI 队列抽干，在 UI 线程上等于自己等自己；
   所以这里只插旗，由脚本线程的主循环（循环跑）来做。 */
win.bExit.setOnClickListener(function () { exitFlag = true; logVerbose("点了 ✕"); });
});

/* 列表：只有一个托管界面时整行隐藏，保持干净；多个才出现 */
function rebuildList() {
    postToWin(function () {
        try {
            win.tabRow.removeAllViews();
            var hosted = reg.filter(function (x) { return x.hosted && !x.dead; });
            if (!showTabs || hosted.length <= 1) win.tabRow.setVisibility(8);   // 列表关掉时一行都不占
            else {
                win.tabRow.setVisibility(0);
                for (var i = 0; i < hosted.length; i++) {
                    var it = hosted[i], on = (currentItem() === it);
                    var tv = new android.widget.TextView(context);
                    tv.setText(it.name);
                    tv.setContentDescription("托管 · " + it.name);
                    tv.setGravity(android.view.Gravity.CENTER);
                    tv.setSingleLine(true);
                    tv.setSelected(on);
                    tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 11);
                    /* 两种主题两套配色：solid（整窗白）= 选中黑底白字、未选浅灰；dark/solid = 选中浅蓝底深字 */
                    if (skin === "white") {
                        tv.setTextColor(on ? C(0xffffffff) : C(0xff8a8a8e));
                    } else {
                        tv.setTextColor(on ? C(0xff0b0f14) : C(0xffb9cbdb));
                    }
                    tv.setPadding(px(6), px(7), px(6), px(7));
                    var fill = new android.graphics.drawable.GradientDrawable();
                    fill.setCornerRadius(px(10));
                    fill.setColor(on ? (skin === "white" ? C(0xff111114) : C(0xff83d9ff)) : C(0x00000000));
                    tv.setBackground(fill);
                    tv.setOnClickListener((function (x) {
                        return function () { postToWin(function () { cur = reg.indexOf(x); showOnly(x); }); dirty = true; };
                    })(it));
                    win.tabRow.addView(tv,new android.widget.LinearLayout.LayoutParams(0,-2,1));
                    tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
                }
            }
            updateTitle();
        } catch (e) { logAlways("list fail: " + e); }
    });
}
