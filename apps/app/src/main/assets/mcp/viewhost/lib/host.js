/* host.js —— 托管核心：界面登记与存活检查、视图搬运/还原、控件树自省、触摸与赋值、窗口(Dialog/PopupWindow)托管、AndroidX 预检 */
function cleanPlaceholders(cv) {
    try {
        for (var i = cv.getChildCount() - 1; i >= 0; i--) {
            var c = cv.getChildAt(i);
            var t = null; try { t = c.getTag(PH_KEY); } catch (e) { }
            if (t != null) cv.removeView(c);
        }
    } catch (e) { }
}

/* 项失效时承载框（wrap，叠加时铺了白底）必须一并摘掉，否则面板里留白块。 */
function removeWrap(it) {
    if (!it) return;
    if (it.savedLayout) {          // 折叠时"只露它自己"用过的临时尺寸 → 还回去
        try {
            setH = it.savedLayout.h0;
            stackMode = it.savedLayout.stack0;
            cur = it.savedLayout.cur0;
            postToWin(function () { try { applySize(0, 0); applyBar(); } catch (e) { } });   // 尺寸/形态还回去
            logVerbose("弹窗关掉 → 尺寸/叠加已还原");
        } catch (eRestore) { logAlways("还原临时尺寸失败: " + eRestore); }
        it.savedLayout = null;
    }
    postToWin(function () { releaseDeadWrap(it); });
}

// Only a background ScriptExecuteActivity knows which dialogs this page owns.
// The layer is a sibling of the content so default snapshots stay target-local.
function bindPageDialogs(it) {
    if (!it.background || !it.a || typeof it.a.setHostedDialogContainer !== "function") return;
    var layer = new android.widget.FrameLayout(it.v.getContext());
    it.wrap.addView(layer, new android.widget.FrameLayout.LayoutParams(it.vw, it.vh));
    it.dialogLayer = layer;
    it.a.setHostedDialogContainer(layer);
}
function unbindPageDialogs(it) {
    if (!it.dialogLayer) return;
    it.a.setHostedDialogContainer(null);
    it.wrap.removeView(it.dialogLayer);
    it.dialogLayer = null;
}
function releaseDeadWrap(it) {
    unwatchFocus(it);
    try {
        unbindPageDialogs(it);
        if (typeof VH_CONFIG !== "undefined" && it.v) {
            if (it.cv && vhSame(it.cv.getTag(TAG_KEY),it.v)) it.cv.setTag(TAG_KEY,null);
            if (it.ph && it.cv && vhSame(it.ph.getParent(),it.cv)) it.cv.removeView(it.ph);
            if (it.wrap && vhSame(it.v.getParent(),it.wrap))
                Packages.com.jdkshen.aijspro.viewhost.ViewHostGeometry.restoreTransforms(it.v);
        }
    } finally {
        if (it.wrap) {
            var parent = it.wrap.getParent();
            if (parent) parent.removeView(it.wrap);
            // A delayed callback must never pull the new Activity's View out of its new parent.
            if (it.v) it.wrap.removeView(it.v);
        }
    }
}

/* ---- 窗口项（Dialog / PopupWindow）的清除时机 ----
 * 弹窗 dismiss 时，承载框（wrap，叠加模式铺了白底）会空留在托管区，等存活检查才发现，观感是一块白块。
 * 解法：给弹窗根视图挂 View.OnAttachStateChangeListener；dismiss 触发 onViewDetachedFromWindow（UI 线程），
 *       当场摘掉承载框。 */
function attachWinListener(it) {
    if (!it || !it.decor || it.winLsn_) return;
    try {
        it.winLsn_ = new android.view.View.OnAttachStateChangeListener({
            onViewAttachedToWindow: function (v) { },
            onViewDetachedFromWindow: function (v) {
                if (it.dead) return;                      // 回调在 UI 线程：只标状态 + post，视图操作交给 postToWin
                dropWinItem(it, "弹窗关掉");
            }
        });
        it.decor.addOnAttachStateChangeListener(it.winLsn_);
    } catch (e) { it.winLsn_ = null; logAlways("挂窗口监听失败: " + e); }
}

/* 窗口项是否存活：用它的根视图（decor）在 mViews 里查，不按索引比较（索引会随窗口增删移位而误杀）。 */
function winAlive(it) {
    /* ⚠ 必须全表扫（不可设上限）：漏找自己的 DecorView 会被误判"窗口没了"，弹窗内容会从面板消失。
       隐藏记录按 decor 记账后，这里无需再跟着下标搬家。 */
    try {
        var g = winGlobal();
        for (var i = 0; i < g.views.size(); i++) {
            var v = g.views.get(i);
            if (v && v.equals(it.decor)) { it.winIdx = i; return v.isAttachedToWindow(); }
        }
    } catch (e) { }
    // A missing or temporarily unreadable table is not a detach notification.
    return !!it.restoreRecord && !!it.decor && it.decor.isAttachedToWindow();
}

/* 摘掉失效窗口项：标 dead，post 到浮窗线程摘承载框并重排面板。 */
function dropWinItem(it, why_) {
    if (!it || it.dead) return;
    it.dead = true;
    it.wasHosted = !!it.hosted;
    it.hosted = false;
    dirty = true;
    logAlways("移除窗口项（" + why_ + "）: " + it.name);
    postToWin(function () {
        try {
            if (it.winLsn_) { try { it.decor.removeOnAttachStateChangeListener(it.winLsn_); } catch (e0) { } it.winLsn_ = null; }
            if (it.wrap || it.wasHosted) removeWrap(it);      // 摘 wrap + 摘内容 + 还折叠时的临时尺寸
            if (it.wasHosted && typeof vhHideEndedHost === "function") vhHideEndedHost();
            it.wasHosted = false;
            it.wFlagsOff = false;                             // 窗口都没了，触摸/焦点参数不用还
        } catch (e) { logAlways("收窗口项失败: " + e); }
        relayoutPanel();
    });
}

/* 摘掉一项后立即重排托管区。 */
function relayoutPanel() {
    try {
        if (stackMode) { applyStack(); return; }
        postToWin(function () {
            /* 走 applyStack 而不是光 removeAllViews：它顺手把托管区高度还成"按内容撑"（
               否则全还原后那个显式高度留着，窗口就一直停在最后一页那么高、底下留一片空黑）。 */
            try { var ci = currentItem(); if (ci) applyFit(ci); else { if (!sizePinned) setH = 0; applyStack(); } } catch (e) { logAlways("排面板失败: " + e); }
        });
    } catch (e2) { logAlways("排面板失败2: " + e2); }
}

/* 每拍快查窗口项（只碰 mViews，代价很小）：监听未挂上时白块也只闪 <100ms，不必等 sync。 */
function quickCheckWins() {
    var any_ = false;
    for (var i = 0; i < reg.length; i++) if (reg[i].winIdx !== undefined && reg[i].winIdx !== null && !reg[i].dead) { any_ = true; break; }
    if (!any_) return false;
    for (var j = 0; j < reg.length; j++) {
        var it = reg[j];
        if (it.winIdx === undefined || it.winIdx === null || it.dead) continue;
        if (!winAlive(it)) dropWinItem(it, "窗口没了");
    }
    return true;
}

/* 从 reg 里摘掉死项，并把 cur 修正到存活项。 */
function pruneDead() {
    var has_ = false;
    for (var i = 0; i < reg.length; i++) if (reg[i].dead) { has_ = true; break; }
    if (!has_) return false;
    var orig_ = (cur >= 0 && cur < reg.length) ? reg[cur] : null;
    var removedHost = false;
    reg = reg.filter(function (x) {
        if (!x.dead) return true;
        if (typeof vhRetireTarget === "function") vhRetireTarget(x);
        // Window detach is handled by dropWinItem. Activity death can also
        // arrive via the runtime watchdog, which never calls sync().
        if (x.a && (x.hosted || x.hosting || x.restoreRecord)) {
            x.hosted = false; x.hosting = false; x.restoreRecord = null;
            x.restoreOutcome = "target_gone";
            removeWrap(x);
            removedHost = true;
        }
        return false;
    });
    cur = orig_ ? reg.indexOf(orig_) : -1;
    if (removedHost) {
        if (typeof vhHideEndedHost === "function") postToWin(vhHideEndedHost);
        relayoutPanel();
    }
    return true;
}

/* 孤儿窗口自愈：viewhost 意外死亡时，已搬走的弹窗可能停在"原窗口移出屏幕 / 宿主窗 alpha=0"的半还原态。
 * 重启后第一轮 sync 扫窗口表，见异常参数即复位为可见、可触摸。 */
var _healed = false;
function orphanWinHeal() {
    if (_healed) return;
    _healed = true;   // 只在启动后第一轮跑（之后有正常看门，不需要）
    try {
        var g = winGlobal();
        var fixN_ = 0;
        for (var i = 0; i < g.params.size(); i++) {          // 全表扫（原来卡在 16 个，第 17 个以后的孤儿窗口救不回来）
            var p = g.params.get(i), v = g.views.get(i);
            if (!p || !v) continue;
            try {
                var cn = String(v.getClass().getName());
                if (cn.indexOf("Popup") < 0 && cn.indexOf("DecorView") < 0) continue;
                if (p.type !== 2 && !(p.type >= 1000 && p.type <= 1002)) continue;   // 只管弹窗类窗口
                var needFix_ = false;
                if (p.x === -5000) needFix_ = true;
                if (p.alpha === 0 && p.flags & android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) needFix_ = true;
                if (!needFix_) continue;
                /* 原位置没地方记（隐藏记录只在内存里，进程一死就没了）→ 至少别硬塞 (0,0)：
                   比它自身小的窗口居中摆，否则贴左上。 */
                var ww = (p.width > 0 && p.width < device.width) ? p.width : 0;
                var hh = (p.height > 0 && p.height < device.height) ? p.height : 0;
                p.x = ww ? Math.round((device.width - ww) / 2) : 0;
                p.y = hh ? Math.round((device.height - hh) / 3) : 0;
                p.alpha = 1;
                p.flags = p.flags & ~android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE & ~android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
                applyWinParams(v, p);
                fixN_++;
                logAlways("孤儿窗口自愈: " + cn.substring(0, 30) + " 复位到 (" + p.x + "," + p.y + ")（原位置无记录，只能估）");
            } catch (e0) { }
        }
        if (fixN_) logAlways("孤儿窗口自愈完成 ×" + fixN_);
    } catch (e) { logAlways("孤儿窗口自愈失败: " + e); }
}

var _regSeq = 0;      // 登记序号：同名多项时用"谁新"定夺（reg 的先后是扫描顺序，ArrayMap 取值不保证插入序）
/* ---- 新窗口扫描：每拍都要跑（便宜，只碰 mViews） ----
 * 为什么单独拎出来：它原来埋在 sync() 里，而 sync() 因为"JNI 工作约 90ms"被降频到 1200ms 一次 ——
 * 后果就是"点按钮 → 弹窗半天不出来"：弹窗其实早就 show 了，全卡在等下一个大扫。
 * 判据只看"这个窗口里有没有内容子视图"，**不等它的 isAttachedToWindow()**：
 * 从 show() 到被挂上树还得等它自己那趟 traversal，那趟排在 UI 线程队列里、常被脚本自己的
 * inflate/布局压住几百毫秒；我们比它先搬走反而更好 —— 弹窗连在真实窗口里闪一下的机会都没有。
 * （尺寸拿不到时 doHost 会现量，见 measureWinItem。） */
function scanNewWindows() {
    if (!autoWin) return;
    try {
        var g3 = winGlobal();
        for (var wi = 0; wi < g3.views.size(); wi++) {          // 全表扫（原来只扫前 12 个 → 第 13 个以后弹出的窗口永远不自动托管）
            var wv = g3.views.get(wi), wp = g3.params.get(wi);
            if (!wv || !wp) continue;
            var wt = wp.type;
            if (wt !== 2 && !(wt >= 1000 && wt <= 1002)) continue;      // 只要 Dialog / Popup / SubPanel
            /* 再收一道：只搬 class 名含 "Popup" 的（PopupWindow$PopupDecorView）。
               单纯 type=2 的 DecorView 里混着 Auto.js 自己的空面板/系统框（实测搬进来一个 1 节点的空视图，把控制台顶掉了）。 */
            try { if (String(wv.getClass().getName()).indexOf("Popup") < 0) continue; } catch (e0) { }
            /* 已经登记过（托没托管都算）→ 跳过，别每拍重复走树。
               ⚠ 不能只看 winIdx：窗口下标会漂（新窗口一来，整张表的顺序都可能变），
               只比下标的话同一个弹窗会被登记成两项 —— 面板里同一个弹窗就叠两份。按**视图身份**复认。 */
            var known = false;
            for (var r = 0; r < reg.length; r++) {
                var rg = reg[r];
                if (rg.dead) continue;
                if (rg.winIdx === wi) { known = true; break; }
                try { if (rg.decor && rg.decor.equals(wv)) { rg.winIdx = wi; known = true; break; } } catch (eK) { }
            }
            if (known) continue;
            /* 内容还没建好（show 完还没塞进视图）→ 等下一拍 */
            try { if (!contentOf(wv)) continue; } catch (e1) { }
            hostWindowAsync(wi);
        }
    } catch (e2) { logAlways("扫新窗口失败: " + e2); }
}

