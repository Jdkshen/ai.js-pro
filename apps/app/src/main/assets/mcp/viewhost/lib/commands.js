/* commands.js —— 指令表与各 handler（exec 查表分派）、双击返回退出、浮窗标题与折叠 */
/* ---------------- 指令分发 ---------------- */
/* 宿主窗口是不是"能透"的（打了 ScriptTheme.Transparent 补丁）：
 * 透明的窗口不会把后面的 Activity 停掉，所以不用退后台，也就没有那一瞬的黑。 */
function hostWinTranslucent(item) {
    try {
        /* 下标一律当场按 DecorView 复认：用记下来的 hostWinIdx 会随窗口增删漂掉 → 读到的是**别的窗口**的
           format，于是 needBack 判错（不透明的窗口被当成透明的 → 不退后台 → 整屏黑）。 */
        var idx = findWinIndex(item.a.getWindow().getDecorView());
        if (idx < 0 && item.hostWinIdx !== undefined && item.hostWinIdx !== null) idx = item.hostWinIdx;
        if (idx < 0) return false;
        var g = winGlobal();
        var p = g.params.get(idx);
        return !!p && p.format !== android.graphics.PixelFormat.OPAQUE;
    } catch (e) { return false; }
}

/* 这个 Activity 现在是不是在前台？（读 ActivityThread 里那条记录的 paused/stopped，不依赖无障碍） */
function activityForeground(a) {
    if (!a) return false;
    try {
        var m = getActivityRecords();
        var it = m.values().iterator();
        while (it.hasNext()) {
            var rec = it.next();
            var candidate = getRecordActivity(rec);
            if (candidate !== a && (!candidate || !candidate.equals(a))) continue;
            var paused = true, stopped = true;
            try { var pf = rec.getClass().getDeclaredField("paused"); pf.setAccessible(true); paused = !!pf.get(rec); } catch (e) { }
            try { var sf = rec.getClass().getDeclaredField("stopped"); sf.setAccessible(true); stopped = !!sf.get(rec); } catch (e) { }
            return !paused && !stopped;
        }
    } catch (e) { logAlways("活动在前台判断失败: " + e); }
    return false;
}

/* 藏某个"界面项"（Activity）的窗口：已经藏过就跳过，别把"alpha=0"当成原值记下来（那样还原后也还是看不见） */
function hideHostWin(item) {
    if (!hideHost || !item) return;
    if (item.hostWinIdx !== undefined && item.hostWinIdx !== null) return;
    if (item.winIdx !== undefined && item.winIdx !== null) return;      // 窗口项（弹窗）另有那套
    try {
        var dec0 = (item.a && item.a.getWindow) ? item.a.getWindow().getDecorView() : null;
        var widx = findWinIndex(dec0);
        if (widx >= 0) { setHostWinHidden(widx, true, dec0); item.hostWinIdx = widx; }
        else logAlways("隐藏宿主窗口：窗口表里没找到 " + item.name + " 的 DecorView");
    } catch (e) { logAlways("隐藏宿主窗口失败: " + e); }
}

/* ---------------- 找界面 + 托管，并等到"真挂上"才回话 ----------------
/* host 的搬运在 postToWin 里异步执行，不能当场回 {hosted}：先现扫一次 → 匹配 → doHost →
 * 轮询 hosted（>1.5s 判失败）→ 失败给出原因。 */
function findItem(name) {
    /* 同名可能有多项（同一个壳跑起来的两个脚本都叫 ScriptExecuteActivity）：优先"当前项"
       （调用方本来就在操作它），否则取**登记序号最大**的那个（最近出现的），不再无脑拿第一个 ——
       那可能是别的脚本留下的旧界面。 */
    var best = null, curIt = null;
    for (var i = 0; i < reg.length; i++) {
        var x = reg[i];
        if (x.dead || String(x.name).indexOf(name) < 0) continue;
        if (!best || (x.seq || 0) > (best.seq || 0)) best = x;
        if (cur >= 0 && cur < reg.length && reg[cur] === x) curIt = x;
    }
    return curIt || best;
}
/* 重取要搬的视图：界面刚建出来时 content 还空着，cv.getChildAt(0) 为 null → doHost 会放弃。 */
function refreshItemView(item) {
    try {
        var h = item.cv.getTag(TAG_KEY);
        if (h) { item.v = h; return true; }
        if (item.cv.getChildCount() > 0) { item.v = item.cv.getChildAt(0); return true; }
    } catch (e) { }
    return !!item.v;
}
function listItems() {
    var a = [];
    for (var i = 0; i < reg.length; i++) if (!reg[i].dead) a.push(reg[i].name + (reg[i].hosted ? "*" : ""));
    return a.length ? a.join(", ") : "（一个都没有）";
}
function hostAndWait(name, force, waitMs_) {
    var it = findItem(name);
    if (!it) { try { sync(); } catch (e) { } it = findItem(name); }     // 界面刚起来：reg 还没入册，现扫一次
    if (!it) return { err: "没找到界面: " + name + "（现有: " + listItems() + "）" };
    if (it.hosted) { showOnly(it); return { data: { hosted: it.name, reused_: true } }; }
    var cap_ = waitMs_ || 1500;
    /* 两次机会：偶发失败给一次重试（预检拒绝除外——重试也没用） */
    for (var round_ = 0; round_ < 2; round_++) {
        /* 内容未建好时最多等 ~2s。
           waitFor 首轮即探，天然覆盖"先试一次"，已活界面零 sleep（快路径关键）。 */
        waitFor(function () { return refreshItemView(it); }, 2000, 10);
        it.force = !!force;
        doHost(it);
        waitFor(function () { return it.hosted; }, cap_, 10);            // hosted 置位即醒（搬运回调里有 signalWake）
        it.force = false;
        if (it.hosted || it.hostBlocked) break;
        if (round_ === 0) { it.hosting = false; sleep(200); logAlways("没挂上 → 重试 " + it.name); }
    }
    if (it.hostBlocked && !it.hosted)
        return { err: "预检拒绝搬视图（命中 " + (it.hostBlocked.hits[0] || "AndroidX") + "）：" + it.hostBlocked.why + " → " + it.hostBlocked.advice };
    if (!it.hosted)
        return { err: "托管没成功（等了 " + cap_ + "ms；v=" + (it.v ? "有" : "null") + " cv=" + (it.cv ? "有" : "null") + " hosting=" + !!it.hosting + "）→ 看日志 host fail" };
    /* hosted 置位 ≠ 画面已排进托管区（applyStack 是紧随的第二趟）——再等一会儿，别假成功 */
    var n = waitAreaNonEmpty(800);
    if (!n) {
        logAlways("置位但托管区空 " + it.name);
        return { err: "托管置位了但画面没上去（托管区空，等了 800ms）" + (it.hostBlocked ? ("：" + it.hostBlocked.advice) : "") };
    }
    return { data: { hosted: it.name, hostArea_: n } };
}

/* ================= 指令 handlers（每条指令一个函数；由 COMMANDS 表分派） ================= */

function cmdState(o, r) { r.data = stateData(); }

function cmdHost(o, r) {
    var nm = String(o.name || "");
    if (!nm) {
/* 不传 name 时：有当前项就托管它，否则报错（避免 indexOf("") 命中第一项）。 */
        var ci = currentItem();
        if (!ci) { r.err = "host 需要 name（现有: " + listItems() + "）"; return; }
        nm = ci.name;
    }
    var h2 = hostAndWait(nm, o.force);
    if (h2.err) r.err = h2.err; else r.data = h2.data;
}