function sync() {
    orphanWinHeal();
    var found = scanActivities();
    var seen = [];
    for (var i = 0; i < found.length; i++) {
        var a = found[i].a, cv = found[i].cv, item = null;
        if (a.isDestroyed() || a.isFinishing()) continue;
        // Rhino can wrap the same Java Activity in a different JS object on each scan.
        for (var j = 0; j < reg.length; j++) {
            if (!reg[j].dead && (reg[j].a === a || (reg[j].a && reg[j].a.equals && reg[j].a.equals(a)))) {
                item = reg[j]; break;
            }
        }
        if (!item) {
            var held = null;
            try { held = cv.getTag(TAG_KEY); } catch (e) { }
            item = {
                a: a, cv: cv, name: String(a.getClass().getSimpleName()), background: !!found[i].background,
                v: held ? held : cv.getChildAt(0), ph: null,
                hosted: false, dead: false, autoTried: false, seq: ++_regSeq
            };
            reg.push(item);
            dirty = true;
            logAlways((held ? "回收 " : "发现 ") + item.name);
        } else {
            if (!item.restoreRecord) item.cv = cv;
            if (!item.restoreRecord && !item.hosted && !item.dead && !item.hosting) {   // hosting=true 时别抢 item.v（见 doHost）
                var h = null; try { h = cv.getTag(TAG_KEY); } catch (e) { }
                item.v = h ? h : cv.getChildAt(0);
            }
        }
        seen.push(item);
        if (autoHost && !item.hosted && !item.autoTried && (!autoName || item.name.indexOf(autoName) >= 0) && item.v) {
            item.autoTried = true;
            logAlways("自动托管 " + item.name);
            doHost(item);
        }
    }
    for (var k = 0; k < reg.length; k++) {
        var it2 = reg[k], alive = false;
        if (it2.nodeTab) continue;
        for (var s = 0; s < seen.length; s++) if (seen[s] === it2) { alive = true; break; }
        if (!alive) {
            if (it2.winIdx !== undefined && it2.winIdx !== null) continue;   // 窗口项交给下面的窗口存活检查
            // Missing ActivityThread records during a scan are not proof of death.
            // Preserve the live wrapper and its restoration record until confirmed.
            try { if (it2.a.isDestroyed() || it2.a.isFinishing()) it2.dead = true; } catch (e) { }
        }
    }
        quickCheckWins();
    /* 新窗口自动搬进浮窗（Dialog=type2 / PopupWindow=1000~1002；Activity=1 与本服务的浮窗=2038 排除）。
       ⚠ 这段**只在每拍调用**（见 runtime.js 主循环的 scanNewWindows()）：以前整个塞在 sync() 里，
       而 sync() 已经被降频到 1200ms 一次 —— 新弹窗最长得等 1.2 秒才被发现，这就是"点按钮半天不显示"的大头。 */
    scanNewWindows();
    /* 用户切回宿主（Activity 回到前台）时，其窗口已被置成 alpha=0、后面的应用也已被停掉 → 整屏黑。
       此时把宿主窗口显出来（占位牌也好过黑屏）。仅处理不透明窗口：透明窗口后面一直有绘制，不存在黑屏。 */
    if (hideHost) {
        for (var h1 = 0; h1 < reg.length; h1++) {
            var ih = reg[h1];
            if (!ih.hosted || ih.dead || ih.restoreFailure) continue;
            if (ih.hostWinIdx === undefined || ih.hostWinIdx === null) continue;
            if (hostWinTranslucent(ih)) continue;
            if (!activityForeground(ih.a)) { ih.backingOff = false; continue; }
            if (banWake) {
                /* 宿主不唤起：不把它的窗口显出来（显出来就等于"宿主被唤起"了），而是压回后台 ——
                   屏幕不黑、也不露脸。一个前台周期只压一次，别每 600ms 踢它一脚。 */
                if (!ih.backingOff) {
                    ih.backingOff = true;
                    ih.backedOff = true;
                    backOff(ih.a);
                    logAlways("切回宿主 → 按「宿主不唤起」压回后台 " + ih.name);
                }
            } else {
                if (typeof VH_CONFIG !== "undefined") vhRestoreWindowNow(ih.restoreRecord);
                else setHostWinHidden(ih.hostWinIdx, false, actDecor(ih));
                ih.hostWinIdx = null;
                logAlways("切回宿主 → 显出宿主窗 " + ih.name);
            }
        }
    }
    /* 有项被移除（最常见是弹窗关掉）→ 立即重排，别留白。 */
    if (pruneDead()) dirty = true;
}

/* ---------------- 托管 / 还原（都在脚本线程上跑，安全） ---------------- */
/* 拟合策略
 *   scale   = 等比缩放（默认）：让视图保持它在本来的 Activity 里的原始尺寸，只做 setScaleX/Y，
 *             所以内部布局与宿主完全一致，只是整体缩小/放大 —— 触摸仍然打得进去
 *             （坐标用界面的原始坐标系；RPC 的 query/tap 都用这套坐标）
 *   stretch = 用独立的 X/Y 比例拉伸填满浮窗（内容保持原始尺寸）
 */
var fitMode = "scale";
var uniFit = true;         /* **统一缩放**（默认）：整窗共用同一个缩放比 —— 按最大那一项（页面）算出来，
                            * 所有项都用它。这样弹窗在浮窗里的宽 = 页面的 0.85 倍，跟原生一模一样；
                            * false = 老行为：每项各自缩到"自己装得下"，弹窗会被放到跟页面一样宽（比例失真）。
                            * 运行时用 {"op":"fit","uni":true|false} 切，state 里看 fitUni。 */
var zoomV = 0;             // 0 = 自动（按浮窗大小算）；>0 = 手动缩放比
var appliedScale = 1;
var zoomMax = 1;               // 等比模式下"刚好装下"的比例 —— 缩放上限，保证内容永远在区域内
/* 焦点策略（决定浮窗什么时候抢焦点 = 输入法什么时候能弹）：
 *   auto   = 按需（默认）：托管界面里的"输入框"拿到焦点时抢 → 键盘能弹；一失焦立刻交还 → 不干扰底下的 App
 *   always = 托管期间一直持有焦点
 *   never  = 从不抢（完全不干扰底层 App，但也别想打字）
 */
var focusMode = "auto";
var winFocused = false;
function setWinFocus(on) {
    if (focusMode === "never") on = false;
    try {
        if (on) { if (!winFocused) { win.requestFocus(); winFocused = true; logVerbose("抢焦点"); } }
        else { if (winFocused) { win.disableFocus(); winFocused = false; logVerbose("还焦点"); } }
    } catch (e) { logAlways("setWinFocus fail: " + e); }
}

// A single active owner for automatic focus. Inactive tabs, restored views
// and late releases from a previous editor cannot disable the selected tab.
var vhLocalInputOwner = null;
function releasePageInput(item) {
    if (vhLocalInputOwner !== item) return;
    vhLocalInputOwner = null;
    if (focusMode === "auto" && (typeof vhNodeEditor === "undefined" || !vhNodeEditor))
        setWinFocus(false);
}
function unwatchFocus(item) {
    if (!item) return;
    item._inputRelay = null;
    if (item.wrap && typeof item.wrap.releaseInput === "function") item.wrap.releaseInput();
    releasePageInput(item);
}
function watchFocus(item) {
    if (!item || !item.wrap || item._inputRelay || typeof item.wrap.observeInput !== "function") return;
    var relay = new android.view.View.OnFocusChangeListener({
        onFocusChange: function (view, active) {
            if (item._inputRelay !== relay) return;
            if (!active) { releasePageInput(item); return; }
            if (item.dead || !item.hosted || closed || shuttingDown || collapsed ||
                    barMode === "dot" || focusMode !== "auto" || !view.isShown()) return;
            if (!stackMode && item !== currentItem()) return;
            vhLocalInputOwner = item;
            setWinFocus(true);
        }
    });
    item._inputRelay = relay;
    item.wrap.observeInput(item.dialogLayer || null, relay);
}
var setW = px(648), setH = 0;   // 浮窗宽 / 托管区高 —— **单位是「1080 基准 px」**，经 px() 按当前分辨率等比换算
                                // setW=px(648) 约屏幕的 60%；setH=0 = **不指定，交给内容撑**（等比模式下高度跟随
                                // 内容实际高，页面长短变化都不会出现上下白条）。要钉死高度就给 {"op":"resize","h":…}
                                // ⚠ 原来写死过 px(760)/px(1560)、px(1160)、px(1104)：都得靠猜页面高度，猜不准就留空条

/* 改浮窗尺寸（视图操作，必须回主线程）
 * ⚠ 三个"只在真变了才动"的闸门（借自「悬浮播放器」的 setSize）：
 *   win.setSize / root.setLayoutParams / hostArea.setLayoutParams 每调一次都是一次布局（前一个是
 *   WindowManager 事务、后两个会让整棵树重新 measure）。拖动缩放时每 16ms 走一趟，值没变还照调，
 *   等于白扔两次布局 —— 播放器那边一句 "稳态下这段什么都不做" 就是为这个。 */
var _lastWinW = -1, _lastWinH = -1, _lastAreaH = -1;
/* 窗口级尺寸的唯一出口：值没变就一个字节都不发。
 * floaty 的 setSize 是一次 WindowManager 事务；applyBar / applySize / 拖动松手都会走到这儿，
 * 稳态下应该什么都不做（借自「悬浮播放器」的 setSize："稳态下这段什么都不做"）。 */
function setWinSizeCached(w, h) {
    if (_lastWinW === w && _lastWinH === h) return false;
    try { win.setSize(w, h); _lastWinW = w; _lastWinH = h; return true; }
    catch (e) { logAlways("setSize fail: " + e); return false; }
}
function invalidateWinSize() { _lastWinW = -1; _lastWinH = -1; }
function constrainHostedSize() {
    var oldW = setW, oldH = setH;
    if (setW > 0) setW = Math.min(setW, hostedWidthLimit());
    if (setH > 0) setH = Math.min(setH, hostedHeightLimit(setW));
    return setW !== oldW || setH !== oldH;
}
function applySize(w, h, quiet) {
    if (w > 0) setW = w;
    if (h > 0) setH = h;
    postToWin(function () {
        try {
            if (!win || !win.root) return;                   // 引擎正在被强停：窗口已经没了
            constrainHostedSize();
            var wantW = setW > 0 ? setW : -2;
            var lpR = win.root.getLayoutParams();
            if (lpR.width !== wantW || lpR.height !== -2) {   // 宽度没变就别碰：一次 setLayoutParams = 一次整树重排
                lpR.width = wantW;
                lpR.height = -2;                              // WRAP_CONTENT：窗口高 = 顶栏 + 托管区，既不裁也不多出空白
                win.root.setLayoutParams(lpR);
            }
            var lpH = win.hostArea.getLayoutParams();
            var wantAreaH;
            if (setH > 0) wantAreaH = setH;
            else if (fitMode === "scale") wantAreaH = -2;
            else {
                /* 拉伸模式：内容高度 = 托管区高度，所以不能用 WRAP（互相等会塌成 0）。
                 * 高度取用户拖出来的值（setH），没有就按当前项的原始高兜底。
                 * ⚠ 原来直接写 itc.vh（原始内容高），拖动松手后（setH=0）会立刻弹回原始高 ——
                 *   跟拖动中看到的对不上，"拉伸松开就跳"就是这么来的。 */
                var itc = currentItem();
                wantAreaH = Math.min(hostedHeightLimit(setW), (itc && itc.vh > 0) ? itc.vh : Math.round(device.height * 0.6));
            }
            if (lpH.height !== wantAreaH) {
                lpH.height = wantAreaH;
                win.hostArea.setLayoutParams(lpH);
                _lastAreaH = wantAreaH;
            }
            /* 窗口级尺寸：同样只在真变了才发（floaty 的 setSize 是一次 WindowManager 事务）。
             * 高度传 -2 = WRAP_CONTENT，让窗口跟着"顶栏 + 托管区"自己长。 */
            if (setW > 0) setWinSizeCached(setW, -2);
            /* 图标等比：窗口宽变了就把顶栏按钮/右下角手柄整套重排一遍（内部有"宽度没变就跳过"的闸门）。 */
            try { restyleForWidth(false); } catch (eRS) { }
        } catch (e) { logAlways("size fail: " + e); }
    });
    // 窗口尺寸交给布局自己算（宽度已固定；高度用 WRAP_CONTENT 跟随"顶栏 + 托管区"）。
    // 已知两种错误做法：①setSize(W, H+56) 手算顶栏高度偏小 → 内容被裁；②setSize(-1,-1) → 窗口满屏高并留大片空白。
    if (!quiet) logVerbose("尺寸 " + setW + "×" + setH);
}

/* 窗口尺寸变化后重排托管内容（拖手柄时只在松手调一次）。 */
function relayoutOnResize() { fitHosted(currentItem()); }