function cmdUnhost(o, r) {
    var nm = String(o.name || "");
    /* name 缺失或为空时明确报错，避免 undefined.indexOf 与空串误匹配第一项。 */
    if (!nm) { r.err = "unhost 需要 name（全部还原用 restore）"; return; }
    for (var i2 = 0; i2 < reg.length; i2++) if (reg[i2].name.indexOf(nm) >= 0 && reg[i2].hosted) { doUnhost(reg[i2]); r.data = { unhosted: reg[i2].name }; }
    if (!r.data) r.err = "没有已托管的界面匹配: " + nm;
}

function cmdRestore(o, r) { restoreAll(); r.data = { ok: 1 }; }

function cmdQuery(o, r) { r.data = query(); }

/* ---------------- fit：等比/拉伸模式（屏幕上的 ⤢ 按钮同一个开关） ----------------
 * mode: scale（等比，默认；高度 auto 时只按宽度等比，高由内容撑）| stretch（拉伸，按托管区宽高硬拉，宽高比会变）。
 * 切换会重算托管区高度并重排内容 —— 这是必须的：等比要 WRAP、拉伸要给确定高度，光改标志位会塌成 0。 */
function cmdFit(o, r) {
    var m = String(o.mode || "");
    /* uni：切"统一缩放 / 各自装得下"。只给 uni 不用再带 mode。 */
    if (o.uni !== undefined) {
        uniFit = !!(o.uni === true || String(o.uni) === "true" || String(o.uni) === "1");
        if (!m) m = fitMode;
    }
    if (m !== "scale" && m !== "stretch") { r.err = "fit 需要 mode: scale | stretch（只想切统一缩放，可只给 uni）"; return; }
    switchFitMode(m);
    r.data = { fit: fitMode, uni: uniFit, winW: setW, winH: setH, async: true };
}

/* 切换等比 / 拉伸（指令和屏幕上的 ⤢ 按钮共用这一条路径）。
 * ⚠ 切到拉伸前必须把**当前窗口的实际高度**记进 setH：
 *   拉伸的语义是"窗口尺寸由用户定、内容去适配"，切过去那一刻窗口多高就保持多高。
 *   不记的话 setH 是 0，applySize 会退回 itc.vh（内容原始高，比如 2208）——
 *   窗口被撑成满屏高、内容只占上半截、底下挂一大片黑（实测：拖动后切拉伸必现）。 */
function switchFitMode(m) {
    if (m !== "scale" && m !== "stretch") return;
    cancelDragPreview();
    if (m === "stretch" && !(setH > 0)) {
        var curH = 0;
        try { curH = win.hostArea.getHeight(); } catch (eH0) { }
        // The root also contains the toolbar, and might still be a minimized dot.
        if (!(curH > 0)) {   // 还没布局：按内容等比折算一个
            var it0 = currentItem();
            curH = (it0 && it0.vw > 0 && it0.vh > 0 && setW > 0) ? Math.round(it0.vh * (setW / it0.vw)) : 0;
        }
        if (curH > 0) setH = curH;
    }
    /* 切回等比：高度交回"跟内容走"，否则窗口会停在拉伸时的固定高上、底下留空。 */
    if (m === "scale") { setH = 0; pinSize(false); }
    fitMode = m;
    invalidateWinSize();          // 模式换了，窗口尺寸必须真发一次（缓存里存的是旧模式的尺寸）
    applySize(0, 0);
    var it = currentItem();
    if (it && it.hosted) fitHosted(it);
    updateTitle();
}

/* ---------------- bar：控制条形态 ----------------
 * mode: full（整条控制条）| dot（只留一个小方块）| toggle（切换，不传就是它）。
 * 屏幕上轻点控制条也能切，这里给外部一个口子（收成小方块省地方 / 需要时展开）。 */
function cmdBar(o, r) {
    var m = String(o.mode || "toggle");
    if (m !== "toggle" && m !== "dot" && m !== "full") { r.err = "bar 需要 mode: full | dot | toggle"; return; }
    /* ⚠ 原来的 icon 参数（tri/bar/dot/grip 换折叠态形状）已移除：
     *   折叠态图标现在固定走 Material 的 ic_open_with（见 ui.js 的 styleDrag / ICON_NAMES.dot），
     *   保留这个参数只会让调用方以为还能改，实际什么都不发生。传了也不报错，只是被忽略。 */
    var cs2 = null;
    if (o.corner !== undefined) {                                 /* 换右下角缩放手柄样式：glyph/ridges/lines/tri/none */
        cs2 = String(o.corner);
        if (cs2 !== "glyph" && cs2 !== "ridges" && cs2 !== "lines" && cs2 !== "tri" && cs2 !== "none") { r.err = "corner 只能是 glyph | ridges | lines | tri | none"; return; }
    }
    var hm2 = null;
    if (o.handle !== undefined) {                                /* 左上角把手：grip（画的三条细横）| glyph（字体 ≡） */
        hm2 = String(o.handle);
        if (hm2 !== "grip" && hm2 !== "glyph") { r.err = "handle 只能是 grip | glyph"; return; }
    }
    var dp = parseInt(o.dotPx);
    var setDp = (!isNaN(dp) && dp >= 40 && dp <= 200);
    var foldWant = (o.fold === undefined) ? null
        : ((String(o.fold) === "toggle") ? !collapsed
            : !!(o.fold === true || String(o.fold) === "true" || String(o.fold) === "1"));
    /* ⚠ 先在脚本线程把「状态」改完（barMode 之类都是 JS 变量，改完 r.data 就是真值），
       再把**碰视图**的活整批 post 回 UI 线程：setCornerStyle / setBtnSize / setHandleMode / fold / styleBar
       内部全是直接操作浮窗 View 的，站在脚本线程上调就是 ViewRootImpl$CalledFromWrongThreadException ——
       实测 {"op":"bar","fold":false} 正是这么炸的：一炸后面的 applyBar 就不跑了，状态半新半旧、面板还停在折叠态。 */
    if (m === "toggle") barMode = (barMode === "dot") ? "full" : "dot";
    else barMode = m;
    postToWin(function () {
        try {
            if (cs2 !== null) setCornerStyle(cs2, o.cornerSize);
            if (o.btnSp !== undefined) setBtnSize(o.btnSp);
            if (hm2 !== null) setHandleMode(hm2);
            if (foldWant !== null && foldWant !== collapsed) fold();
            if (setDp) { barDotPx = dp; styleBar(); }
            applyBar();
        } catch (e) { logAlways("bar 失败: " + e); }
    });
    r.data = { mode: barMode, dotPx: px(barDotPx), corner: getCornerStyle(), btn: getBtnSize(), handle: getHandleMode(), folded: (foldWant === null ? collapsed : foldWant), async: true };
}

/* ---------------- resize：改浮窗尺寸 ----------------
 * 单位跟 core.js 的 px() 同一套：**「1080 基准 px」**，按当前分辨率等比换算（scale = device.width/1080）。
 *   scale: 0.5          → 宽 = 屏幕的一半（本机 540），**高跟随内容**（页面 2208 高 → 1104），不留上下白条
 *   w: 420              → 同上，只是宽度直接给（1080 基准 px）
 *   w: 540, h: 1160     → 两个都给，给了 h 就"钉住"，高不再跟随内容（内容居中，可能上下留白，那是你要的）
 * 改完重新 fitHosted 一次，内容等比缩进新框；实际值看 state 的 winW/winH/zoom 与 barTitle_。 */