/* 右下角 ◢ 手柄：仅在非 dot 且未折叠时显示（折叠时它会压在 ✕ 上）。 */
var showResizer = true;      // 不想要这个手柄就改成 false
function positionResizer() {
    try {
        /* ⚠ 没有托管项时窗口就只有顶栏那么高，右下角那个 ◢ 会正正压在 ✕ 上（实测被指出过）——
           没内容可缩放，直接收起来；一旦托进来内容再显示（那时它在面板右下角，碰不到顶栏）。 */
        var any_ = !!findHosted();
        var visible = showResizer && any_ && barMode !== "dot" && !collapsed;
        win.bResize.setVisibility(visible ? 0 : 8);
        // The Node surface owns touch inside its rectangle. Reserve a strip
        // outside it for the resize grip, without reducing the script viewport.
        var item = currentItem(), bottom = 0;
        // Even a one-line script or a one-pixel explicit content height must
        // not let the resize grip obscure the title, close key or tab actions.
        var panelMin = visible && cornerStyle !== "none" ? gripExtent(setW) + hostedTabsHeight() : 0;
        if (win.panel.getMinimumHeight() !== panelMin) win.panel.setMinimumHeight(panelMin);
        if (visible && item && item.nodeTab && cornerStyle !== "none") {
            var lp = win.bResize.getLayoutParams();
            bottom = lp.height + lp.bottomMargin;
        }
        if (win.panel.getPaddingBottom() !== bottom) win.panel.setPadding(0, 0, 0, bottom);
    } catch (e) { }
}

/* 缩放调度：MOVE 只覆盖目标，一个动画帧最多应用一次；代号阻止松手后的旧帧回写。 */
var _pendW = 0, _pendH = 0, _pendQueued = false;
var _dragSeq = 0, _dragActive = false, _nativeGrip = null;
var _zoomSeq = 0, _zoomActive = false;
var resizePerf = { moves: 0, mergedMoves: 0, frames: 0, fitPasses: 0,
    geometryUpdates: 0, attaches: 0, detaches: 0, maxFrameMs: 0, totalFrameMs: 0 };
function postOnWinAnimation(fn) {
    if ((shuttingDown && !_exiting) || _winClosed) return false;
    function run() {
        if ((shuttingDown && !_exiting) || _winClosed) return;
        try { fn(); } catch (e) { logAlways("ui op fail: " + e); }
    }
    try { win.bar.postOnAnimation(new java.lang.Runnable({ run: run })); }
    catch (e) { postToWin(run); }
    return true;
}
function cancelDragPreview() {
    _zoomSeq++;
    _zoomActive = false;
    if (_nativeGrip && _dragActive) {
        _nativeGrip.cancel();
        invalidateWinSize();
    }
    _dragSeq++;
    _pendQueued = false;
    _dragActive = false;
}
function hostedMaxBox() {
    // Tabs are independent pages. Only stacked overlays share a scale.
    if (!stackMode) {
        var page = currentItem();
        return page ? {w:page.vw, h:page.vh} : {w:0, h:0};
    }
    var mw = 0, mh = 0;
    for (var i = 0; i < reg.length; i++) {
        var it = reg[i];
        if (!it.hosted || it.dead || !(it.vw > 0) || !(it.vh > 0)) continue;
        mw = Math.max(mw, it.vw); mh = Math.max(mh, it.vh);
    }
    return { w: mw, h: mh };
}
/* 弹窗通常只遮住部分页面，不能把下面的层当作不可见。保留现有 z 序，只同步几何。 */
function dragVisibleItems() {
    if (!stackMode) { var ci = currentItem(); return ci && ci.hosted && !ci.dead ? [ci] : []; }
    var out = [];
    for (var i = 0; i < reg.length; i++) {
        var it = reg[i];
        if (it.hosted && !it.dead && it.wrap && it.v && it.vw > 0 && it.vh > 0) out.push(it);
    }
    return out;
}
/* 托管内容始终保留自然尺寸。只有承载框尺寸和 RenderNode 缩放发生变化。 */
function setHostedGeometry(it, sx, sy) {
    if (typeof VH_CONFIG !== "undefined") {
        if (!it.wrap) { it.wrap = new android.widget.FrameLayout(context); it.wrap.setClipChildren(false); }
        var nativeResult = Packages.com.jdkshen.aijspro.viewhost.ViewHostGeometry.apply(
            it.v, it.wrap, it.vw, it.vh, sx, sy, fitMode === "stretch");
        if (it.dialogLayer) Packages.com.jdkshen.aijspro.viewhost.ViewHostGeometry.apply(
            it.dialogLayer, it.wrap, it.vw, it.vh, sx, sy, fitMode === "stretch");
        if (it.nodeTab) insetNodeSurface(it.wrap, Math.round(it.vw * sx));
        var flags = Number(nativeResult[1]);
        if (flags & 1) resizePerf.attaches++;
        if (flags & 2) resizePerf.detaches++;
        if (flags & 4) resizePerf.geometryUpdates++;
        return Number(nativeResult[0]);
    }
    if (!(sx > 0) || !(sy > 0) || !isFinite(sx) || !isFinite(sy)) return 0;
    if (!it.wrap) { it.wrap = new android.widget.FrameLayout(context); it.wrap.setClipChildren(false); }
    var parent = it.v.getParent();
    if (parent !== it.wrap) {
        if (parent) { parent.removeView(it.v); resizePerf.detaches++; }
        it.wrap.addView(it.v, new android.widget.FrameLayout.LayoutParams(it.vw, it.vh));
        resizePerf.attaches++;
    } else {
        var contentLP = it.v.getLayoutParams();
        if (!contentLP || contentLP.width !== it.vw || contentLP.height !== it.vh)
            it.v.setLayoutParams(new android.widget.FrameLayout.LayoutParams(it.vw, it.vh));
    }
    it.v.setPivotX(0); it.v.setPivotY(0);
    if (Math.abs(it.v.getScaleX() - sx) > 0.000001) it.v.setScaleX(sx);
    if (Math.abs(it.v.getScaleY() - sy) > 0.000001) it.v.setScaleY(sy);
    /* 旧的 minimum 会把缩小后的框继续撑大。minimum 不是缩放尺寸的存储位置。 */
    if (it.wrap.getMinimumWidth() !== 0) it.wrap.setMinimumWidth(0);
    if (it.wrap.getMinimumHeight() !== 0) it.wrap.setMinimumHeight(0);
    var w = Math.max(1, Math.round(it.vw * sx)), h = Math.max(1, Math.round(it.vh * sy));
    var gravity = fitMode === "stretch" ? (android.view.Gravity.TOP | android.view.Gravity.LEFT) : android.view.Gravity.CENTER;
    var lp = it.wrap.getLayoutParams();
    if (!lp || lp.width !== w || lp.height !== h || lp.gravity !== gravity) {
        var next = new android.widget.FrameLayout.LayoutParams(w, h); next.gravity = gravity;
        it.wrap.setLayoutParams(next); resizePerf.geometryUpdates++;
    }
    return h;
}
/* 纯尺寸变化不换父节点；只有成员增删才 add/remove，只有顺序变化才调整绘制次序。 */
function syncHostChildren(wanted) {
    if (typeof VH_CONFIG !== "undefined") {
        // Detaching a SurfaceView also releases its child SurfacePackage. Keep
        // non-selected tabs attached but out of layout, input and accessibility.
        if (!stackMode && showTabs) {
            wanted = wanted.slice();
            for (var i=0; i<reg.length; i++) {
                var page=reg[i];
                if (!page.hosted || page.dead || !page.wrap) continue;
                var selected=wanted.indexOf(page.wrap)>=0;
                if (!selected && page.nodeTab) vhReleaseEditor(page);
                page.wrap.setVisibility(selected ? 0 : 8);
                if (!selected && page.wrap.getParent()) wanted.push(page.wrap);
            }
            if (typeof vhPendingSurface !== "undefined" && vhPendingSurface &&
                wanted.indexOf(vhPendingSurface)<0) wanted.push(vhPendingSurface);
        }
        var nativeViews = java.lang.reflect.Array.newInstance(VH_VIEW_CLASS, wanted.length);
        for (var vi = 0; vi < wanted.length; vi++) nativeViews[vi] = wanted[vi];
        Packages.com.jdkshen.aijspro.viewhost.ViewHostGeometry.syncChildren(win.hostArea, nativeViews);
        return;
    }
    var area = win.hostArea, i, child;
    for (i = area.getChildCount() - 1; i >= 0; i--) {
        child = area.getChildAt(i);
        if (wanted.indexOf(child) < 0) { area.removeView(child); resizePerf.detaches++; }
    }
    for (i = 0; i < wanted.length; i++) {
        child = wanted[i];
        var parent = child.getParent();
        if (parent !== area) {
            if (parent) { parent.removeView(child); resizePerf.detaches++; }
            area.addView(child); resizePerf.attaches++;
        }
    }
    var ordered = true;
    for (i = 0; i < wanted.length; i++) if (area.getChildAt(i) !== wanted[i]) { ordered = false; break; }
    if (!ordered) for (i = 0; i < wanted.length; i++) area.bringChildToFront(wanted[i]);
}
function applyDragGeomNow(w, h, previewZoom) {
    var started = nowMs(), targets = dragVisibleItems(), maxH = 0;
    if (!targets.length) return;
    var lpR = win.root.getLayoutParams();
    if (lpR.width !== w || lpR.height !== -2) {
        lpR.width = w; lpR.height = -2; win.root.setLayoutParams(lpR);
    }
    setWinSizeCached(w, -2);
    /* 与正式排布共用 stackScale，保留手动 zoom 和 uniFit=false 的原有语义。 */
    for (var i = 0; i < targets.length; i++) {
        var it = targets[i], z = stackScale(it, w, fitMode === "stretch" ? h : 0, previewZoom);
        maxH = Math.max(maxH, setHostedGeometry(it, z.sx, z.sy));
    }
    var lpH = win.hostArea.getLayoutParams();
    var wantH = fitMode === "stretch" ? h : maxH;
    wantH = Math.max(1, Math.round(wantH));
    if (lpH.height !== wantH) { lpH.height = wantH; win.hostArea.setLayoutParams(lpH); }
    resizePerf.frames++;
    var elapsed = Math.max(0, nowMs() - started);
    resizePerf.totalFrameMs += elapsed; resizePerf.maxFrameMs = Math.max(resizePerf.maxFrameMs, elapsed);
}
function applyDragGeom(nw, nh) {
    _pendW = Math.round(nw); _pendH = Math.round(nh); resizePerf.moves++;
    if (_pendQueued) { resizePerf.mergedMoves++; return; }
    _pendQueued = true;
    var seq = _dragSeq;
    if (!postOnWinAnimation(function () {
        if (seq !== _dragSeq) return;
        _pendQueued = false;
        applyDragGeomNow(_pendW, _pendH);
    })) _pendQueued = false;
}
var lastLiveW = 0, lastLiveH = 0;
function bindResizer() {
    if (typeof VH_CONFIG !== "undefined") {
        // The listener belongs to our corner grip only. Snapshot the current page once;
        // no script callbacks, view lookup, or cross-engine work during native MOVE.
        var Resizer = Packages.com.jdkshen.aijspro.viewhost.ViewHostResizer;
        _nativeGrip = new Resizer(win, win.root, win.hostArea, new Resizer.Listener({
            begin: function (drag) {
                cancelDragPreview();
                var pages = dragVisibleItems(), box = hostedMaxBox();
                drag.configure(minWinW(), px(240), px(4), box.w, box.h,
                    fitMode === "stretch", uniFit, zoomV);
                for (var i=0; i<pages.length; i++) {
                    var it=pages[i];
                    drag.addLayer(it.v, it.wrap, it.vw, it.vh);
                    if (it.dialogLayer) drag.addLayer(it.dialogLayer, it.wrap, it.vw, it.vh);
                }
                _dragActive = true;
            },
            finish: function (w, h, moved, stats) {
                _dragActive = false;
                resizePerf.moves += Number(stats.moves);
                resizePerf.mergedMoves += Number(stats.mergedMoves);
                resizePerf.frames += Number(stats.frames);
                resizePerf.geometryUpdates += Number(stats.geometryUpdates);
                resizePerf.totalFrameMs += Number(stats.totalFrameMs);
                resizePerf.maxFrameMs = Math.max(resizePerf.maxFrameMs, Number(stats.maxFrameMs));
                if (moved && w > 0 && h > 0) {
                    setW = _lastWinW = Number(w); _lastWinH = -2;
                    setH = fitMode === "stretch" ? Number(h) : 0;
                    pinSize(fitMode === "stretch");
                    applySize(0, 0, true);
                }
                fitHosted(currentItem());
            }
        }));
        win.bResize.setOnTouchListener(_nativeGrip);
        return;
    }
    var downX = 0, downY = 0, w0 = 0, h0 = 0, moved = false;
    function updateTarget(e) {
        var dx = e.getRawX() - downX, dy = e.getRawY() - downY;
        if (Math.abs(dx) > px(4) || Math.abs(dy) > px(4)) moved = true;
        if (!moved) return false;
        var maxW = Math.max(minWinW(), hostedWidthLimit() - win.getX());
        var maxH = Math.max(px(240), hostedHeightLimit(w0) - win.getY());
        var nw = Math.max(minWinW(), Math.min(w0 + dx, maxW));
        var nh = Math.max(px(240), Math.min(h0 + dy, maxH));
        if (fitMode === "scale") {
            var box = hostedMaxBox();
            if (box.w > 0 && box.h > 0) {
                /* 用起点宽度加等效宽度增量，手动缩放后也不会在第一帧突然跳到另一个宽度。 */
                var dyWeight = dy ? (dy * dy) / (dx * dx + dy * dy) : 0;
                var targetW = w0 + dx + dyWeight * (dy * box.w / box.h - dx);
                nw = Math.max(minWinW(), Math.min(targetW, maxW)); nh = Math.round(nw * box.h / box.w);
            }
        }
        lastLiveW = Math.min(hostedWidthLimit(), Math.round(nw));
        lastLiveH = Math.min(hostedHeightLimit(lastLiveW), Math.round(nh));
        return true;
    }
    win.bResize.setOnTouchListener(function (v, e) {
        switch (e.getAction()) {
            case e.ACTION_DOWN:
                cancelDragPreview(); _dragActive = true;
                downX = e.getRawX(); downY = e.getRawY(); w0 = setW;
                h0 = setH > 0 ? setH : win.hostArea.getHeight();
                if (!(h0 > 0)) h0 = Math.round(device.height * 0.6);
                moved = false; lastLiveW = w0; lastLiveH = h0;
                return true;
            case e.ACTION_MOVE:
                if (!_dragActive) return true;
                if (updateTarget(e)) applyDragGeom(lastLiveW, lastLiveH);
                return true;
            case e.ACTION_UP:
            case e.ACTION_CANCEL:
                if (!_dragActive) return true;
                if (e.getAction() === e.ACTION_UP) updateTarget(e);
                cancelDragPreview();
                if (moved) {
                    setW = lastLiveW; setH = fitMode === "stretch" ? lastLiveH : 0;
                    pinSize(fitMode === "stretch");
                    /* 先同步最后目标，再恢复正式布局。绝不回读可能落后一帧的 getHeight()。 */
                    applyDragGeomNow(lastLiveW, lastLiveH);
                    applySize(0, 0);
                }
                /* 未移动也要补排：按住手柄期间可能有新弹窗加入或旧项关闭。 */
                fitHosted(currentItem());
                return true;
        }
        return true;
    });
}