/* 窗口贴合内容（hugContentHeight / pinSize）实现在 host.js 里，紧挨 applyFit —— 跨文件调函数靠谱，跨文件读写变量不靠谱。 */
function cmdResize(o, r) {
    var sc = parseFloat(o.scale), w = parseFloat(o.w), h = parseFloat(o.h);
    var REFW = 1080, REFH = 1080 * device.height / device.width;   // 本机：1080 × 2310
    var it0 = currentItem();
    var cw = (it0 && it0.vw) ? it0.vw : 0, ch = (it0 && it0.vh) ? it0.vh : 0;
    /* 只给宽时的高：有托管内容就按内容宽高比（贴紧），没有就退回屏幕宽高比 */
    var hugH = function (Wpx) { return cw ? Math.round(Wpx * ch / cw) : Math.round(Wpx * device.height / device.width); };
    var W = 0, H = 0;
    if (isFinite(sc) && sc > 0) { W = px(REFW * sc); H = (isFinite(h) && h > 0) ? px(h) : hugH(W); }   /* scale 只定宽，高跟随内容 */
    else if (isFinite(w) && w > 0) { W = px(w); H = (isFinite(h) && h > 0) ? px(h) : hugH(W); }
    else if (isFinite(h) && h > 0) { H = px(h); W = Math.round(H * device.width / device.height); }
    /* 宽度受工具栏最小尺寸约束。仅自动高度按钳制后的宽度重算。 */
    var minW = minWinW();
    if (W > 0 && W < minW) { W = minW; if (!(isFinite(h) && h > 0)) H = hugH(W); }
    if (!W && !H) { r.err = "resize 需要 scale 或 w/h（1080 基准 px，例：{\"op\":\"resize\",\"scale\":0.5}）"; return; }
    postToWin(function () {
        try {
            if (o.guardTarget && (vhTargetGone(o.guardTarget) || !o.guardTarget.hosted || currentItem() !== o.guardTarget)) {
                vhLastUiError = "Resize target changed before apply";
                return;
            }
            cancelDragPreview();
            pinSize(isFinite(h) && h > 0);
            /* 只给宽时保留 auto 高度语义；无需等旧区域完成 layout 再补三轮。 */
            setW = W;
            setH = fitMode === "scale" && !(isFinite(h) && h > 0) ? 0 : H;
            if (o.openPanel && currentItem()) expandHostedPanel();
            applySize(0, 0);
            fitHosted(currentItem());
            logVerbose("resize → " + setW + "×" + setH);
        } catch (e) { vhLastUiError = String(e); logAlways("resize fail: " + e); }
    });
    var it0 = currentItem();
    var expZoom = (it0 && it0.vw) ? Math.round(Math.min(W / it0.vw, H / it0.vh) * 1000) / 1000 : null;   // 立刻能给的等比比例
    r.data = { calcW: W, calcH: H, calcZoom: expZoom, async: true, note_: "state 的 zoom 由浮窗布局后回填，可能晚一拍；calcZoom 是同期算出来的等比比例" };
}

/* ---------------- snap：把「托管视图本身」画进 PNG ----------------
 * 零权限（不走 MediaProjection、不走无障碍）：画的是搬进浮窗的那个 View 对象，
 * 所以只有页面那块、没有背景，也不受浮窗缩放影响（输出的是页面原始尺寸的位图）。
 * 参数：name（截哪个托管项，默认当前项）、path（存哪，默认 <工具目录>/out/hosted.png，每次覆盖同一份）、
 *       whole（true = 连控制条一起画：画的是浮窗根视图，整窗原样，含顶栏与右下角标）
 *       full （true = 拍全：托管页若是 ScrollView，钻进它的内容视图再画，
 *              否则只画视口那一段，滚动区外的部分会被裁掉（"截图不全、下面要滑"就是这个） */
/* 找到滚动容器的内容视图：ScrollView/横向的只取第一个子视图，最多钻 4 层 */
function snapContentRoot(v) {
    var c = v;
    for (var i = 0; i < 4; i++) {
        var isScroll = false;
        try { isScroll = (c instanceof android.widget.ScrollView) || (c instanceof android.widget.HorizontalScrollView); } catch (e) { }
        if (isScroll && c.getChildCount() > 0) { c = c.getChildAt(0); continue; }
        break;
    }
    return c;
}
/* 默认落盘目录：统一到数据目录（snap 没给 path 时都落这儿，同一份 hosted.png 每次覆盖）。
 * 原来是 <工具目录>/out/ —— 图按时间戳堆在代码树里、还要人手工清，已废弃。
 * 取值一律问 src/config.js 的 WRITE_DIR（换目录只改那一处）：LIB_DIR 由 viewhost.js 装配时
 * 给出，形如 <项目>/mcp/viewhost/lib/，去掉尾巴就是项目根。取不到（单独 eval 本文件、
 * 或 config 被挪走）才退回写死值 —— 退回那句只是兜底，别拿它当默认。 */
var SNAP_OUT_DIR = String(context.getFilesDir()) + "/mcp-viewhost/snaps/";
function snapOutDir() {
    try {
        var f = new java.io.File(SNAP_OUT_DIR);
        if (!f.isDirectory()) f.mkdirs();
        if (f.isDirectory()) return SNAP_OUT_DIR;
    } catch (e) { }
    throw new Error("Cannot create private viewhost snapshot directory");
}
/* 找所画视图往上最近的一层实色底：full 模式钻到内容视图后，页面底色其实铺在父级（ScrollView）上，
 * 不铺底的话卡片之外就是透明像素，回包里采样是 #0，贴到白底聊天窗里就露馅。 */