/* 明确的目标尺寸优先于尚未更新的实测尺寸；拖动可传入当帧目标，避免改变全局设置。 */
function autoScale(vw, vh, targetW, targetH) {
    var W = typeof targetW === "number" ? targetW : setW;
    var H = typeof targetH === "number" ? targetH : setH;
    if (!(W > 0)) { try { W = win.hostArea.getWidth(); } catch (e) { } }
    if (!(W > 0)) W = px(648);
    if (!(vw > 0) || !(vh > 0)) return 1;
    if (fitMode === "scale") {
        var limit = hostedHeightLimit(W);
        return Math.min(W / vw, (H > 0 ? Math.min(H, limit) : limit) / vh);
    }
    if (!(H > 0)) { try { H = win.hostArea.getHeight(); } catch (eH) { } }
    if (!(H > 0)) H = Math.max(1, Math.round(vh * W / vw));
    return Math.min(W / vw, H / vh);
}

/* 窗口高度贴合内容：宽定死后，高 = 内容高 × 等比缩放比，别让底下多出一截黑。
 * ⚠ 定义在本文件而不是 commands.js：实测「A 文件里声明的函数，B 文件的代码调不到」（函数声明不进同一作用域链，
 *   异常还被 try 吃掉 → 三条调用路径全静默失效）。跨文件一律走函数调用，别跨文件读写变量。 */
var sizePinned = false;                       /* 用户明确给过 h → 不再自动收高 */
function pinSize(on) { sizePinned = !!on; }   /* commands.js 的 resize 通过它置位 */
function hugContentHeight(it) {
    if (sizePinned) return null;
    /* ⚠ 拉伸模式必须直接退出：这个函数的作用是"按内容宽高比反推窗口尺寸"，
     *   而拉伸模式的语义恰恰相反 —— 窗口尺寸由用户定、内容去适配它。
     *   之前没拦，结果是 resize/stretch 之后立刻被改回按内容比例的值
     *   （实测 resize w=900 h=500 → 窗口被拽回 900×1804 等比），
     *   表现就是"拉伸根本拉不动 / 拉完自己弹回去"。 */
    if (fitMode === "stretch") return null;
    if (!(setH > 0)) return null;       /* setH=0 = 高度交给内容撑（WRAP_CONTENT），不用收 */
    if (!it) it = currentItem();        /* ⚠ 优先用调用方传进来的 item：currentItem() 可能指向另一个（未托管的）登记项 */
    if (!it || !it.hosted || !it.vw || !it.vh) return null;
    var W = setW > 0 ? setW : it.vw;
    /* 叠加模式下按**最高、最宽**那一项来算（整摞共用一个缩放比，见 stackScale） */
    var maxW = it.vw, maxH = it.vh;
    if (stackMode) {
        maxW = 0; maxH = 0;
        for (var i = 0; i < reg.length; i++) {
            var x = reg[i];
            if (!x.hosted || x.dead || !x.vw || !x.vh) continue;
            if (x.vw > maxW) maxW = x.vw;
            if (x.vh > maxH) maxH = x.vh;
        }
        if (!maxW) { maxW = it.vw; maxH = it.vh; }
    }
    /* ⚠ 宽度也要一起收：光钉高度、宽度留大 → 内容被高度卡住，左右各留一条黑
       （"窗口怎么这么大"就是这么来的：560 宽的窗口里只有 474 宽的内容）。
       等比模式下按"装得下"的那个比例把两项都算出来，宽高一起贴合内容。 */
    var S0 = uniFit ? (uniScale() || 0) : 0;
    if (!(S0 > 0) && W > 0 && maxW > 0) S0 = Math.min(W / maxW, (setH > 0 ? setH : device.height) / maxH);   // uniFit=false：老算法（各自装得下）
    var need = 0, needW = 0;
    if (S0 > 0) { need = Math.round(maxH * S0); needW = Math.round(maxW * S0); }
    if (!need) { need = Math.round(it.vh * (W / it.vw)); needW = W; }
    var maxH2 = Math.round(device.height * 0.9);
    if (need > maxH2) { var k2 = maxH2 / need; need = maxH2; needW = Math.round(needW * k2); }
    if (Math.abs(need - setH) <= 4 && Math.abs(needW - (setW > 0 ? setW : needW)) <= 4) return null;
    applySize(needW > 0 ? needW : W, need);
    postToWin(function () { try { applyBar(); var i2 = currentItem(); if (i2 && i2.hosted) fitHosted(i2); } catch (e) { } });
    logAlways("窗口贴合内容 → " + (needW > 0 ? needW : W) + "×" + need + "（内容 " + maxW + "×" + maxH + " 缩 " + (Math.round(S0 * 1000) / 1000) + "）");
    return need;
}

/* 单页与叠加都保留原始内容尺寸，拉伸也走变换，避免每次缩放触发整页重新布局。 */
function applyFit(item) {
    if (!item || !item.v || !item.hosted || item.dead || !(item.vw > 0) || !(item.vh > 0)) return;
    if (barMode !== "dot" && constrainHostedSize()) applySize(0, 0, true);
    try { bumpLayout(); showPanelNow(); } catch (e) { }
    var z = stackScale(item);
    setHostedGeometry(item, z.sx, z.sy);
    if (item.wrap.getElevation() !== 0) item.wrap.setElevation(0);
    syncHostChildren([item.wrap]);
    var areaLP = win.hostArea.getLayoutParams();
    var areaH = setH > 0 ? setH : (fitMode === "scale" ? -2 : Math.max(1, Math.round(item.vh * z.sy)));
    if (areaLP.height !== areaH) { areaLP.height = areaH; win.hostArea.setLayoutParams(areaLP); }
    updateZoomState(item);
    try { updateTitle(); positionResizer(); syncPanelVisibility(); } catch (eUI) { }
    signalWake();
    try { hugContentHeight(item); revealWin(); } catch (eH) { }
}
function updateZoomState(it) {
    if (!it || !(it.vw > 0) || !(it.vh > 0)) return;
    var maxS = (uniFit ? uniScale() : 0) || autoScale(it.vw, it.vh);
    zoomMax = Math.round(maxS * 1000) / 1000;
    if (zoomV > maxS) zoomV = zoomMax;
    appliedScale = Math.round((zoomV > 0 ? Math.min(zoomV, maxS) : maxS) * 1000) / 1000;
}

/* 叠加显示：托管区里把所有已托管项按登记顺序摞起来 —— 第一个铺满（等比缩到装得下），
 * 后面的按各自原始尺寸缩到装得下、居中盖在上面。管理台 + PopupWindow 弹窗就是这么"在一个页面里"的。 */
/* 叠加显示时每一项的缩放：
 *   fitMode=scale  → 等比：等比上限(autoScale) × 手动缩放因子；因子 = zoomV / 该项上限（≤1），zoomV=0 表示"自动刚好装下"
 *   fitMode=stretch→ 按托管区宽高各拉满（宽高比会变 —— "拉伸"的字面意思）
 * ⚠ 必须按 zoomV/fitMode 计算：叠加模式下直接用 autoScale，会让 − / + / ⤢ 只改状态而画面不动。 */
/* 整摞共用的"装得下"比例（等比模式）：按最宽 / 最高那一项算 ——
 * stackScale（各项缩放）、applyFit 与 applyStack 报的"上限"、以及贴合内容，都用这一个数，
 * 免得"每项各算各的"让弹窗被放大到跟页面一样宽。
 * uniFit=false 时退回老行为（每项各自缩到自己装得下）—— 见 fitMode 旁边的说明。 */
function uniScale(targetW, targetH) {
    var box = hostedMaxBox();
    if (!box.w || !box.h) { var ci = currentItem(); if (ci) box = { w: ci.vw, h: ci.vh }; }
    return box.w > 0 && box.h > 0 ? autoScale(box.w, box.h, targetW, targetH) : 0;
}
function stackScale(it, targetW, targetH, overrideZoom) {
    var vw = it.vw > 0 ? it.vw : device.width;
    var vh = it.vh > 0 ? it.vh : Math.round(device.height * 0.9);
    if (fitMode === "stretch") {
        var W = typeof targetW === "number" ? targetW : setW;
        var H = typeof targetH === "number" ? targetH : setH;
        if (!(W > 0)) { try { W = win.hostArea.getWidth(); } catch (e) { } }
        if (!(W > 0)) W = vw;
        if (!(H > 0)) { try { H = win.hostArea.getHeight(); } catch (eH) { } }
        if (!(H > 0)) H = Math.round(vh * W / vw);
        return { sx: W / vw, sy: Math.min(H, hostedHeightLimit(W)) / vh };
    }
    var fit = (uniFit ? uniScale(targetW, targetH) : 0) || autoScale(vw, vh, targetW, targetH);
    var zoom = typeof overrideZoom === "number" ? overrideZoom : zoomV;
    var s = zoom > 0 ? Math.min(zoom, fit) : fit;
    return { sx: s, sy: s };
}

var _stackDimmer = null;
/* 同一项换尺寸只改几何。视图身份、成员和 z 序直接从当前对象同步，不用名字做缓存键。 */
function applyStackNow() {
    resizePerf.fitPasses++;
    try {
        if (barMode !== "dot" && constrainHostedSize()) applySize(0, 0, true);
        try { bumpLayout(); showPanelNow(); } catch (eSP) { }
        win.hostArea.setClipChildren(false); win.hostArea.setClipToPadding(false);
        var hosted = [], i;
        for (i = 0; i < reg.length; i++) if (reg[i].hosted && !reg[i].dead && reg[i].v) hosted.push(reg[i]);
        for (i = 0; i < hosted.length; i++) {
            var hz = hosted[i], zi = 1e9;
            try {
                if (hz.winIdx !== undefined && hz.winIdx !== null) zi = hz.winIdx;
                else if (hz.a && hz.a.getWindow) zi = findWinIndex(hz.a.getWindow().getDecorView());
            } catch (eZ) { }
            hz._z = zi < 0 ? 1e9 : zi;
            if (!(hz.vw > 0) || !(hz.vh > 0)) {
                var measured = measureWinItem(hz);
                hz.vw = measured && measured.w > 0 ? measured.w : device.width;
                hz.vh = measured && measured.h > 0 ? measured.h : Math.round(device.height * 0.9);
            }
        }
        hosted.sort(function (x, y) { return (x._z - y._z) || ((x.seq || 0) - (y.seq || 0)); });
        var children = [], maxH = 0;
        for (i = 0; i < hosted.length; i++) {
            var it = hosted[i], z = stackScale(it);
            maxH = Math.max(maxH, setHostedGeometry(it, z.sx, z.sy));
            if (!it._wrapBgReady) {
                it.wrap.setBackground(itemWrapBg(it)); it._wrapBgReady = true;
            }
            var elevation = i === hosted.length - 1 && hosted.length > 1 ? px(16) : 0;
            if (it.wrap.getElevation() !== elevation) it.wrap.setElevation(elevation);
            if (dimStyle && i === hosted.length - 1 && hosted.length > 1) {
                if (!_stackDimmer) {
                    _stackDimmer = new android.view.View(context);
                    _stackDimmer.setBackgroundColor(C(0x8c000000)); _stackDimmer.setClickable(false);
                    _stackDimmer.setLayoutParams(new android.widget.FrameLayout.LayoutParams(-1, -1));
                }
                children.push(_stackDimmer);
            }
            children.push(it.wrap);
        }
        syncHostChildren(children);
        if (!(setH > 0) && fitMode === "scale") {
            var lpH = win.hostArea.getLayoutParams(), wantH = maxH > 0 ? maxH : -2;
            if (lpH.height !== wantH) { lpH.height = wantH; win.hostArea.setLayoutParams(lpH); }
            if (maxH > 0) expectHostHeight(maxH);
        }
        updateZoomState(currentItem());
        updateTitle(); positionResizer(); syncPanelVisibility(); signalWake(); revealWin();
    } catch (e) { logAlways("applyStack fail: " + e); }
}
var _fitQueued = false, _fitFollowupQueued = false, _fitPendingItem = null;
function applyHostedLayoutNow() {
    if (_dragActive || _zoomActive) return;
    if (stackMode || !currentItem()) applyStackNow();
    else {
        var it = _fitPendingItem;
        if (!it || !it.hosted || it.dead || it !== currentItem()) it = currentItem();
        resizePerf.fitPasses++; applyFit(it);
    }
}
/* 一个待执行主排布，加至多一个下一帧校正；连续 resize/zoom 不再累积定时补排。 */
function fitHosted(item) {
    _fitPendingItem = item;
    if (_fitQueued) return;
    _fitQueued = true;
    if (!postOnWinAnimation(function () {
        _fitQueued = false;
        if (_dragActive) return;
        applyHostedLayoutNow();
        if (_fitFollowupQueued) return;
        _fitFollowupQueued = true;
        if (!postOnWinAnimation(function () {
            _fitFollowupQueued = false;
            if (!_fitQueued && !_dragActive) applyHostedLayoutNow();
        })) _fitFollowupQueued = false;
    })) _fitQueued = false;
}
function applyStack() { fitHosted(currentItem()); }