function snapBgColor(it, v) {
    var chain = [v, (it ? it.v : null), (it ? it.cv : null)];
    for (var i = 0; i < chain.length; i++) {
        try {
            var d = chain[i] ? chain[i].getBackground() : null;
            if (d instanceof android.graphics.drawable.ColorDrawable) return d.getColor();
        } catch (e) { }
    }
    /* 只查这 3 层就兜底是错的：页面自己没设背景色是很常见的写法，那时底色挂在
     * 更外层的容器或窗口/主题上（屏幕上看到的白底就在那儿）—— 直接兜底会取到硬编码
     * 深色，表现就是「手机上看是白底、截出来整张黑」（实测踩过）。所以继续往上找。 */
    var n = v;
    for (var k = 0; k < 40 && n != null; k++) {
        try {
            var pd = n.getBackground();
            if (pd instanceof android.graphics.drawable.ColorDrawable) return pd.getColor();
        } catch (e1) { }
        var up = null;
        try { up = n.getParent(); } catch (e2) { }
        if (up == null) break;
        try { if (!(up instanceof android.view.View)) break; } catch (e3) { break; }
        n = up;
    }
    /* 再问窗口与主题：decor 背景 → 主题的 windowBackground（屏幕上那层底色就是它） */
    try {
        var act = it ? it.a : null;
        if (act != null) {
            var dec = act.getWindow() ? act.getWindow().getDecorView() : null;
            var wd = dec ? dec.getBackground() : null;
            if (wd instanceof android.graphics.drawable.ColorDrawable) return wd.getColor();
            var arr = java.lang.reflect.Array.newInstance(java.lang.Integer.TYPE, 1);
            arr[0] = android.R.attr.windowBackground;
            var ta = act.getTheme().obtainStyledAttributes(arr);
            var td = ta.getDrawable(0);
            if (td instanceof android.graphics.drawable.ColorDrawable) { var c0 = td.getColor(); ta.recycle(); return c0; }
            if (td != null) {
                /* 非纯色（渐变/贴图）：铺到 1x1 位图上采个近似色 */
                var b1 = android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888);
                td.setBounds(0, 0, 1, 1);
                td.draw(new android.graphics.Canvas(b1));
                var c1 = b1.getPixel(0, 0);
                b1.recycle(); ta.recycle();
                if (((c1 >>> 24) & 0xff) !== 0) return c1;
            } else { ta.recycle(); }
        }
    } catch (e4) { }
    /* 真取不到才兜底：用白。深色兜底遇上浅色页面就是一张黑图，白底更安全。
     * （不调 C() 是刻意的，跨文件声明不可靠，踩过好几次） */
    return 0xffffffff | 0;
}
function cmdSnap(o, r, target) {
    if (!target) {
        // The legacy command table is entered on the controller thread too.
        var current = (o && o.name) ? findItem(o.name) : currentItem();
        if (!current) { r.err = "没找到托管界面"; return; }
        vhUi(function () { cmdSnap(o, r, current); });
        if (!r.err) r.data = vhSaveSnapshot(r.data, o, Date.now() + 30000, true);
        return;
    }
    var it = target || ((o && o.name) ? findItem(o.name) : currentItem());
    if (!it) { r.err = "没找到界面" + ((o && o.name) ? ": " + o.name : "（当前没有托管项）"); return; }
    if (!it.hosted || !it.v) { r.err = "「" + it.name + "」没在托管，截不了：先 host / launch"; return; }
    var v = (o && o.whole) ? win.root : ((o && o.full) ? snapContentRoot(it.v) : it.v);   /* whole=整窗；full=拍全滚动内容；默认只画托管视图 */
    var w = v.getWidth(), h = v.getHeight();
    if (w <= 0 || h <= 0) { r.err = "视图还没布局: " + w + "x" + h; return; }
    if (w * h > 8000000) { r.err = "截图超过 800 万像素"; return; }
    var bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
    try {
    var cvs = new android.graphics.Canvas(bmp);
    cvs.clipRect(0, 0, w, h);
    /* ★ 先铺底：否则 full 模式钻到内容视图后卡片外是透明像素。
     * ⚠ 别用 canvas.drawColor(int)：这台的 setColor 一路被拦（IllegalArgumentException: Invalid ID…），
     *   要铺色就 Paint.setARGB + drawRect（跟图里其它地方同一套规避）。 */
    var bgc = snapBgColor(it, v);
    var bgPaint = new android.graphics.Paint();
    bgPaint.setARGB((bgc >>> 24) & 0xff, (bgc >>> 16) & 0xff, (bgc >>> 8) & 0xff, bgc & 0xff);
    cvs.drawRect(0, 0, w, h, bgPaint);
    /* 承载框那层底也要画：弹窗的底色/圆角就在它上面（窗口自己的背景，比如带圆角的白卡片）。
       只画内容视图的话，圆角和卡片底色都不在 → 截出来是"深底上一堆按钮"，跟屏幕上看到的不一样。
       ⚠ 只在"只画托管视图"这一档补画：whole（整窗）那一档画的是 win.root，它自己会把
         承载框连同缩放/位置一起画对 —— 再手动补一层就会按内容尺寸(918×766)糊在窗口画布上，
         表现是"窗口下半截被一张白色大卡片盖住"（踩过）。 */
    try {
        var wbg = (!(o && o.whole) && it && it.wrap) ? it.wrap.getBackground() : null;
        if (wbg) { wbg.setBounds(0, 0, w, h); wbg.draw(cvs); }
    } catch (eWB) { }
    v.draw(cvs);
    /* 裁切：x/y/w/h 给了就切一块出来（1:1，不缩）——看细节用它，别把整页缩着回 */
    var cx = parseInt(o && o.x), cy = parseInt(o && o.y), cw = parseInt(o && o.w), chh = parseInt(o && o.h);
    if (!isNaN(cx) || !isNaN(cy) || !isNaN(cw) || !isNaN(chh)) {
        var x0 = Math.max(0, isNaN(cx) ? 0 : cx), y0 = Math.max(0, isNaN(cy) ? 0 : cy);
        var w0 = Math.min(w - x0, (isNaN(cw) || cw <= 0) ? (w - x0) : cw);
        var h0 = Math.min(h - y0, (isNaN(chh) || chh <= 0) ? (h - y0) : chh);
        if (w0 > 0 && h0 > 0) {
            var cut = android.graphics.Bitmap.createBitmap(bmp, x0, y0, w0, h0);
            if (!bmp.equals(cut)) bmp.recycle();
            bmp = cut; w = w0; h = h0;
        }
    }
    r.data = { item: it.name, frame: bmp, w: w, h: h, whole: !!(o && o.whole), full: !!(o && o.full) };
    bmp = null; // The controller now owns this immutable snapshot.
    } finally { if (bmp) bmp.recycle(); }
}

// An input event is not a layout revision. No queue drain or JS Runnable after posting:
// scripts can replace their content or close themselves from inside an onClick listener.
function vhTapReceipt(data) {
    if (data.code) vhError(data.code, data.message);
    if (data.queued !== true) vhError("TAP_NOT_QUEUED", "ViewHost could not post the tap");
    return { accepted: true, queued: true, applied: false, unknownOutcome: false, result: data };
}

function vhAsyncTap(request, p) {
    var data = vhUi(function () {
        var it = vhTarget(p, true), surface = vhInteractionItem(it);
        vhRequireInteraction(it);
        if (p.text !== undefined) {
            if (typeof p.text !== "string" || !p.text) vhError("INVALID_ARGUMENT", "text must be nonempty");
        } else {
            vhStrictNumber(p, "x", 0, surface.vw - 1);
            vhStrictNumber(p, "y", 0, surface.vh - 1);
        }
        var tap = Packages.com.stardust.autojs.engine.node24.ViewHostTap;
        var receipt = JSON.parse(String(tap.postLocal(surface.v, it.a || null, surface.decor || null,
            JSON.stringify(p), VH_CONFIG.sessionId, VH_ENGINE, VH_CONFIG.generation, request.deadline)));
        receipt.targetId = vhOwnTargetId(it);
        receipt.dialog = surface !== it;
        return receipt;
    });
    if (data.queued) fastScan(3000);
    return vhTapReceipt(data);
}

function cmdTap(o, r) {
    var cands = itemCandidates();
    if (!cands.length) { r.err = "当前没有已托管的界面"; return; }
    if (o.text) {
        /* 按文本时把面板上所有托管界面都找一遍（最上面优先）：叠加显示时，屏幕上看得见的按钮
           往往属于弹窗那一项，而 current 还是底下的页面 → 原来直接报"没找到文本"。 */
        var n = null, used = null, tried = [];
        for (var ci = 0; ci < cands.length && !n; ci++) {
            tried.push(cands[ci].name);
            var t = findByText(cands[ci], String(o.text));
            if (t) { n = t; used = cands[ci]; }
        }
        if (!n) { r.err = "没找到文本: " + o.text + "（找过: " + tried.join(", ") + "）"; return; }
        var hx = n.cx, hy = n.cy, ht = n.text, hc = n.cls;
        postToWin(function () { dispatchTap(used, hx, hy); });   // 触摸必须回主线程
        r.data = { hit: ht, x: hx, y: hy, cls: hc, item: used.name, async: true };
    } else if (o.x !== undefined && o.y !== undefined) {
        var entry = cands[0];
        var tx = Math.round(Number(o.x)), ty = Math.round(Number(o.y));
        if (isNaN(tx) || isNaN(ty)) { r.err = "tap 坐标无效: " + o.x + "," + o.y; return; }
        postToWin(function () { dispatchTap(entry, tx, ty); });
        r.data = { x: tx, y: ty, item: entry.name, async: true };
    } else r.err = "tap 需要 text 或 x/y";
}

function cmdSwipe(o, r) {
    var e2 = currentItem();
    if (!e2) { r.err = "当前没有已托管的界面"; return; }
    var sx1 = Math.round(Number(o.x1)), sy1 = Math.round(Number(o.y1)), sx2 = Math.round(Number(o.x2)), sy2 = Math.round(Number(o.y2));
    if ([sx1, sy1, sx2, sy2].some(isNaN)) { r.err = "swipe 坐标无效"; return; }
    postToWin(function () { dispatchSwipe(e2, sx1, sy1, sx2, sy2); });
    r.data = { ok: 1, async: true };
}

function tvText(v) { try { return v instanceof android.widget.TextView ? String(v.getText() || "") : ""; } catch (e) { return ""; } }
/* 一个视图（或它子树里）第一段非空文本 —— label 经常被包在容器里 */
function firstTextIn(v, depth) {
    if (!v || depth > 4) return "";
    var t = tvText(v); if (t) return t;
    if (v instanceof android.view.ViewGroup) {
        try { for (var i = 0; i < v.getChildCount(); i++) { var r = firstTextIn(v.getChildAt(i), depth + 1); if (r) return r; } } catch (e0) { }
    }
    return "";
}
/* 输入框的"最近标签"：同层往前找**最近的**那段文本（只有往前什么都没有，才往后看），还没有就上移一层同理，最多 4 层。
 * ⚠ 不可写成"同级任一段文本算命中"：平铺布局 [用户名][框0][备注][框1] 皆为兄弟，那样"备注"会同时命中框 0，
 *   导致文字写入错误的输入框。 */
function nearLabel(et) {
    var v = et;
    for (var up = 0; up < 4; up++) {
        var p = null; try { p = v.getParent(); } catch (e1) { }
        if (!p || !(p instanceof android.view.ViewGroup)) return "";
        var k = -1, n = 0;
        try { n = p.getChildCount(); for (var i = 0; i < n; i++) if (p.getChildAt(i) === v) { k = i; break; } } catch (e2) { }
        if (k >= 0) {
            for (var b = k - 1; b >= 0; b--) { var tb = firstTextIn(p.getChildAt(b), 0); if (tb) return tb; }
            for (var f = k + 1; f < n; f++) { var tf = firstTextIn(p.getChildAt(f), 0); if (tf) return tf; }
        }
        v = p;
    }
    return "";
}
/* 在每个候选界面上挑输入框；返回 {item, ets, info, pick, how} 或 null */
function pickEditOn(item, kw) {
    var ets = [];
    try { ets = findEditTexts(item); } catch (e0) { return null; }
    if (!ets.length) return null;
    var info = [];
    for (var i = 0; i < ets.length && i < 8; i++) {
        var h = ""; try { h = String(ets[i].getHint() || ""); } catch (eH) { }
        info.push({ i: i, hint: h, text: tvText(ets[i]), label: nearLabel(ets[i]) });
    }
    var pick = { i: 0, how: "默认第 0 个输入框" }, matched = !kw;
    if (kw) {
        var hit = null;
        for (var qh = 0; qh < info.length && !hit; qh++) if (info[qh].hint && info[qh].hint.indexOf(kw) >= 0) hit = { i: qh, how: "按 hint「" + info[qh].hint + "」" };
        for (var qc = 0; qc < info.length && !hit; qc++) if (info[qc].text && info[qc].text.indexOf(kw) >= 0) hit = { i: qc, how: "按输入框自身内容" };
        for (var ql = 0; ql < info.length && !hit; ql++) if (info[ql].label && info[ql].label.indexOf(kw) >= 0) hit = { i: ql, how: "按旁边的 label「" + info[ql].label + "」" };
        if (hit) { pick = hit; matched = true; }
    }
    return { item: item, ets: ets, info: info, pick: pick, matched: matched };
}
function cmdSetText(o, r) {
    /* 候选界面按"最上面优先"过一遍：命中关键字的那一项就用它（关键字没匹配上的项只作兜底），
       这样叠在管理台上的弹窗里的输入框也能直接填，不必先切 current。 */
    var cands = itemCandidates();
    if (!cands.length) { r.err = "当前没有已托管的界面"; return; }
    var kw = o.text ? String(o.text) : "";
    var best = null, fallback = null;
    for (var ci = 0; ci < cands.length; ci++) {
        var pk = pickEditOn(cands[ci], kw);
        if (!pk) continue;
        if (pk.matched) { best = pk; break; }
        if (!fallback) fallback = pk;
    }
    var use = best || fallback;
    if (!use) { r.err = "界面里没有输入框"; return; }
    var ets = use.ets, info = use.info;
    var tgt = 0, how = use.pick.how;
    if (kw && !use.matched) how = "没匹配上「" + kw + "」→ 退化为第 0 个输入框（请核对）";
    var pick = ets[0];
    if (use.matched) { tgt = use.pick.i; pick = ets[tgt]; }
    for (var z = 0; z < ets.length; z++) if (ets[z] === pick) { tgt = z; break; }
    if (o.index !== undefined) {
        tgt = Math.min(Math.max(0, Math.round(Number(o.index)) || 0), ets.length - 1);
        pick = ets[tgt]; how = "按 index";
    }
    var tval = String(o.value === undefined ? "" : o.value);
    var pe = pick;
    postToWin(function () {                       // 赋值也必须回主线程
        try {
            pe.setText(tval);
            pe.setSelection(pe.getText().length());
        } catch (e2) { logAlways("setText fail: " + e2); }
    });
    r.data = { value: tval, item: use.item.name, count: ets.length, target: tgt, by: how, boxes: info, async: true };
}

/* ---------- 双击退出开关：内存属性 + 文件双写 ----------
 * 本机（Pro 9.3.11-0）没有 files.name，一律用 files.getName；开与关都要写（false 写 "0" 并删文件），
 * 否则上一次的残留值会让双击返回误杀；读时属性优先、文件兜底（属性表随服务重启丢失）。 */
function exitFlagBase(f2) {
    try { var b = files.getName(String(f2 || "")); if (b) return b; } catch (e0) { }
    return String(f2 || "").split("/").pop();
}
function markExitFlag(f2, on) {
    if (!f2) return;
    var base = exitFlagBase(f2), flag = "/sdcard/.vh_exit_flag_" + base;
    try { java.lang.System.setProperty("vh_exit_" + f2, on ? "1" : "0"); } catch (e1) { }
    try { java.lang.System.setProperty("vh_exit_" + base, on ? "1" : "0"); } catch (e2) { }
    try { if (on) files.write(flag, "1"); else if (files.exists(flag)) files.remove(flag); } catch (e3) { logAlways("双击退出标记写失败: " + e3); }
}
function exitFlagOn(f2) {
    if (!f2) return false;
    var base = exitFlagBase(f2);
    try { if (java.lang.System.getProperty("vh_exit_" + f2) === "1") return true; } catch (e0) { }
    try { if (base && java.lang.System.getProperty("vh_exit_" + base) === "1") return true; } catch (e1) { }
    try { if (base && files.exists("/sdcard/.vh_exit_flag_" + base)) return true; } catch (e2) { }
    return false;
}
/* 同一个文件有两种写法（/sdcard/… 与 /storage/emulated/0/…）：杀脚本时归一化再比，
   原来只认字符串完全相等 → 换个写法就 killed=0，脚本其实还在跑。 */