function showOnly(item) {
    /* 修两处：① 不切 cur —— {"op":"host","name":X} 落在已托管的 X 上走的就是这里，
       回包说 reused，但之后的 query/tap/setText 还作用在旧的那一项上（"切不过去"）；
       ② stackMode=true（默认）时只 applyFit 一项 → 面板上其他托管项当场消失（要等下次 applyStack 才回来）。 */
    var idx_ = reg.indexOf(item);
    if (idx_ >= 0) cur = idx_;
    if (stackMode) { applyStack(); return; }
    postToWin(function () { try { applyFit(item); } catch (e) { logAlways("show fail: " + e); } });
}

function doHost(item, openPanel) {
    if (item.pagePopup) return false; // page-bound PopupWindow must never become a separate tab
    if (item.hosting) {
        /* 牌子超时接管：回调被丢弃或异常未复位时，之后每次 host 都会静默失败。 */
        if (Date.now() - (item.hostingAt || 0) < 2500) return false;
        logAlways("host 超时 → 接管 " + item.name);
        item.hosting = false;
    }
    if (item.dead) return false;                                  // 项已失效（弹窗关了）→ 不搬
    if (item.hosted) return true;
    var v0 = item.v || (item.cv ? item.cv.getChildAt(0) : null);
    if (!v0) { logAlways("host 放弃：没内容视图（" + (item.name || "?") + "）"); return false; }
    item.v = v0;
    /* 挂"正在托管"牌：sync() 每拍按 cv.getChildAt(0) 重算 item.v，回调执行时 item.v 可能已变 null，
       导致 addView(null) 抛 Cannot add a null child view to a ViewGroup（实测）。 */
    item.hosting = true;
    item.hostingAt = Date.now();
    try {
        /* 预检：Compose/AndroidX 的树搬出去会丢 ViewTree*Owner → 主线程崩进程。
         * safety=auto 时不是拒绝，而是记下来，等会儿在 postToWin 里补 owner 再挂。 */
        var pc = hostPrecheck(item);
        if (!pc.ok && !item.force) {
            item.hostBlocked = { why: "搬出去会丢 ViewTreeLifecycleOwner / SavedStateRegistryOwner → 主线程崩进程", hits: pc.hits.slice(0, 5), advice: pc.advice };
            logAlways("拒绝搬 " + item.name + "（命中 " + pc.hits.length + " 个）→ " + pc.advice);
            item.hosting = false;
            return false;
        }
        item.hostBlocked = null;
        item.needOwners = (pc.hits && pc.hits.length > 0);
        if (item.needOwners) logVerbose("预检 " + item.name + " 命中 " + pc.hits.length + " 个 AndroidX → " + pc.advice);
        /* 原始尺寸以 Activity 的 content 为准：content 尺寸本服务从未改动，
         * 而被搬走的视图还原回后台 Activity 后不会重新布局，量出来仍是上次浮窗的尺寸（实测）。 */
        var cw0 = 0, ch0 = 0;
        try { cw0 = item.cv.getWidth(); ch0 = item.cv.getHeight(); } catch (e) { }
        if (cw0 > 0 && ch0 > 0) { item.vw = cw0; item.vh = ch0; }
        else if (item.winIdx !== undefined && item.winIdx !== null) {
            /* ⚠ 窗口项（Dialog / PopupWindow）刚 show 出来时**还没走 layout**：cv.getWidth()/getHeight()、
             *   v.getHeight() 全是 0。以前这里直接拿 device.height×0.92（本机 2310×0.92 = 2125）当高度兜底 →
             *   一张 918×269 的小弹窗被撑成 918×2125 的框：内容顶在最上面、下面一大片空白，
             *   表现就是"对话框被拉长"（真机复现：托管 W·PopupDecorView 后 snap=918×2125）。
             *   正确做法：标成"待量"，到 UI 线程里现量一次窗口根视图 —— 子视图在窗口里是 MATCH_PARENT 的，
             *   量窗口根量出来的就是它在本窗口里的真实尺寸。 */
            item.needMeasure = true;
            try { item.vw = item.v.getWidth(); item.vh = item.v.getHeight(); } catch (e0) { }
            if (!item.vw) item.vw = device.width;                   // 仅占位，量完立刻覆盖
            if (!item.vh) item.vh = Math.round(device.height * 0.5);
        }
        else {
            try { item.vw = item.v.getWidth() || device.width; item.vh = item.v.getHeight() || Math.round(device.height * 0.92); } catch (e) { }
            if (!item.vw || !item.vh) { item.vw = device.width; item.vh = Math.round(device.height * 0.92); }
        }
    } catch (e) { item.hosting = false; logAlways("host pre fail: " + e); return false; }
    postToWin(function () {
        var _t0 = nowMs();
        try {
            if (item.dead || (typeof VH_CONFIG !== "undefined" && vhTargetGone(item))) {
                item.dead = true; dirty = true;
                item.hosting = false;
                logAlways("host 放弃：项已失效（" + (item.name || "?") + "）");
                return;
            }
            /* 窗口项没量到真实尺寸（show 出来还没走 layout）→ 就在这儿量：已经回到 UI 线程，
               而且视图还挂在原窗口上（下一行才摘），量出来跟它在窗口里时一致。 */
            if (item.needMeasure) {
                item.needMeasure = false;
                try {
                    var _mm = measureWinItem(item);
                    if (_mm) {
                        item.vw = _mm.w; item.vh = _mm.h;
                        logAlways("现量弹窗尺寸 " + item.name + " → " + item.vw + "×" + item.vh
                            + (item.winLP ? "（窗口 LP " + item.winLP + "）" : ""));
                    }
                } catch (eM) { logAlways("量弹窗尺寸失败: " + eM); }
            }
            var p = v0.getParent();
            if (typeof VH_CONFIG !== "undefined") {
                if (item.restoreRecord) throw Error("RESTORE_PENDING");
                vhRememberOriginal(item);
                vhHideOriginal(item);
            }
            else if (!item.restoreRecord) item.restoreRecord = {
                parent:p,index:p?p.indexOfChild(v0):-1,layout:v0.getLayoutParams()
            };
            if (p) p.removeView(v0);
            if (!item.wrap) {
                item.wrap = typeof VH_CONFIG !== "undefined"
                    ? new Packages.com.jdkshen.aijspro.viewhost.ViewHostInputFrame(context)
                    : new android.widget.FrameLayout(context);
                item.wrap.setClipChildren(false);        // 缩放的子视图会溢出 wrapper，别裁掉
            } else {
                try { item.wrap.removeAllViews(); } catch (e) { }
            }
            /* 只补承载层，不改变脚本根布局的背景、透明度和边距。 */
            try { var _wbg0 = itemWrapBg(item); if (_wbg0) item.wrap.setBackground(_wbg0); else item.wrap.setBackground(null); } catch (eBg0) { }
            /* 命中 AndroidX/Compose 的树：先补 owner 再挂（wrapper 和视图本身都补，onMeasure 是沿父链找的） */
            if (item.needOwners || (item.risky && item.risky.length)) {
                /* 补 owner 有副作用（真去 set），返回值无用途，故不留字段 */
                if (item.nativeOwners) {
                    Packages.com.jdkshen.aijspro.viewhost.ViewHostGeometry.bindOwners(item.wrap, item.a);
                } else {
                    injectOwners(item.wrap, item.a);
                    injectOwners(v0, item.a);
                }
            }
            item.v = v0;
            item.wrap.addView(v0, new android.widget.FrameLayout.LayoutParams(item.vw, item.vh));
            if (typeof VH_CONFIG !== "undefined") bindPageDialogs(item);
            item.hosting = false;                        // 挂完了，sync() 可以接管
            /* 宿主窗口藏起来：托管后屏幕上只留浮窗，那个 Activity 一点不露（占位牌也看不见）。
               常量 hideHost 可关。窗口项（弹窗）走的是自带的那套，不重复处理。 */
            // Background task already launched behind the user. Do not rewrite its
            // flags/alpha, and do not accidentally hide an unrelated task.
            if (!item.background && typeof VH_CONFIG === "undefined") hideHostWin(item);
            /* 焦点（对应原版 addView → floatWin.requestFocus() 的紧邻顺序）：
             * always 一直持有；auto 只在输入框获得焦点时抢（见 watchFocus）；never 从不抢 */
            item.hosted = true;
            if (focusMode === "always") setWinFocus(true);
            else if (focusMode === "auto") watchFocus(item);
            if (typeof vhResumeLocalHost === "function") vhResumeLocalHost();
            if (openPanel) expandHostedPanel();
            /* 面板必须在排布**之前**露出来：GONE 状态下 hostArea 宽高是 0，
             * 这一拍算出的缩放/落位全是兜底值 → 下一帧面板显出来又得重排一次，
             * 内容"先小后大"、窗口"先矮后高"就是这么闪的。 */
            try { showPanelNow(); } catch (eSP) { }
            logAlways("搬运耗时 " + (nowMs() - _t0) + "ms " + (item.name || "?"));
            item.cv.setTag(TAG_KEY, item.v);
            if (!item.ph) {
                var tv = new android.widget.TextView(context);
                tv.setText("视图已托管到浮窗\n(浮窗点『还原』可放回)");
                tv.setGravity(android.view.Gravity.CENTER);
                tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12);
                tv.setTextColor(C(0xff888888));
                tv.setLayoutParams(new android.widget.FrameLayout.LayoutParams(-1, -1));
                tv.setTag(PH_KEY, java.lang.Boolean.TRUE);
                item.ph = tv;
            }
            if (!item.ph.getParent()) item.cv.addView(item.ph);
            var idx = reg.indexOf(item);
            if (idx >= 0) cur = idx;
            /* 折叠了 / 控制条收成方块时来了内容 → 自动展开（否则"点了按钮、弹窗其实搬进来了，屏幕上看不见"）。
               ⚠ 这段必须排在"排布局"**之前**：排在后面会先按整摞排一遍（窗口先撑到页面高 1400），
               紧接着再按"只露这一项"排一遍（缩回弹窗高 616）—— 一次点击画面连变两次尺寸，观感就是"慢半拍"。 */
            var fitDone = false;
            if (collapsed || barMode === "dot") {
                if (foldPolicy === "keep") {
                    logVerbose("（keep）折叠着，先不显示 " + item.name);
                } else {
                    collapsed = false;
                    barMode = "full";
                    try { win.panel.setVisibility(0); } catch (e0) { }
                    if (foldPolicy === "single") {
                        /* 只露新来的这一项：屏幕上就一张小卡片（像宿主里的对话框），关掉它之后自动恢复。
                           ⚠ 尺寸**一次算准**（原来算不准 → 一次点击画面连变三次尺寸，看着就是"慢/闪"）：
                             · 缩放比按**宽度**算：autoScale 在 setH>0 时取 min(宽比,高比)，而折叠态下 setH
                               还是上一次的旧高度，算出来偏小，卡片被缩得更小、窗口回头还得再收一次；
                             · 高度 = 内容高 × 缩放比，**不加顶栏高度**：顶栏不在 hostArea 里，加上去就是
                               底下多一条黑，紧接着 hugContentHeight 又得改一次尺寸（这次多出来的 56 就是它）。 */
                        var vw0 = item.vw || device.width, vh0 = item.vh || Math.round(device.height * 0.8);
                        var W0 = (setW > 0) ? setW : vw0;
                        var sc0 = (vw0 > 0) ? (W0 / vw0) : 1;
                        var needH = Math.round(vh0 * sc0);
                        item.savedLayout = { h0: setH, stack0: stackMode, cur0: cur };
                        stackMode = false;
                        cur = reg.indexOf(item);
                        applySize(0, needH);
                        logAlways("折叠中来内容 → 只露 " + item.name + "（" + W0 + "×" + needH + "）");
                        postToWin(function () { try { applyFit(item); applyBar(); updateTitle(); positionResizer(); } catch (e1) { logAlways("只露重排失败: " + e1); } });
                        fitDone = true;               // 本项的布局已经在上面这趟里排完了，别再排第二次
                    } else {
                        logAlways("折叠中来内容 → 展开");
                        postToWin(function () { try { applyBar(); updateTitle(); } catch (e1) { } });
                    }
                }
            }
            if (!fitDone) {
                if (!stackMode) applyFit(item);              // 叠加模式紧接着就 applyStack()，这儿再排一次布局纯属浪费（托管慢的来源之一）
                else fitHosted(item);                        // 叠加模式：本回调里直接排，不等 fitHosted 再 post 一趟（省 ~15ms）
            }
            dirty = true;
            signalWake();                                      // hosted 置位了 → 托管确认的轮询立刻醒，不用等 50ms 粗轮询
        } catch (e) { item.hosting = false; item.hostFailure = String(e); if (item.restoreRecord) doUnhost(item,true); logAlways("host fail: " + e + "（v=" + (item.v ? "有" : "null") + " wrap=" + (item.wrap ? "有" : "null") + "）"); }
    });
    /* 退后台只在"需要"时才做：窗口不透明（原版 APK）→ 不退就是整屏黑；窗口能透（打了透明主题补丁）→ 不用退，
       后面那个应用一直在画，连那一瞬的黑都省了。autoBack=true 可强制一律退。 */
    var needBack = !!item.a && !item.background && (autoBack || !hostWinTranslucent(item));
    if (needBack && (!autoName || item.name.indexOf(autoName) >= 0)) {
        backOff(item.a);
        item.backedOff = true;        // 记一笔：这趟退后台是我们干的 → ✕ 退出时要把它拉回前台
        /* 退了后台就**立刻把窗口还回去**（alpha=1）：宿主已经不在屏幕上了，藏着没意义；
           而一旦你切回宿主，藏着的透明窗口 + 后面被停掉的图层 = 整片黑（用户问过两次）。
           还回去之后切回来看到的是那张占位牌，总比黑好。透明窗口（打补丁的包）不用退后台，也就不动它。 */
        if (item.hostWinIdx !== undefined && item.hostWinIdx !== null) {
            setHostWinHidden(item.hostWinIdx, false, actDecor(item));
            item.hostWinIdx = null;
        }
    }
    else if (!needBack) logVerbose("宿主窗透明 → 不退后台");
    /* 叠加模式在搬运回调里已排过一次；此处再排会跑两遍 applyStack（实测多耗约 15ms）。 */
    if (!stackMode) fitHosted(item);
    fastScan(2000);
    return true;
}

function doUnhost(item, immediate) {
    cancelDragPreview();
    function performReturn() {
        var original = item.restoreRecord, moving=false;
        try {
            if (typeof VH_CONFIG !== "undefined" && vhTargetGone(item)) {
                releaseDeadWrap(item);
                item.restoreRecord = null; item.hosted = false; item.restoreOutcome = "target_gone";
                item.wFlagsOff = false; item.hostWinIdx = null; dirty = true;
                relayoutPanel(); return;
            }
            if (typeof VH_CONFIG !== "undefined") {
                if (!original) throw Error("MISSING_RESTORE_RECORD");
                if (original.window) {
                    var winRecord=original.window;
                    vhWindowEntry(winRecord);
                    if (!vhSame(original.parent.getRootView(),winRecord.decor) ||
                            (item.a && !vhSame(actDecor(item),winRecord.decor))) throw Error("WINDOW_REPLACED");
                }
            }
            if (!original || !original.viewRestored) {
                var current = item.v.getParent();
                if (!item.cv) throw new Error("Original content parent is missing");
                if (typeof VH_CONFIG !== "undefined" && current && !vhSame(current,item.wrap) &&
                        (item.hosted || !vhSame(current,original.parent))) throw Error("CONTENT_REPARENTED");
                moving=true;
                if (current) current.removeView(item.v);
                if (item.ph && item.ph.getParent()) item.ph.getParent().removeView(item.ph);
                cleanPlaceholders(item.cv);
                var destination = original && original.parent ? original.parent : item.cv;
                var index = original ? Math.max(0, Math.min(original.index, destination.getChildCount())) : destination.getChildCount();
                var layout = original && original.layout ? original.layout : new android.widget.FrameLayout.LayoutParams(-1,-1);
                item.v.setLayoutParams(layout);
                destination.addView(item.v,index);
                // Do not consume the native transform snapshot before addView succeeds.
                if (typeof VH_CONFIG !== "undefined") vhRestoreExpectedTransform(item,original);
                else { item.v.setScaleX(1); item.v.setScaleY(1); item.v.setPivotX(0); item.v.setPivotY(0); }
                if (original) { original.expectedIndex=index; original.viewRestored=true; }
                item.cv.setTag(TAG_KEY,null);
                try { item.v.requestFocus(); } catch(ignoredFocus){}
            }
            unbindPageDialogs(item);
            item.hosted=false;item.restoreFailure=null;dirty=true;
            unwatchFocus(item);
            if (focusMode === "always" && !findHosted()) setWinFocus(false);
            if(typeof VH_CONFIG !== "undefined") {
                vhRestoreWindowNow(original);item.wFlagsOff=false;item.hostWinIdx=null;
            } else {
                if(item.winIdx!==undefined&&item.winIdx!==null&&item.wFlagsOff) {setWinTouchable(item.winIdx,true,item.decor);item.wFlagsOff=false;}
                if(item.hostWinIdx!==undefined&&item.hostWinIdx!==null) {setHostWinHidden(item.hostWinIdx,false,actDecor(item));item.hostWinIdx=null;}
            }
            relayoutPanel();
        } catch(failure) {
            // A rejecting original parent must not strand a detached page or discard retry data.
            item.restoreRecord=original;item.restoreFailure=String(failure);
            if (typeof vhLastUiError !== "undefined") vhLastUiError="Restore failed: "+failure;
            if(moving && original && !original.viewRestored && item.wrap && item.v) {
                try {
                    var failedParent=item.v.getParent();if(failedParent)failedParent.removeView(item.v);
                    item.wrap.addView(item.v,new android.widget.FrameLayout.LayoutParams(item.vw,item.vh));
                    item.hosted=true;dirty=true;
                } catch(rollbackFailure) {
                    item.hosted=true;
                    item.restoreFailure += "; rollback failed: "+rollbackFailure;
                    if (typeof vhLastUiError !== "undefined") vhLastUiError=item.restoreFailure;
                }
            }
            logAlways("unhost fail: "+item.restoreFailure);
        }
    }
    if (immediate) performReturn(); else postToWin(performReturn);
}

function restoreAll() {
    cancelDragPreview();
    var expected=[];
    for (var i=0;i<reg.length;i++) {
        var item=reg[i];
        if (!item.nodeTab && (item.hosted || item.restoreRecord)) {
            expected.push(item);
            doUnhost(item);
        }
    }
    /* 全还原 = 面板空了：没被显式钉过尺寸的话，把高度还给"按内容撑" ——
       否则窗口停在最后一页那么高、底下挂一片空黑（"东西都没了窗口还这么大"）。宽度留着你拖的那个值。 */
    if (!sizePinned) setH = 0;
    postToWin(function () { try { applyStack(); } catch (e) { } });   // 空面板重排：摘视图 + 高度还给"按内容撑" + 收起 ◢ 手柄
    cur = -1;
    return expected;
}

/* 面板上可能不止一个界面（页面 + 叠在上面的弹窗）：列出可操作的候选，最上面优先 ——
 * 否则看得见弹窗里的按钮/输入框，tap/setText 却只认 currentItem() 而报"没找到"。 */
function itemCandidates() {
    var a = [], i;
    if (cur >= 0 && cur < reg.length && reg[cur].hosted && !reg[cur].dead && reg[cur].v) a.push(reg[cur]);
    for (i = reg.length - 1; i >= 0; i--) {              // 后登记的叠在上面 → 倒序
        var x = reg[i];
        if (!x.hosted || x.dead || !x.v) continue;
        if (a.length && a[0] === x) continue;
        a.push(x);
    }
    return a;
}

function findHosted() { for (var i = 0; i < reg.length; i++) if (reg[i].hosted && (!reg[i].dead)) return reg[i]; return null; }

function currentItem() {
    if (cur >= 0 && cur < reg.length && reg[cur].hosted && !reg[cur].dead) return reg[cur];
    return findHosted();
}

/* ---------------- 自省：控件树（坐标自己沿父链累加，不信框架的窗口映射） ---------------- */
function walk(root, depth, ox, oy, out, pv) {
    if (!root || out.length > 300) return;
    // Scrolling moves the children, never the view's own hit box. Centered
    // single-line Material buttons can have an internal scrollX over 500k.
    // The selected root may be a centered modal. Its offset belongs to
    // the host plane, not the natural coordinates used by tap and snap.
    var x = depth === 0 ? ox : ox + root.getLeft();
    var y = depth === 0 ? oy : oy + root.getTop();
    var w = root.getWidth(), h = root.getHeight();
    var cls = String(root.getClass().getSimpleName());
    var effVis = (pv === undefined || pv) && (root.getVisibility() === 0);   // 祖先不可见 → 自己也不算可见
    var item = {
        i: out.length, d: depth, cls: cls, x: x, y: y, w: w, h: h,
        cx: x + Math.round(w / 2), cy: y + Math.round(h / 2),
        vis: effVis, click: root.isClickable(),
        en: root.isEnabled(), focus: root.isFocused()
    };
    try { if (root instanceof android.widget.TextView && !(root.getTransformationMethod() instanceof android.text.method.PasswordTransformationMethod)) { var t = String(root.getText()); item.text = t.length > 40 ? t.substring(0, 40) + "…" : t; } } catch (e) { }
    try {
        var idn = root.getId();
        if (idn && idn !== -1) {
            var scriptName = Packages.com.stardust.autojs.core.ui.inflater.util.Ids.scriptIdName(idn);
            item.id = scriptName == null ? String(root.getResources().getResourceEntryName(idn)) : String(scriptName);
        }
    } catch (e) { }
    var isGroup = (root instanceof android.view.ViewGroup);
    if (item.text || item.click || item.id || !isGroup) out.push(item);
    if (isGroup) {
        var g = root;
        var childX = x - g.getScrollX(), childY = y - g.getScrollY();
        for (var k = 0; k < g.getChildCount(); k++) walk(g.getChildAt(k), depth + 1, childX, childY, out, effVis);
    }
}

function query() {
    var item = currentItem();
    if (!item || !item.v) return { err: "当前没有已托管的界面" };
    var out = [];
    walk(item.v, 0, 0, 0, out);
    return { name: item.name, nodes: out };
}

/* ---------------- 操作：真实触摸 / 赋值（都 dispatch 到托管视图内部，不依赖屏幕坐标） ---------------- */
function findByText(entry, text) {
    var out = [];
    walk(entry.v, 0, 0, 0, out);
    for (var i = 0; i < out.length; i++) {
        var n = out[i];
        if (n.text && n.text.indexOf(text) >= 0 && n.vis) return n;
    }
    for (var j = 0; j < out.length; j++) if (out[j].text && out[j].text.indexOf(text) >= 0) return out[j];
    return null;
}

function dispatchTap(entry, x, y) {
    fastScan(3000);
    var t = nowMs();
    var d = android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, x, y, 0);
    var u = android.view.MotionEvent.obtain(t, t + 60, android.view.MotionEvent.ACTION_UP, x, y, 0);
    entry.v.dispatchTouchEvent(d);
    entry.v.dispatchTouchEvent(u);
    try { d.recycle(); u.recycle(); } catch (e) { }
}

function dispatchSwipe(entry, x1, y1, x2, y2) {
    var steps = 14, t = nowMs(), ms = 260, es = [];
    es.push(android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, x1, y1, 0));
    entry.v.dispatchTouchEvent(es[0]);
    for (var i = 1; i <= steps; i++) {
        var x = x1 + (x2 - x1) * i / steps, y = y1 + (y2 - y1) * i / steps;
        var mv = android.view.MotionEvent.obtain(t, t + Math.round(ms * i / steps), android.view.MotionEvent.ACTION_MOVE, x, y, 0);
        es.push(mv);
        entry.v.dispatchTouchEvent(mv);
    }
    var up = android.view.MotionEvent.obtain(t, t + ms, android.view.MotionEvent.ACTION_UP, x2, y2, 0);
    es.push(up);
    entry.v.dispatchTouchEvent(up);
    try { for (var r = 0; r < es.length; r++) es[r].recycle(); } catch (e) { }
}