function normPath(p) {
    var s = String(p || "");
    if (!s) return "";
    s = s.replace(/^\/storage\/emulated\/0\//, "/sdcard/").replace(/^\/storage\/self\/primary\//, "/sdcard/");
    return s.replace(/^\/sdcard\/sdcard\//, "/sdcard/");
}

/* {"op":"launch"}：起脚本（已有界面则复用）→ 等界面入册 → 托管。被拆成三段小函数 */
function launchReuse(existing, o, r) {
    /* 复用路径同样要记 file 并写退出开关，否则之后的双击退出与「按文件杀脚本」都不认这个界面。 */
    if (o.file) existing.file = String(o.file);
    markExitFlag(String(o.file || existing.file || ""), o.exit_on_double_back === "1");
    if (o.host !== false) {
        doHost(existing);
        for (var k8 = 0; k8 < 20 && !existing.hosted; k8++) sleep(60);   // 别写死 sleep(900)，挂上就走
    }
    r.data = { ui_: existing.name, hosted: !!existing.hosted, reused_: true };
}

function launchFresh(f2, nameKey, o, r) {
    var before = reg.slice();          // 按**对象身份**认"老面孔"：原来存的是名字列表，同名界面会把新界面顶掉（见下）
    /* 给"想彻底不闪"的目标脚本留个标记（内存两条，不落盘）+ 透传双击退出开关 */
    silentUntil = Date.now() + 30000;   // 这 30 秒内新建的界面：创建即自隐（第一帧前就 alpha=0）
    try { engines.myEngine().put("viewhost_headless", "1"); } catch (eh) { }
    /* ⚠ engines.myEngine().put/getTag 实测不生效 —— 用进程内存属性表（唤醒门同款）+ 文件兜底；
       开和关都写，覆盖上一次留下的残留值。 */
    markExitFlag(f2, o.exit_on_double_back === "1");
    try { engines.execScriptFile(f2, { path: files.dirname(f2), arguments: { viewhost_headless: "1", viewhost_exit_on_double_back: String(o.exit_on_double_back || "0") } }); } catch (e) { r.err = "起脚本失败: " + e; return; }
    var waitSec = Number(o.wait) > 0 ? Number(o.wait) : 20;
    var newItem = null;
    /* 两点约束：① 等待按时间算（每拍还带一次约 90ms 的 sync，按次数算会超时数倍）；
     * ② 认"新面孔"按对象身份，带 name 时只在新面孔里挑（同名界面会让按名字比对的写法失效）。 */
    var deadline = Date.now() + waitSec * 1000;
    while (Date.now() < deadline && !newItem) {
        sleep(25);
        sync();
        for (var q2 = 0; q2 < reg.length; q2++) {
            if (reg[q2].dead) continue;
            if (before.indexOf(reg[q2]) >= 0) continue;                 // 老面孔，跳过
            if (nameKey && reg[q2].name.indexOf(nameKey) < 0) continue;
            newItem = reg[q2]; break;
        }
    }
    if (newItem) newItem.file = f2;   // 双击退出判定要用
    if (!newItem) { silentUntil = 0; r.err = "等了 " + waitSec + " 秒没等到新界面"; return; }   // 界面没起来就把"新界面一律自隐"的 30s 窗口撤掉，否则这 30s 里用户自己开的界面也会被抹透明+压后台
    if (o.host !== false) {
        /* content 还空着就等（脚本在 setContentView），否则 doHost "拿不到内容视图" 放弃 */
        for (var kc = 0; kc < 120 && !refreshItemView(newItem); kc++) sleep(25);
        try {   // 诊断：脚本自己有没有先把窗口抹透明
            var gA = winGlobal(); var iA = findWinIndex(newItem.a.getWindow().getDecorView());
            if (iA >= 0) logAlways("宿主窗口 alpha=" + gA.params.get(iA).alpha + (gA.params.get(iA).alpha === 0 ? "（自隐）" : "（这边藏）"));
        } catch (eA) { }
        hideHostWin(newItem);                  // 先藏再搬：预检要走整棵树要几十毫秒
        doHost(newItem);
        for (var k9 = 0; k9 < 20 && !newItem.hosted; k9++) sleep(60);   // 盯"真挂上了没"
    }
    if (newItem.hosted) silentUntil = 0;      // 已经托管上了：smart 档靠 findHosted() 继续兜，不必再挂这 30s 窗口
    r.data = { ui_: newItem.name, hosted: !!newItem.hosted };
    if (!newItem.hosted && newItem.hostBlocked) r.data.why = newItem.hostBlocked.advice;
    try { engines.myEngine().put("viewhost_headless", ""); } catch (eh3) { }
}

function cmdLaunch(o, r) {
    var f2 = String(o.file || "");
    var nameKey = o.name ? String(o.name) : null;
    if (!f2 || !files.exists(f2)) { r.err = "找不到脚本: " + f2; return; }
    var existing = null;
    if (nameKey) for (var e0 = 0; e0 < reg.length; e0++) {
        if (reg[e0].dead || reg[e0].name.indexOf(nameKey) < 0) continue;
        /* 同名 ≠ 同一脚本：上一个脚本留下的同名界面仍在时，直接复用会误报 reused。记过 file 的必须文件一致。 */
        if (!reg[e0].file || normPath(reg[e0].file) === normPath(f2)) { existing = reg[e0]; break; }
        logAlways("同名但文件不同（" + reg[e0].file + "）→ 不复用，按新脚本起");
    }
    if (existing && o.reload === true) {
        /* reload=true：先按文件停掉运行中的实例再重新起（复用判定只看路径，改了脚本内容不会重载）。 */
        var rk = stopEngines(function (src) { return normPath(src) === normPath(f2); });
        logAlways("launch reload → 先停旧实例 ×" + rk);
        if (rk) { sleep(200); try { sync(); } catch (eRS) { } }
        existing = null;
    }
    if (existing) launchReuse(existing, o, r);
    else launchFresh(f2, nameKey, o, r);
}

function cmdBanwake(o, r) {
    if (o.on !== undefined) {
        banWake = !!o.on;
        logAlways("banWake=" + banWake + (banWake ? "（宿主不唤起）" : "（允许宿主露脸）"));
    }
    if (o.mode !== undefined) {
        banWakeMode = (String(o.mode) === "always") ? "always" : "smart";
        logAlways("banWakeMode=" + banWakeMode);
    }
    if (o.back !== undefined) {
        backOnCreate = !!o.back;
        logAlways("backOnCreate=" + backOnCreate + (backOnCreate ? "（新界面创建即压后台）" : "（不压，只抹透明）"));
    }
    r.data = { banWake: banWake, mode: banWakeMode, back: backOnCreate, autoHiddenCount: autoHiddenCount, silentLeftMs: Math.max(0, silentUntil - Date.now()) };
}

function cmdWake(o, r) {
    if (o.on !== undefined) {
        wakeHost = !!o.on;
        logAlways("wakeHost=" + wakeHost + "（" + (wakeHost ? "允许后台唤起宿主" : "禁止后台唤起宿主") + "）");
    }
    var restoreN = (o.on === undefined || o.now === true) ? restoreBackedOffHosts(true) : 0;
    var pendingBack = 0;
    for (var iw = 0; iw < reg.length; iw++) if (reg[iw].backedOff && !reg[iw].dead && reg[iw].a) pendingBack++;
    r.data = { wakeHost: wakeHost, restore_: restoreN, pendingBack: pendingBack };
}

function cmdKill(o, r) {
    var me = engines.myEngine().id;
    var stoppedN = stopEngines(function (src, eng) { return src.indexOf("viewhost.js") >= 0 && eng.id !== me; });
    r.data = { stopOthers_: stoppedN };
}

function cmdHostWindow(o, r) {
    var idx2 = -1;
    if (o.index !== undefined && o.index !== null) idx2 = Number(o.index);
    else if (o.cls) idx2 = findWinByClsExclActivity(String(o.cls));   // 跳过 Activity 自己的窗口（类名同样是 DecorView）
    if (idx2 < 0) r.err = "没找到匹配的窗口";
    else r.data = hostWindow(idx2);
}

function cmdFinish(o, r) {
    var itF = null;
    if (o.name) { for (var iff = 0; iff < reg.length; iff++) if (reg[iff].name.indexOf(o.name) >= 0) { itF = reg[iff]; break; } }
    if (!itF) itF = currentItem();
    if (!itF || !itF.a) { r.err = "没有可结束的 Activity 界面"; return; }
    var hitF = itF;
    if (hitF.hosted) doUnhost(hitF);
    postToWin(function () { try { hitF.a.finish(); logAlways("finish " + hitF.name); } catch (e) { logAlways("finish fail: " + e); } });
    r.data = { finishing: hitF.name };
}

/* back 键的分派：双击判定 + 退出开关（详情见 cmdKey 内注释） */
function dispatchBackKey(itk, r) {
    var act0 = itk.a;
    var engName = itk.name;
    var now = Date.now();
    if (now - (itk._lastBack || 0) < 600) {
        itk._lastBack = 0;
        /* 开关：默认【不】真退出（防误杀用 back 做导航的脚本）。
         * 只对带 viewhost_exit_on_double_back=1 的脚本生效（launch 时写入进程属性表）。 */
        /* 开关查询：内存属性 + 文件双查 */
        var allowExit = exitFlagOn(itk.file || "");
        if (!allowExit) {
            logAlways("双击返回：脚本未开 viewhost_exit_on_double_back → 只派发不退出");
            sendKeyToActivity(act0, android.view.KeyEvent.KEYCODE_BACK);
            r.data = { key: "back", via: "dispatchKeyEvent", note_: "双击退出未开启（脚本需带 viewhost_exit_on_double_back=1）", async: true };
            return;
        }
        var targetFile = itk.file;   // 按文件路径杀（不再硬编码管理台）
        var tNorm = normPath(targetFile);
        var killed = targetFile ? stopEngines(function (src) { return src === targetFile || (tNorm && normPath(src) === tNorm); }) : 0;
        logAlways("双击返回 → 真退出 " + engName + "（forceStop ×" + killed + "）");
        if (killed > 0) markExitFlag(targetFile, false);      // 标记用掉了就撤，别让下次不带开关的重跑被残留误杀
        r.data = { key: "back", via: "double-back-forcestop", killed: killed, async: true };
        return;
    }
    itk._lastBack = now;
    sendKeyToActivity(act0, android.view.KeyEvent.KEYCODE_BACK);
    r.data = { key: "back", via: "dispatchKeyEvent", async: true };
}

var KEY_CODES = { home: 3, back: 4, enter: 66, del: 67, tab: 61, up: 19, down: 20, left: 21, right: 22, esc: 111 };

function cmdKey(o, r) {
    var kv = String(o.value || "back").toLowerCase();
    var itk = currentItem();
    if (!itk) { r.err = "当前没有已托管的界面"; return; }
    if (kv === "back" && itk.a) { dispatchBackKey(itk, r); return; }
    var kcode = KEY_CODES[kv] || Number(o.code) || 66;
    postToWin(function () {
        var dn = null, up = null;
        try {
            dn = new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, kcode);
            up = new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, kcode);
            itk.v.dispatchKeyEvent(dn);
            itk.v.dispatchKeyEvent(up);
        } catch (e3) { logAlways("key fail: " + e3); }
        try { if (dn) dn.recycle(); if (up) up.recycle(); } catch (eR) { }
    });
    r.data = { key: kv, code: kcode, via: "view.dispatchKeyEvent", async: true };
}