function findEditTexts(entry) {
    var out = [];
    (function walkEt(v) {
        if (!v || out.length > 20) return;
        try { if (v instanceof android.widget.EditText) out.push(v); } catch (e) { }
        if (v instanceof android.view.ViewGroup) {
            for (var i = 0; i < v.getChildCount(); i++) walkEt(v.getChildAt(i));
        }
    })(entry.v);
    return out;
}

/* 反射句柄只解一次（本函数每拍被"窗口项快查"调用；Class.forName 等跨 JNI 开销大） */
var _WMG = null, _WMGinst = null, _WMGviewsF = null, _WMGparamsF = null;
function winGlobal() {
    if (!_WMG) {
        _WMG = java.lang.Class.forName("android.view.WindowManagerGlobal");
        _WMGinst = _WMG.getMethod("getInstance").invoke(null);
        _WMGviewsF = _WMG.getDeclaredField("mViews"); _WMGviewsF.setAccessible(true);
        _WMGparamsF = _WMG.getDeclaredField("mParams"); _WMGparamsF.setAccessible(true);
    }
    return { wmg: _WMGinst, views: _WMGviewsF.get(_WMGinst), params: _WMGparamsF.get(_WMGinst) };
}

/* ============ 窗口托管（路线②）：Dialog / PopupWindow / Toast 也能搬进浮窗 ============
 * 这些弹窗各自是**独立窗口**，根本不在 Activity 的 content 视图树上 —— 只托管 content 永远带不走它们。
 * 做法：从 WindowManagerGlobal.mViews 拿到那个窗口的根视图 → 取它的内容子视图 → 塞进浮窗，
 *       并把原窗口设成「不可触摸 + 不可聚焦」（否则它空着还继续挡触摸）。
 */
function winRootAt(idx) {
    try {
        var g = winGlobal();
        if (idx < 0 || idx >= g.views.size()) return null;
        return g.views.get(idx);
    } catch (e) { return null; }
}

function contentOf(decor) {
    try {
        var c = decor.findViewById(android.R.id.content);
        if (c && c.getChildCount() > 0) return { cv: c, v: c.getChildAt(0) };
    } catch (e) { }
    try {
        if (decor instanceof android.view.ViewGroup && decor.getChildCount() > 0) {
            var d = decor.getChildAt(0);
            if (d && d.getChildCount() > 0) return { cv: d, v: d.getChildAt(0) };
        }
    } catch (e2) { }
    return null;
}

/* 量窗口项（Dialog / PopupWindow）的真实尺寸 —— 必须在 UI 线程调，且要趁它还挂在原窗口上。
 * 为什么需要它：窗口刚 show 出来时 WMS 还没跑第一趟 layout，所有 getWidth/getHeight 都是 0；
 *   而弹窗的"内容视图"在窗口里是 MATCH_PARENT×MATCH_PARENT 装进去的（PopupDecorView.createDecorView
 *   就是这么加的），拿"屏幕尺寸"当兜底量出来的一定是个满屏高的框 —— 那就是"对话框被拉长"。
 * 判据跟 WMS 一致，按窗口自己的 LayoutParams 走：
 *   LP.width/height > 0     → 窗口写死的尺寸，直接用；
 *   LP = MATCH_PARENT(-1)   → 占满可用空间；
 *   LP = WRAP_CONTENT(-2)   → 量一次窗口根视图（AT_MOST 到可用空间），量出来就是它的内容尺寸。*/
function measureWinItem(item) {
    var out = null;
    try {
        var dec = item.decor;
        var MS = android.view.View.MeasureSpec;
        var availW = device.width, availH = Math.round(device.height * 0.98);
        var lpw = -2, lph = -2;
        try {
            var g = winGlobal(), wIdx = findWinIndex(dec);      // 按视图复认：下标随时可能漂
            if (wIdx >= 0) { var wp = g.params.get(wIdx); lpw = wp.width; lph = wp.height; }
        } catch (eP) { }
        item.winLP = lpw + "×" + lph;
        var w = (lpw > 0) ? lpw : 0, h = (lph > 0) ? lph : 0;
        if (!w || !h) {
            var t = dec || item.v;                              // 量窗口根；退一步量内容视图
            if (t) t.measure(MS.makeMeasureSpec(availW, MS.AT_MOST), MS.makeMeasureSpec(availH, MS.AT_MOST));
            var mw = t ? t.getMeasuredWidth() : 0, mh = t ? t.getMeasuredHeight() : 0;
            if (!w) w = (lpw === -1) ? availW : (mw || availW);
            if (!h) h = (lph === -1) ? availH : (mh || 0);
        }
        if (w > 0 && h > 0) out = { w: w, h: h };
    } catch (e) { logAlways("量窗口尺寸失败: " + e); }
    return out;
}

/* 承载框（wrap）的底怎么铺 —— 别再一律铺白直角矩形了，那会把原生那圈圆角盖掉。
 * 窗口项（Dialog / PopupWindow）：借**窗口自己的背景**。PopupWindow 的底色（`setBackgroundDrawable`，
 *   通常就是那个带圆角的 GradientDrawable）是画在它的 PopupBackgroundView 上的，Dialog 画在 decor 上；
 *   照抄过来 → 托管出来的卡片圆角/描边跟原生一模一样，圆角外透出的是被压暗的页面（跟原生一致）。
 *   窗口压根没设背景 → 留透明：原生那种窗口在内容之外本来就画透明。
 * Activity 项使用原页面主题。Node 的独立 Surface 在所属进程内补底。 */
function itemWrapBg(it) {
    try {
        var isWin = (it && it.winIdx !== undefined && it.winIdx !== null);
        if (!isWin) {
            var color = C(0xffffffff);
            if (it && it.a && typeof VH_CONFIG !== "undefined")
                color = Packages.com.stardust.autojs.execution.HostedPageBackground.color(it.a);
            return new android.graphics.drawable.ColorDrawable(color);
        }
        var cand = [];
        try { if (it.decor) cand.push(it.decor); } catch (e0) { }
        try { if (it.cv) cand.push(it.cv); } catch (e1) { }
        try { if (it.decor && it.decor.getChildCount() > 0) cand.push(it.decor.getChildAt(0)); } catch (e2) { }
        for (var i = 0; i < cand.length; i++) {
            var bg = null;
            try { bg = cand[i].getBackground(); } catch (e3) { }
            if (!bg) continue;
            /* 同一个 Drawable 实例别塞给两个 View（callback 会被抢走）：先拷一份 */
            try { var cs = bg.getConstantState(); if (cs) return cs.newDrawable(); } catch (e4) { }
            return bg;
        }
    } catch (e) { logAlways("取承载框底色失败: " + e); }
    return null;                     // 窗口项没背景 = 透明
}

/* 搬进浮窗后原窗口要"藏起来"：只加 NOT_TOUCHABLE 不够，内容被搬走后仍会留下一块空壳（实测可见空黑框）。
 * 做法：移出屏幕（x=-5000）+ 不可触摸/不可聚焦，**尺寸不变**；还原时按 decor 记录回填。
 * ⚠ 不可缩成 1×1：实测 PopupWindow 会因此自行 dismiss（搬入内容约 1.5 秒后消失）。 */
var hiddenWins = {};
/* decor 可选，但强烈建议传。窗口下标会整体漂（前面有窗口被移除即移），而"藏窗口"是在 UI 线程队列中执行，
 * 轮到它时该下标可能已属于**其他窗口**（最坏是把本服务的浮窗移到 x=-5000，控制条消失且原值无法回填）。
 * 给了 decor 就当场按视图复认一次，找不到即放弃。 */
function setWinTouchable(idx, touchable, decor) {
    postToWin(function () {
        try {
            var g = winGlobal();
            if (decor) {
                var hit_ = -1;
                for (var i0 = 0; i0 < g.views.size(); i0++) { var vv = g.views.get(i0); if (vv && vv.equals(decor)) { hit_ = i0; break; } }
                if (hit_ < 0) { logAlways("setWinTouchable: 目标窗口已不在表里 → 放弃这次" + (touchable ? "还原" : "隐藏")); return; }
                if (hit_ !== idx) logAlways("窗口下标漂了 " + idx + "→" + hit_ + "，已按视图复认");
                idx = hit_;
            }
            var v = g.views.get(idx); var p = g.params.get(idx);
            if (!v || !p) { logAlways("setWinTouchable: 下标 " + idx + " 取不到窗口 → 跳过"); return; }
            var LP = android.view.WindowManager.LayoutParams;
            var k = hostWinKey(decor, idx);      // 按 decor 记账：下标会漂，还会被后来的新窗口复用（复用就丢了原值）
            if (touchable) {
                p.flags = p.flags & ~LP.FLAG_NOT_TOUCHABLE & ~LP.FLAG_NOT_FOCUSABLE;
                var sv = hiddenWins[k];
                if (sv) { if (sv.flags !== undefined) p.flags = sv.flags; p.width = sv.w; p.height = sv.h; p.alpha = sv.a; if (sv.x !== undefined) p.x = sv.x; if (sv.y !== undefined) p.y = sv.y; /* clear only after applyWinParams succeeds */ }
                else {                                               // 没记账也至少把"移出屏幕"撤销，别让它永远停在 x=-5000
                    if (p.x === -5000) p.x = 0;
                    if (p.alpha === 0) p.alpha = 1;
                    logAlways("setWinTouchable: 没有隐藏记录 → 按默认值还原");
                }
            } else {
                var previousFlags = p.flags;
                p.flags = p.flags | LP.FLAG_NOT_TOUCHABLE | LP.FLAG_NOT_FOCUSABLE;
                hiddenWins[k] = { flags: previousFlags, w: p.width, h: p.height, a: p.alpha, x: p.x, y: p.y };
                p.x = -5000;
            }
            applyWinParams(v, p);
            if (touchable) hiddenWins[k] = null;
        } catch (e) { if (typeof vhLastUiError !== "undefined") vhLastUiError="Window restore failed: "+e; logAlways("setWinTouchable fail: " + e); }
    });
}

/* 下发窗口参数。updateViewLayout 在 Android 10+ 是隐藏 API（Rhino 报 Cannot find function）→ 兜底走公开 API。 */
function applyWinParams(v, p) {
    try {
        var g = winGlobal();
        g.wmg.updateViewLayout(v, p);
    } catch (e1) {
        var wm = v.getContext().getSystemService(android.content.Context.WINDOW_SERVICE);
        wm.updateViewLayout(v, p);
    }
}

/* 按 DecorView 找它在 WindowManagerGlobal 里的下标 */
function findWinIndex(dec) {
    if (!dec) return -1;
    try {
        var g = winGlobal();
        for (var i = 0; i < g.views.size(); i++) {
            var v = g.views.get(i);
            if (v && v.equals(dec)) return i;
        }
    } catch (e) { logAlways("找窗口下标失败: " + e); }
    return -1;
}

/* 藏 / 还原宿主 Activity 的窗口：alpha=0 + 不可触摸。不采用"移出屏幕"（弹窗走那条路）：移出后 WMS 可能
 * 视为不可见而不排队布局，而 Activity 里仍有占位牌、还原时还要 requestFocus，保留正常布局的窗口更稳。
 * ⚠ 索引必须当场按 DecorView 复认 —— 藏时记录的是下标，真正落地却在 UI 线程队列中执行；这中间（尤其退出
 *   收尾那段）前面有窗口被移除，下标会整体漂移。实测异常：IndexOutOfBoundsException: Index: 6, Size: 6，
 *   轻则抛异常、宿主 alpha=0 留在窗口上（✕ 退出后界面回不来），重则改到**其他窗口**的参数。
 *   因此：落地前按 decor 复认，找不到即放弃；原值也按 decor 记账。 */
var hiddenHostWins = {};
function hostWinKey(decor, idx) {
    try { if (decor) return "v" + java.lang.System.identityHashCode(decor); } catch (e) { }
    return "i" + idx;
}
function actDecor(item) {
    try { return (item && item.a && item.a.getWindow) ? item.a.getWindow().getDecorView() : null; } catch (e) { return null; }
}
function setHostWinHidden(idx, hide_, decor) {
    postToWin(function () {
        try {
            var g = winGlobal();
            if (decor) {
                var hit_ = -1;
                for (var i0 = 0; i0 < g.views.size(); i0++) { var vv = g.views.get(i0); if (vv && vv.equals(decor)) { hit_ = i0; break; } }
                if (hit_ < 0) { logAlways("setHostWinHidden: 宿主窗口已不在表里（idx=" + idx + "）→ 放弃这次" + (hide_ ? "隐藏" : "还原")); return; }
                if (hit_ !== idx) logAlways("宿主窗口下标漂了 " + idx + "→" + hit_ + "，已按视图复认");
                idx = hit_;
            }
            var v = g.views.get(idx), p = g.params.get(idx);
            if (!v || !p) { logAlways("setHostWinHidden: 下标 " + idx + " 取不到窗口 → 跳过"); return; }
            var k = hostWinKey(decor, idx);
            var LP = android.view.WindowManager.LayoutParams;
            if (hide_) {
                /* ⚠ 记"原值"时要把脚本自隐造成的 alpha=0 当成 1：目标脚本会在第一行自己把 alpha 抹 0
                 *   （脚本自己内联的那几行），那不是"本来就这样"，照抄下来还原后界面还是看不见（实测）。 */
                hiddenHostWins[k] = { alpha: (p.alpha === 0 ? 1 : p.alpha), flags: p.flags };
                p.alpha = 0;
                p.flags = p.flags | LP.FLAG_NOT_TOUCHABLE;
            } else {
                var sv = hiddenHostWins[k];
                if (sv) { p.alpha = sv.alpha; p.flags = sv.flags; /* clear only after applyWinParams succeeds */ }
                else {
                    /* 没有记账（比如服务重启后留下的孤儿窗口）：至少让它回到"看得见、点得动"，
                       否则这窗口永远停在 alpha=0 —— 表现就是"✕ 退出后宿主界面回不来"。 */
                    if (p.alpha === 0) p.alpha = 1;
                    p.flags = p.flags & ~LP.FLAG_NOT_TOUCHABLE;
                    logAlways("setHostWinHidden: 没有隐藏记录 → 按默认值还原（alpha=1 + 可触摸）");
                }
            }
            applyWinParams(v, p);
            if (!hide_) hiddenHostWins[k] = null;
            logVerbose((hide_ ? "藏宿主窗 #" : "还原宿主窗 #") + idx);
        } catch (e) { if (typeof vhLastUiError !== "undefined") vhLastUiError="Host window restore failed: "+e; logAlways("藏宿主窗口失败: " + e); }
    });
}

/* 这个 DecorView 是不是某个已登记 Activity 自己的窗口？
 * Dialog 与 Activity 的根视图类名**都是** com.android.internal.policy.DecorView，光按类名分不出谁是谁 ——
 * 拿错就是把已经托管在浮窗里的那份内容再拽走一次（面板当场留白）。 */
function isActivityDecor(decor) {
    if (!decor) return false;
    for (var i = 0; i < reg.length; i++) {
        var x = reg[i];
        if (!x.a) continue;
        try { if (x.a.getWindow().getDecorView().equals(decor)) return true; } catch (e) { }
    }
    return false;
}
/* 按类名找窗口，跳过 Activity 自己的窗口与本服务的浮窗 → {"op":"hostWindow","cls":"DecorView"} 可直接定位对话框 */
function findWinByClsExclActivity(cls) {
    try {
        var g = winGlobal();
        for (var i = 0; i < g.views.size(); i++) {
            var v = g.views.get(i);
            if (!v || String(v.getClass().getName()).indexOf(cls) < 0) continue;
            if (win.root && v.equals(win.root)) continue;
            if (isActivityDecor(v)) continue;
            return i;
        }
    } catch (e) { }
    return -1;
}

function hostWindow(idx) {
    var decor = winRootAt(idx);
    if (!decor) return { err: "第 " + idx + " 个窗口不存在" };
    /* ⚠ 护栏：窗口索引随时可能变化，按索引误点会把 **viewhost 自己的浮窗** 当成
       对话框搬进自己里 —— 递归套娃、整个界面缩成一张小缩略图。两条判据：
       ① 根视图类名必须含 DecorView（Dialog/PopupWindow 的装饰类都含；我们自己的浮窗根是 FrameLayout）；
       ② 不能是 win.root 自己。 */
    try {
        if (win.root && decor.equals(win.root)) return { err: "第 " + idx + " 个窗口就是 viewhost 自己的浮窗，拒绝搬" };
        if (isActivityDecor(decor)) return { err: "第 " + idx + " 个窗口是某个 Activity 自己的窗口（根视图类名同样是 DecorView）→ 用 {\"op\":\"host\",\"name\":\"…\"} 托管它的界面，别搬它的窗口" };
        var _cn0 = String(decor.getClass().getName());
        if (_cn0.indexOf("DecorView") < 0) return { err: "第 " + idx + " 个窗口（" + decor.getClass().getSimpleName() + "）不是 Dialog/Popup，拒绝搬 —— 建议改用 {\"op\":\"hostWindow\",\"cls\":\"Popup\"}" };
    } catch (e) { }
    /* 同上：按索引命中后，再用类名复核该窗口仍属同类 */
    for (var i = 0; i < reg.length; i++) {                       // 已登记过就复用
        if (reg[i].winIdx === idx && !reg[i].dead) {
            if (!reg[i].hosted) doHost(reg[i]); else showOnly(reg[i]);
            return { ok: 1, name: reg[i].name, reused: true };
        }
    }
    var cc = null;
    postToWin(function () { try { cc = contentOf(decor); } catch (e) { } });
    waitFor(function () { return cc; }, 400, 20);   // 拿到就走：原来死等 sleep(400)，主循环上的指令全被压 400ms
    if (!cc) return { err: "这个窗口里没找到内容视图" };
    var item = {
        a: null, winIdx: idx, decor: decor, cv: cc.cv, v: cc.v,
        ph: null, hosted: false, dead: false, autoTried: true,
        name: "W" + idx + "·" + String(decor.getClass().getSimpleName())
    };
    reg.push(item);
    attachWinListener(item);                                             // 弹窗关掉（detach）立刻摘承载框 —— 别留白块
    setWinTouchable(idx, false, decor);                                  // 原窗口别再挡着
    item.wFlagsOff = true;
    doHost(item);
    dirty = true;
    return { ok: 1, name: item.name };
}

/* 自动托管用的无 sleep 版：hostWindow 需等 contentOf（最长 400ms），不能放进主循环，故全部 postToWin 排队做。 */
function hostWindowAsync(idx) {
    var decor = winRootAt(idx);
    if (!decor) return null;
    try {
        if (win.root && decor.equals(win.root)) return null;
        var cn = String(decor.getClass().getName());
        if (cn.indexOf("DecorView") < 0 && cn.indexOf("Popup") < 0) return null;
    } catch (e) { return null; }
    for (var i = 0; i < reg.length; i++) if (reg[i].winIdx === idx && !reg[i].dead) return reg[i].name;
    var item = {
        a: null, winIdx: idx, decor: decor, cv: null, v: null, ph: null,
        hosted: false, dead: false, autoTried: true, seq: ++_regSeq,
        name: "W" + idx + "·" + String(decor.getClass().getSimpleName())
    };
    reg.push(item);
    attachWinListener(item);
    dirty = true;
    postToWin(function () {
        try {
            if (item.dead) return;                                // 搬运途中弹窗被关掉 → 别往托管区塞
            var cc = contentOf(decor);
            if (!cc) { item.dead = true; logAlways("托管窗口失败：没内容 W" + idx); return; }
            item.cv = cc.cv; item.v = cc.v;
            setWinTouchable(idx, false, decor);
            item.wFlagsOff = true;
            doHost(item);
            logAlways("托管窗口 " + item.name);
        } catch (e) { logAlways("自动托管窗口异常: " + e); item.dead = true; }
    });
    return item.name;
}

/* ============ 搬视图前的 AndroidX / Compose 预检 ============
 * 背景：把 org.autojs.autojs.ui.log.LogActivity（Jetpack Compose）搬进浮窗后，AbstractComposeView.onMeasure
 *   找不到 ViewTreeLifecycleOwner → 主线程 IllegalStateException → :script 整个进程 FATAL（本服务一并被杀）。
 * 因此改为搬之前扫树：命中 Compose → 拒绝（补全三个 ViewTree*Owner 也无法挽救，composition 绑在原窗口上）；
 *   命中 AndroidX 控件（RecyclerView / MaterialToolbar 等）→ 先补 owner 再搬（实测可用）；确需硬搬传 force=true。
 * 此类界面的正确路径：PiP 真窗口 > {"op":"start"} 拉真窗口 > force 硬搬。 */
var COMPOSE_CLS = /androidx\.compose|ComposeView|AndroidComposeView/;
var OWNER_CLS = ["androidx.lifecycle.ViewTreeLifecycleOwner", "androidx.lifecycle.ViewTreeViewModelStoreOwner", "androidx.savedstate.ViewTreeSavedStateRegistryOwner"];
var OWNER_TAG = ["lifecycle", "viewmodel", "savedstate"];
var _ownerSetters = null;
var safetyMode = "auto";   // 定成常量：命中 AndroidX 就补 owner 再搬


function riskyViews(root) {
    var hits = [];
    if (typeof VH_CONFIG !== "undefined") {
        var names = Packages.com.jdkshen.aijspro.viewhost.ViewHostGeometry.inspectHierarchy(root);
        for (var i = 0; i < names.length; i++) hits.push(String(names[i]));
        return hits;
    }
    // Standalone service without the Android helper.
    var androidX = /^(androidx\.(recyclerview\.|viewpager|fragment\.app\.FragmentContainerView|appcompat\.widget\.Toolbar)|com\.google\.android\.material\.appbar\.MaterialToolbar)/;
    (function rec(v, d) {
        if (!v || d > 18) return false;
        var cn = String(v.getClass().getName());
        if (COMPOSE_CLS.test(cn)) { hits.push("C:" + cn); return true; }
        if (hits.length < 9 && androidX.test(cn)) hits.push("A:" + cn);
        if (v instanceof android.view.ViewGroup) {
            for (var j = 0, n = v.getChildCount(); j < n; j++)
                if (rec(v.getChildAt(j), d + 1)) return true;
        }
        return false;
    })(root, 0);
    return hits;
}

/* 命中里挑出 Compose 那类（C: 前缀）—— 决定"硬拦"还是"补 owner 就能搬" */
function composeHits(hits) {
    var n = 0;
    for (var i = 0; i < (hits || []).length; i++) if (hits[i].indexOf("C:") === 0) n++;
    return n;
}

/* 给搬走的视图树补 owner（v2.2：反射版，能解析到几个就补几个）
 * 用反射的原因：androidx 类在应用类加载器里，Packages.xxx 未必解析得到；
 *   而且 set(View, XxxOwner) 的具体签名随版本变，所以按"名字是 set、两个参数"来找。
 * 补的是宿主 Activity 本身 —— 它同时实现 LifecycleOwner / ViewModelStoreOwner / SavedStateRegistryOwner。 */
function ownerSetters() {
    if (_ownerSetters !== null) return _ownerSetters;
    var CL = context.getClassLoader(), n = 0;
    for (var i = 0; i < OWNER_CLS.length; i++) {
        try {
            var k = CL.loadClass(OWNER_CLS[i]), ms = k.getDeclaredMethods();
            for (var j = 0; j < ms.length; j++) {
                if (String(ms[j].getName()) === "set" && ms[j].getParameterTypes().length === 2) { n++; break; }
            }
        } catch (e) { }
    }
    _ownerSetters = n;
    logVerbose("可注入 owner " + n + "/3");
    return n;
}

function injectOwners(view, act) {
    var got = [];
    if (!view || !act) return got;
    var CL = context.getClassLoader();
    for (var i = 0; i < OWNER_CLS.length; i++) {
        var label = OWNER_TAG[i];
        try {
            var k = CL.loadClass(OWNER_CLS[i]), ms = k.getDeclaredMethods(), m = null;
            for (var j = 0; j < ms.length; j++) {
                if (String(ms[j].getName()) === "set" && ms[j].getParameterTypes().length === 2) { m = ms[j]; break; }
            }
            if (!m) continue;
            m.setAccessible(true);
            m.invoke(null, view, act);
            got.push(label);
        } catch (e) { logAlways("owner " + label + " 注入失败: " + String(e).substring(0, 90)); }
    }
    return got;
}

/* 搬之前的判断：返回 {ok, hits, advice, injectable}
 * safety=auto（默认）：命中 AndroidX/Compose 不拒绝，而是补 owner 再挂（这就是 v2.1 崩进程的那个缺口）
 * safety=strict     ：命中就拒绝，只许走真窗口
 * 三个 owner 一个都注不进去 = 补不了，那才是真的不能搬（搬了必崩进程） */
function hostPrecheck(item) {
    var out = { ok: true, hits: [], advice: "", injectable: 0 };
    try {
        if (!item.v) return out;
        if (!item.risky) item.risky = riskyViews(item.v);
        out.hits = item.risky;
        if (!item.risky.length) return out;
        out.compose = composeHits(item.risky);
        item.nativeOwners = typeof VH_CONFIG !== "undefined" &&
            Packages.com.jdkshen.aijspro.viewhost.ViewHostGeometry.supportsOwners(item.a);
        out.injectable = item.nativeOwners ? 3 : ownerSetters();
        if (out.compose > 0 && !item.force) {
            out.ok = false;
            out.advice = "Compose 界面不能搬（实测：补 owner 也照样崩进程）→ 走 {\"op\":\"start\"} 真窗口";
            return out;
        }
        if (safetyMode === "strict") {
            out.ok = false;
            out.advice = "safety=strict：命中 AndroidX/Compose 一律不搬，走真窗口";
            return out;
        }
        if (out.injectable === 0) {
            out.ok = false;
            out.advice = "三个 ViewTree*Owner 一个都注不进去（类解析失败）→ 搬出去必崩进程，改用真窗口";
            return out;
        }
        out.advice = "先补 " + out.injectable + "/3 个 ViewTree*Owner 再挂（AndroidX 树实测可用）";
        return out;
    } catch (e) { out.ok = false; out.advice = "窗口预检失败: " + e; logAlways(out.advice); return out; }
}