function cmdStart(o, r) {
    /* 以真窗口拉起界面 —— 补浮窗缺的窗口身份（新 Activity 天生带 IME/返回/Dialog） */
    var ii = null;
    if (o.cls) {
        try {
            var cn = String(o.cls);
            if (cn.indexOf(".") <= 0) cn = context.getPackageName() + "." + cn;
            var klass = null;
            try { klass = context.getClassLoader().loadClass(cn); }   // 应用类必须用 App 的类加载器
            catch (e1) { klass = java.lang.Class.forName(cn); }
            ii = new android.content.Intent(context, klass);
        } catch (e) { r.err = "类名找不到: " + o.cls; return; }
    } else {
        ii = new android.content.Intent(String(o.action || "android.intent.action.MAIN"));
        if (o.uri) ii.setData(android.net.Uri.parse(String(o.uri)));
    }
    ii.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
    try { if (o.extras) for (var ke in o.extras) if (Object.prototype.hasOwnProperty.call(o.extras, ke)) ii.putExtra(String(ke), String(o.extras[ke])); } catch (e) { }
    var itS = currentItem();
    try {
        if (itS && itS.a) itS.a.startActivity(ii); else context.startActivity(ii);
        r.data = { started: o.cls || o.action || "MAIN", via: "real-window" };
    } catch (e) { r.err = String(e).substring(0, 160); }
}

/* ================= 指令表：op → handler（新指令只需加一行 + 写 handler） ================= */
var COMMANDS = {
    state: cmdState, host: cmdHost, unhost: cmdUnhost, restore: cmdRestore,
    query: cmdQuery, snap: cmdSnap, bar: cmdBar, fit: cmdFit, resize: cmdResize, tap: cmdTap, swipe: cmdSwipe, setText: cmdSetText,
    launch: cmdLaunch, banwake: cmdBanwake, wake: cmdWake, kill: cmdKill,
    hostWindow: cmdHostWindow, finish: cmdFinish, key: cmdKey, start: cmdStart
};

/* 指令分派入口：查表 → 调 handler → 统一错误处理。exit 不进表（pollRequests 里提前拦截） */
function exec(o) {
    var r = { seq: o.seq || 0, op: String(o.op) };
    try {
        var fn = COMMANDS[r.op];
        if (fn) fn(o, r);
        else r.err = "未知指令: " + o.op;
    } catch (e) { r.err = String(e); }
    /* 子处理器把错误塞在 data.err 里（query/hostWindow 之类）→ 统一提到外层，别装作成功 */
    if (!r.err && r.data && r.data.err) { r.err = String(r.data.err); r.data = null; }
    if (!r.err) r.ok = true;
    return r;
}

function stateData() {
    var it = currentItem();
    var items = reg.map(function (x) {
        return { name: x.name, file: x.file || null, hosted: x.hosted, current: (it === x), blocked: x.hostBlocked ? (x.hostBlocked.hits[0] || "risky") : null, vw: x.vw || 0, vh: x.vh || 0 };
    });
    return {
        pid: android.os.Process.myPid(),
        auto: autoHost, back: autoBack, wakeHost: wakeHost, banWake: banWake, banWakeMode: banWakeMode, backOnCreate: backOnCreate, selfHide_: autoHiddenCount, collapsed: collapsed,
        fit: fitMode, zoom: zoomV, scale: appliedScale, zoomMax: zoomMax,
        focusMode: focusMode, winFocused: winFocused, log: logLevel, safety: safetyMode, bar: barMode, stack: stackMode, autoWin: autoWin, autoName: autoName, skin: skin, dim: dimStyle, foldDeal: foldPolicy, fitUni: uniFit,
        resizePerf_: { moves: resizePerf.moves, mergedMoves: resizePerf.mergedMoves, frames: resizePerf.frames,
            fitPasses: resizePerf.fitPasses, geometryUpdates: resizePerf.geometryUpdates,
            attaches: resizePerf.attaches, detaches: resizePerf.detaches,
            maxFrameMs: resizePerf.maxFrameMs, totalFrameMs: resizePerf.totalFrameMs },
        winW: setW, winH: setH, window: localWindowState(), fastScanning: (Date.now() < fastScanUntil),
        hostAreaH_: (function () { try { return win.hostArea.getHeight(); } catch (e) { return -1; } })(),   /* 托管区实际高（setH=0 时由内容撑） */
        barTitleW_: (function () { try { return win.bTitle.getWidth(); } catch (e) { return -1; } })(),     /* 顶栏标题实际可用宽：太小说明按钮挤了 */
        barBtnW_: (function () { try { return win.bZoomOut.getWidth(); } catch (e) { return -1; } })(),      /* 一个按钮的宽（应为 px(22)） */
        barDrag_: (function () {   /* 把手居中检查：dx/dy 不为 0 就是偏了（dot 方块里最容易偏） */
            try {
                var b = win.bar, d = win.bDrag;
                return "dx=" + (d.getLeft() - Math.round((b.getWidth() - d.getWidth()) / 2))
                    + " dy=" + (d.getTop() - Math.round((b.getHeight() - d.getHeight()) / 2))
                    + " bar=" + b.getWidth() + "x" + b.getHeight() + " 把手=" + d.getWidth() + "x" + d.getHeight();
            } catch (e) { return "-"; }
        })(),
        /* 顶栏文字与行数：窗口缩窄时标题会被挤，这里能直接看出来有没有折行（>1 就是折了） */
        barTitle_: (function () { try { return String(win.bTitle.getText()); } catch (e) { return ""; } })(),
        barLines: (function () { try { return win.bTitle.getLineCount(); } catch (e) { return -1; } })(),
        hosted: items.filter(function (x) { return x.hosted; }).length,
        current: it ? it.name : null,
        items: items
    };
}



/* ---------------- 浮窗 UI（极简：一行细条 + 托管区） ---------------- */
function updateTitle() {
    try {
        var it = currentItem();
        var name = it ? it.name : "无界面";
        var r2 = function (v) { return Math.round(v * 100) / 100; };    // 0.435×/0.5× → 0.44/0.5×，省一半宽度
        var zs = (fitMode === "scale")
            ? (Math.abs(appliedScale - zoomMax) > 0.001 ? (r2(appliedScale) + "/" + r2(zoomMax) + "×") : (r2(appliedScale) + "×"))
            : "拉伸";
        /* 窄窗时按**实际可用宽度**决定名字留几个字、比例还写不写 ——
         * 原来固定截 8 个字 + 必带比例，窗口缩到 292 时标题被挤成 "▾ Sc"（实测）。
         * 先估一个每字宽度（字号 px × 1.0，汉字/省略号偏宽，留点余量），再决定怎么截。 */
        var avail = 0;
        try { avail = win.bTitle.getWidth(); } catch (eW) { }
        if (!(avail > 0)) avail = (setW > 0 ? setW : px(648)) - px(320);     // 还没布局：按窗宽估
        var pxPerChar = 0;
        try { pxPerChar = Math.max(8, win.bTitle.getTextSize() * 1.0); } catch (eS) { }
        if (!(pxPerChar > 0)) pxPerChar = 14;
        var mark = collapsed ? "▸ " : "▾ ";
        var zsW = zs.length * pxPerChar * 0.62 + pxPerChar * 1.2;            // 比例多是数字/符号，窄一些
        var useZs = (avail - pxPerChar * 2) > zsW + pxPerChar * 4;           // 至少给名字留 4 个字的位才带比例
        var budget = avail - (useZs ? zsW : 0) - pxPerChar * 1.5;
        var maxChars = Math.floor(budget / pxPerChar);
        if (maxChars < 2) maxChars = 2;
        if (name.length > maxChars) name = name.substring(0, Math.max(1, maxChars - 1)) + "…";
        var title = mark + name + (it && useZs ? ("  " + zs) : "");
        if (String(win.bTitle.getText()) !== title) win.bTitle.setText(title);
    } catch (e) { }
}

function fold() {
    collapsed = !collapsed;
    try { logAlways("fold → collapsed=" + collapsed + " 调用栈: " + String((new Error()).stack || "").replace(/\n/g, " | ").substring(0, 260)); } catch (eF) { }
    /* ⚠ 碰视图一律回 UI 线程：这个函数被两条路调用 —— 顶栏标题点击（ui.js 里已经是 postToWin(fold)）
       和 bar 指令（脚本线程）。整批 post 一次，两条路都安全（重复 post 只是多排一趟，无副作用）。 */
    postToWin(function () {
        if (collapsed && typeof vhReleaseEditor === "function") vhReleaseEditor();
        try { win.panel.setVisibility((collapsed || barMode === "dot" || !panelShouldShow()) ? 8 : 0); } catch (e) { logAlways("折叠面板失败: " + e); }
        positionResizer();            // 折起来只剩顶栏，手柄会压在 ✕ 上 → 收起来
        updateTitle();
    });
}

/* 注意：不能往浮窗对象上挂自定义属性（Floaty$JsRawWindow 是 Java 对象代理，会抛
 * "has no public instance field or method"），拖拽状态用普通变量 */
var dragX = 0, dragY = 0, winX = 0, winY = 0;
var movedFar = false;
var pressAt = 0;
var fastScanUntil = 0;      // 到什么时候为止用"快扫"（点过界面后的 1.6 秒内 120ms 扫一次，弹窗一出现就抓住）
var barW0 = null;    // 顶栏 XML 原始 w/h（首次抓），dot↔full 来回切时要还回去
function fastScan(ms) { fastScanUntil = Date.now() + (ms || 1600); }
var foldPolicy = "single";     // 定成常量：折叠时来了内容只露它自己
var dimStyle = true;       // 叠加时给下面那层压暗（就像宿主里的对话框遮罩）；false 则不压
var skin = "dark";         // 定成常量：暗色半透明
var stackMode = true;      // 定成常量：叠加显示（后面的盖前面上）
var barMode = "full";        // full = 整条控制条；dot = 只留一个小方块（点一下就切）
var barDotPx = 72;           // dot 方块边长（px，约 28dp）；嫌大/小就改这个数（把手见 ui.js 的 styleDrag）
var showTabs = false;        // 多托管项时那条切换列表：默认不显示（要显示改成 true）。
                             // 不显示时怎么切：{"op":"host","name":"xxx"} 会把那项提到最前（showOnly）
