/* Node-only regression checks for Android geometry and queue ordering.
 * This models API side effects; it does not measure Android rendering/FPS.
 * Run: node tests/zoom-regression.js
 */
"use strict";
var fs = require("fs"), path = require("path"), vm = require("vm"), assert = require("assert");
var root = path.resolve(__dirname, "..");
var source = {};
["host", "commands", "ui"].forEach(function (name) {
    source[name] = fs.readFileSync(path.join(process.env.VIEWHOST_LIB_DIR || path.resolve(__dirname, "../../../apps/app/src/main/assets/mcp/viewhost/lib"), name + ".js"), "utf8");
});

function harness() {
    var posts = [], animations = [], timers = [], errors = [], clock = 0, sizes = [];
    function runnable(fn) { return typeof fn === "function" ? fn : function () { fn.run(); }; }
    function LP(w, h) { this.width = w; this.height = h; this.gravity = 0; }
    function View() {
        this.lp = new LP(-2, -2); this.parent = null; this.children = [];
        this.width = 0; this.height = 0; this.sx = 1; this.sy = 1;
        this.minW = 0; this.minH = 0; this.visibility = 0; this.elevation = 0;
        this.stats = { add: 0, remove: 0, lp: 0, request: 0, measure: 0, scale: 0 };
    }
    View.prototype.getParent = function () { return this.parent; };
    View.prototype.getLayoutParams = function () { return this.lp; };
    View.prototype.setLayoutParams = function (lp) { this.lp = lp; this.stats.lp++; };
    View.prototype.getWidth = function () { return this.width; };
    View.prototype.getHeight = function () { return this.height; };
    View.prototype.getMeasuredWidth = function () { return this.width; };
    View.prototype.getMeasuredHeight = function () { return this.height; };
    View.prototype.setScaleX = function (x) { assert(Number.isFinite(x)); this.sx = x; this.stats.scale++; };
    View.prototype.setScaleY = function (y) { assert(Number.isFinite(y)); this.sy = y; this.stats.scale++; };
    View.prototype.getScaleX = function () { return this.sx; };
    View.prototype.getScaleY = function () { return this.sy; };
    View.prototype.setPivotX = View.prototype.setPivotY = function () {};
    View.prototype.setClipChildren = View.prototype.setClipToPadding = function () {};
    View.prototype.setBackground = View.prototype.setBackgroundColor = function () {};
    View.prototype.setClickable = function () {};
    View.prototype.setElevation = function (n) { this.elevation = n; };
    View.prototype.getElevation = function () { return this.elevation; };
    View.prototype.setVisibility = function (n) { this.visibility = n; };
    View.prototype.getVisibility = function () { return this.visibility; };
    View.prototype.setMinimumWidth = function (n) { this.minW = n; this.stats.request++; };
    View.prototype.setMinimumHeight = function (n) { this.minH = n; this.stats.request++; };
    View.prototype.getMinimumWidth = function () { return this.minW; };
    View.prototype.getMinimumHeight = function () { return this.minH; };
    View.prototype.requestLayout = View.prototype.forceLayout = function () { this.stats.request++; };
    View.prototype.invalidate = function () {};
    View.prototype.requestFocus = function () { return true; };
    View.prototype.setTag = function (key, value) { if (!this.tags) this.tags = {}; this.tags[key] = value; };
    View.prototype.getTag = function (key) { return this.tags ? this.tags[key] : null; };
    View.prototype.getChildCount = function () { return this.children.length; };
    View.prototype.getChildAt = function (i) { return this.children[i] || null; };
    View.prototype.indexOfChild = function (child) { return this.children.indexOf(child); };
    View.prototype.addView = function (child, indexOrLP, lp) {
        assert(child, "cannot add null"); assert(!child.parent, "already has a parent");
        var index = typeof indexOrLP === "number" ? indexOrLP : this.children.length;
        if (typeof indexOrLP === "object") child.setLayoutParams(indexOrLP);
        if (lp) child.setLayoutParams(lp);
        this.children.splice(index, 0, child); child.parent = this; child.stats.add++;
    };
    View.prototype.removeView = function (child) {
        var i = this.children.indexOf(child);
        if (i >= 0) { this.children.splice(i, 1); child.parent = null; child.stats.remove++; }
    };
    View.prototype.removeViewAt = function (i) { this.removeView(this.children[i]); };
    View.prototype.removeAllViews = function () {
        while (this.children.length) this.removeView(this.children[this.children.length - 1]);
    };
    View.prototype.bringChildToFront = function (child) {
        var i = this.children.indexOf(child); assert(i >= 0);
        this.children.splice(i, 1); this.children.push(child);
    };
    View.prototype.bringToFront = function () { if (this.parent) this.parent.bringChildToFront(this); };
    View.prototype.post = function (fn) { posts.push(runnable(fn)); return true; };
    View.prototype.postOnAnimation = function (fn) { animations.push(runnable(fn)); };
    View.prototype.postDelayed = function (fn, delay) { timers.push({ at: clock + delay, fn: runnable(fn) }); return true; };
    View.prototype.removeCallbacks = function () { /* Generation checks remain observable. */ };
    View.prototype.setOnTouchListener = function (fn) { this.touch = fn; };
    View.prototype.setOnClickListener = function (fn) { this.click = fn; };
    View.prototype.measure = function () { this.stats.measure++; };
    var win = { root: new View(), hostArea: new View(), bar: new View(), bResize: new View(),
        bDrag: new View(), bTitle: new View(), panel: new View(), tabRow: new View(),
        bZoomIn: new View(), bZoomOut: new View(), bFit: new View(), bRestore: new View(), bExit: new View(),
        getX: function () { return 0; }, getY: function () { return 0; },
        setSize: function (w, h) { sizes.push([w, h]); },
        disableFocus: function () {}, requestFocus: function () {} };
    win.root.width = 648; win.root.height = 1000;
    win.hostArea.width = 648; win.hostArea.height = 900;
    win.root.lp = new LP(648, -2); win.hostArea.lp = new LP(-1, -2);
    var ctx = {
        console: console, device: { width: 1080, height: 2400 }, px: Math.round, C: function (n) { return n | 0; },
        context: { getFilesDir: function(){ return "/private/test"; }, getResources: function () { return { getIdentifier: function () { return 0; } }; }, getPackageName: function () { return "test"; } },
        android: { widget: { FrameLayout: View }, view: { View: View, Gravity: { CENTER: 17, TOP: 48, LEFT: 3 } },
            graphics: { drawable: { ColorDrawable: function () {} } } },
        java: { lang: { Runnable: function (o) { return o; } } },
        reg: [], cur: -1, win: win, shuttingDown: false, _exiting: false, _winClosed: false, closed: false,
        collapsed: false, dirty: false, postToWin: function (fn) { posts.push(fn); },
        TAG_KEY: 123, PH_KEY: 124,
        nowMs: function () { return clock; }, logAlways: function (s) { errors.push(String(s)); },
        logVerbose: function () {}, signalWake: function () {}, toast: function () {},
        setTimeout: function (fn, delay) { timers.push({ at: clock + delay, fn: fn }); }
    };
    View.LayoutParams = LP;
    View.MeasureSpec = { AT_MOST: 1, EXACTLY: 2, makeMeasureSpec: function (size) { return size; } };
    vm.createContext(ctx);
    ["host", "commands", "ui"].forEach(function (name) { vm.runInContext(source[name], ctx, { filename: "lib/" + name + ".js" }); });
    // UI theme/initial button wiring is outside the geometry under test.
    posts.length = 0;
    ["bumpLayout", "showPanelNow", "updateTitle", "syncPanelVisibility", "revealWin", "expectHostHeight", "applyBar", "restyleForWidth"].forEach(function (name) { ctx[name] = function () {}; });
    ctx.itemWrapBg = function () { return null; };
    ctx.findWinIndex = function () { return 0; };
    ctx.minWinW = function () { return 486; };

    function layoutView(v, parentW, parentH) {
        var w = v.lp.width >= 0 ? v.lp.width : (v.lp.width === -1 ? parentW : v.width);
        var h = v.lp.height >= 0 ? v.lp.height : (v.lp.height === -1 ? parentH : v.height);
        v.width = w; v.height = h;
        v.children.forEach(function (child) { layoutView(child, w, h); });
        if (v.lp.height === -2 && v.children.length) v.height = Math.max.apply(Math, v.children.map(function (c) { return c.height; }).concat(v.minH));
    }
    function layout() {
        win.root.width = win.root.lp.width > 0 ? win.root.lp.width : ctx.setW;
        layoutView(win.hostArea, win.root.width, 900);
    }
    function flushPosts() {
        var count = 0;
        while (posts.length) { assert(++count < 10000, "unbounded post queue"); posts.shift()(); }
    }
    function frame() {
        flushPosts();
        var pending = animations.splice(0); clock += 16;
        pending.forEach(function (fn) { fn(); }); flushPosts(); layout();
    }
    function drain() {
        var rounds = 0;
        while (posts.length || animations.length || timers.length) {
            assert(++rounds <= 1000, "queues did not settle");
            if (posts.length || animations.length) frame();
            else {
                timers.sort(function (a, b) { return a.at - b.at; });
                var task = timers.shift(); clock = Math.max(clock, task.at); task.fn();
            }
        }
        noErrors();
    }
    function noErrors() { assert.deepStrictEqual(errors, [], "production caught an exception: " + errors.join("\n")); }
    function item(name, w, h, seq, winIdx) {
        var v = new View(), wrap = new View();
        v.width = w; v.height = h; v.lp = new LP(w, h); wrap.addView(v);
        var it = { name: name, v: v, wrap: wrap, cv: new View(), vw: w, vh: h, hosted: true, dead: false, seq: seq || 1 };
        if (winIdx !== undefined) it.winIdx = winIdx;
        ctx.reg.push(it); if (ctx.cur < 0) ctx.cur = ctx.reg.length - 1;
        return it;
    }
    function touch(action, x, y) {
        var e = { ACTION_DOWN: 0, ACTION_UP: 1, ACTION_MOVE: 2, ACTION_CANCEL: 3,
            getAction: function () { return action; }, getActionMasked: function () { return action; },
            getRawX: function () { return x || 0; }, getRawY: function () { return y || 0; } };
        assert(win.bResize.touch, "resizer listener missing"); win.bResize.touch(win.bResize, e);
    }
    return { c: ctx, win: win, item: item, drain: drain, frame: frame, flushPosts: flushPosts,
        touch: touch, errors: errors, animations: animations, posts: posts, timers: timers, sizes: sizes, noErrors: noErrors };
}

function approx(a, b, message) { assert(Math.abs(a - b) < 0.0001, (message || "mismatch") + ": " + a + " vs " + b); }
function snapshot(it) { return { v: Object.assign({}, it.v.stats), wrap: Object.assign({}, it.wrap.stats) }; }
function assertStable(it, before) {
    assert.strictEqual(it.v.stats.add, before.v.add, "content reattached");
    assert.strictEqual(it.v.stats.remove, before.v.remove, "content detached");
    assert.strictEqual(it.v.stats.lp, before.v.lp, "natural content LayoutParams changed");
    assert.strictEqual(it.wrap.stats.add, before.wrap.add, "wrapper reattached");
    assert.strictEqual(it.wrap.stats.remove, before.wrap.remove, "wrapper detached");
}
var cases = [], measurements = [];
function test(name, fn) { cases.push({ name: name, run: fn }); }

test("stack zoom preserves page and popup attachment/natural layout", function () {
    var h = harness(), a = h.item("page", 1080, 1800, 1, 0), b = h.item("popup", 800, 300, 2, 1);
    h.c.applyStack(); h.drain(); var sa = snapshot(a), sb = snapshot(b);
    [0.5, 0.4, 0.55, 0.3, 0.6].forEach(function (z) { h.c.zoomV = z; h.c.fitHosted(a); h.drain(); assertStable(a, sa); assertStable(b, sb); });
    approx(a.v.sx, 0.6); approx(b.v.sx, 0.6);
});
test("single-item scale/stretch switches keep content parent and natural size", function () {
    var h = harness(), a = h.item("page", 1080, 1800);
    h.c.stackMode = false; h.c.applyFit(a); h.drain(); var sa = snapshot(a);
    h.c.zoomV = 0.4; h.c.applyFit(a); h.drain(); assertStable(a, sa);
    h.c.fitMode = "stretch"; h.c.setW = 900; h.c.setH = 500; h.c.applyFit(a); h.drain();
    assertStable(a, sa); approx(a.v.sx, 900 / 1080); approx(a.v.sy, 500 / 1800);
    assert.strictEqual(a.v.lp.width, 1080); assert.strictEqual(a.v.lp.height, 1800);
});
test("scale target uses requested width while measured width is stale", function () {
    var h = harness(); h.item("page", 1080, 1800);
    h.win.hostArea.width = 648; h.c.setW = 900; h.c.setH = 0;
    approx(h.c.autoScale(1080, 1800), 900 / 1080);
});
test("stretch target uses requested dimensions while measured size is stale", function () {
    var h = harness(), a = h.item("page", 1080, 1800);
    h.c.fitMode = "stretch"; h.c.setW = 900; h.c.setH = 500;
    h.win.hostArea.width = 648; h.win.hostArea.height = 900;
    var z = h.c.stackScale(a); approx(z.sx, 900 / 1080); approx(z.sy, 500 / 1800);
});
test("drag updates both transparent popup and visible base page", function () {
    var h = harness(), a = h.item("page", 1080, 1800, 1, 0), b = h.item("popup", 800, 300, 2, 1);
    h.c.applyStack(); h.drain(); var sa = snapshot(a), sb = snapshot(b);
    h.c.applyDragGeom(540, 900); h.drain();
    approx(a.v.sx, 0.5); approx(b.v.sx, 0.5); assertStable(a, sa); assertStable(b, sb);
});
test("drag keeps manual zoom factor and final fit does not jump", function () {
    var h = harness(), a = h.item("page", 1080, 1800, 1, 0), b = h.item("popup", 800, 300, 2, 1);
    h.c.zoomV = 0.3; h.c.applyStack(); h.drain();
    h.c.applyDragGeom(810, 1350); h.drain(); var ax = a.v.sx, bx = b.v.sx;
    h.c.setW = 810; h.c.setH = 0; h.c.fitHosted(a); h.drain();
    approx(a.v.sx, ax, "page changed at commit"); approx(b.v.sx, bx, "popup changed at commit");
});
test("independent-fit drag and commit use the same per-item scales", function () {
    var h = harness(), a = h.item("page", 1080, 1800, 1, 0), b = h.item("popup", 800, 300, 2, 1);
    h.c.uniFit = false; h.c.applyStack(); h.drain(); h.c.applyDragGeom(540, 900); h.drain();
    var ax = a.v.sx, bx = b.v.sx;
    h.c.setW = 540; h.c.setH = 0; h.c.fitHosted(a); h.drain();
    approx(a.v.sx, ax); approx(b.v.sx, bx); approx(b.v.sx, 540 / 800);
});
test("many moves before a frame have bounded work and latest target wins", function () {
    var h = harness(), a = h.item("page", 1080, 1800);
    h.c.applyStack(); h.drain(); var initialLP = a.wrap.stats.lp;
    for (var i = 0; i < 100; i++) h.c.applyDragGeom(500 + i, 900);
    assert(h.animations.length <= 1, "MOVE queued more than one animation"); h.drain();
    approx(a.v.sx, 599 / 1080); assert(a.wrap.stats.lp - initialLP <= 2, "MOVE performed work per event");
    if (h.c.resizePerf) measurements.push({ scenario: "100 MOVE before one frame", moves: h.c.resizePerf.moves,
        mergedMoves: h.c.resizePerf.mergedMoves, frames: h.c.resizePerf.frames, wrapperLayoutUpdates: a.wrap.stats.lp - initialLP });
});
test("stretch UP commits last event before queued frame/layout has run", function () {
    var h = harness(), a = h.item("page", 1080, 1800);
    h.c.fitMode = "stretch"; h.c.setH = 900; h.c.applyStack(); h.drain(); h.c.bindResizer();
    h.touch(0, 0, 0); h.touch(2, 100, -300); h.touch(1, 100, -300);
    h.drain(); assert.strictEqual(h.c.setW, 748); assert.strictEqual(h.c.setH, 600, "UP used previous measured height");
    approx(a.v.sx, 748 / 1080); approx(a.v.sy, 600 / 1800);
});
test("CANCEL flushes safely and another drag still works", function () {
    var h = harness(), a = h.item("page", 1080, 1800);
    h.c.applyStack(); h.drain(); h.c.bindResizer();
    h.touch(0); h.touch(2, 80, 0); h.touch(3, 80, 0); h.drain();
    var committed = h.c.setW;
    assert.strictEqual(h.win.root.lp.width, committed, "cancel leaves root different from committed width");
    h.touch(0); h.touch(2, 40, 0); h.touch(1, 40, 0); h.drain();
    assert.strictEqual(h.c.setW, committed + 40); approx(a.v.sx, h.c.setW / 1080);
});
function foldedHarness() {
    const h = harness(), c = h.c, w = h.win;
    h.item("demo", 1080, 2160);
    c.applyStack(); h.drain();
    c.collapsed = true; c.barMode = "dot"; w.panel.setVisibility(8);
    w.root.height = 72;
    w.root.isShown = w.hostArea.isShown = () => true;
    w.root.getAlpha = () => 1;
    w.hostArea.getGlobalVisibleRect = () => true;
    c.android.graphics.Rect = function () {
        this.left = 0; this.top = 80; this.right = 1080; this.bottom = 2160;
        this.isEmpty = () => false;
    };
    c.java.lang.Integer = { TYPE: 1 };
    c.java.lang.reflect = {Array:{newInstance:()=>[0,0]}};
    w.root.getWindowVisibleDisplayFrame = () => {};
    w.root.getLocationOnScreen = pos => {pos[0] = w.getX();pos[1] = w.getY()+80;};
    c.applyBar = () => w.panel.setVisibility(c.barMode==="full" && !c.collapsed ? 0 : 8);
    return h;
}
test("collapsed content cannot report the stale measured height of a GONE View", function () {
    const h = foldedHarness(), c = h.c;
    assert(h.win.hostArea.getHeight()>0);
    const info=c.localWindowState();
    assert.equal(info.contentHeightPx,0);assert(!info.contentVisible);
    assert.equal(info.mode,"dot");assert(info.autoHeight);
    assert(c.collapsed);assert.equal(c.barMode,"dot");
});
test("one dot tap restores the full panel even after a separate fold", function () {
    const h = foldedHarness(), c = h.c;
    c.toggleBar();h.drain();
    assert.equal(c.barMode,"full");assert(!c.collapsed);
    assert.equal(h.win.panel.getVisibility(),0);
    assert(c.localWindowState().contentVisible);
    assert(!c.expandHostedPanel());
});
test("an explicit height survives width clamping during MCP expansion", function () {
    const h = foldedHarness(), c = h.c, r = {};
    c.cmdResize({w:330,h:620,openPanel:true},r);h.drain();
    assert.equal(c.setW,486);assert.equal(c.setH,620);
    assert.equal(r.data.calcH,620);assert(!c.collapsed);assert.equal(c.barMode,"full");
    assert.equal(c.localWindowState().contentHeightPx,620);
});
test("narrow auto height is computed from clamped width, passive layout keeps the dot", function () {
    const h=foldedHarness(), c=h.c, r={};
    c.fitHosted(c.currentItem());h.drain();
    assert(c.collapsed);assert.equal(c.barMode,"dot");
    c.cmdResize({w:330,h:0,openPanel:true},r);h.drain();
    assert.equal(c.setH,0);assert.equal(r.data.calcH,972);
    assert(c.localWindowState().autoHeight);assert(c.localWindowState().contentVisible);
});
test("stretch with an unmeasured panel does not use the 72 pixel dot height", function () {
    const h = foldedHarness(), c = h.c;
    h.win.hostArea.height=0;
    c.expandHostedPanel();c.switchFitMode("stretch");h.drain();
    assert.equal(c.setH,1296);
});
test("a minimized edge window moves back inside the display but a new drag wins", function () {
    const h=foldedHarness(),w=h.win;
    let x=1000, y=2050;
    w.getX=()=>x;w.getY=()=>y;w.setPosition=(left,top)=>{x=left;y=top;};
    h.c.toggleBar();h.drain();
    assert.equal(x,1080-w.root.width);assert.equal(y,2160-80-w.root.height);
    h.c.toggleBar();h.c.toggleBar();x=938;h.drain();assert.equal(x,938);
});
test("hidden tabs never constrain selected tab scale, including grip preview", function () {
    const h=harness(),c=h.c;
    const a=h.item("Rhino",720,1280), b=h.item("Node",1440,2560);
    c.stackMode=false; c.showTabs=true; c.uniFit=true;
    c.applyFit(a); h.drain(); approx(a.v.sx,648/720);
    c.applyDragGeomNow(720,1280); h.drain(); approx(a.v.sx,1);
    c.cur=1;c.applyFit(b);h.drain();approx(b.v.sx,648/1440);
    c.cur=0;c.applyFit(a);h.drain();approx(a.v.sx,648/720);
});
test("toolbar fold expands inside visible bounds even after moving to bottom right", function () {
    const h=foldedHarness(),c=h.c,w=h.win;
    let x=870,y=1950;
    w.getX=()=>x;w.getY=()=>y;w.setPosition=(left,top)=>{x=left;y=top;};
    c.barMode="full"; w.root.height=1234;
    c.fold();h.drain();
    assert(!c.collapsed);assert.equal(w.bResize.getVisibility(),0);
    assert.equal(x+w.root.width,1080); assert.equal(y+80+w.root.height,2160);
});
test("a tiny explicit height keeps the grip clear of the close button and tabs", function () {
    const h=harness(), c=h.c;
    h.item("Tiny",1080,20);h.item("Hidden",720,1080);
    h.win.root.isShown=()=>true;
    c.stackMode=false;c.showTabs=true;
    c.cmdResize({w:648,h:1},{});h.drain();
    assert.equal(c.setH,1);assert.equal(h.win.panel.getMinimumHeight(),90+57);
    c.fold();h.drain();assert.equal(h.win.panel.getMinimumHeight(),0);
    c.fold();h.drain();assert.equal(h.win.panel.getMinimumHeight(),90+57);
});
test("oversized MCP resize and zoom reserve status, toolbar, tabs and Node grip", function () {
    const h=harness(),c=h.c,r={},w=h.win;
    c.stackMode=false; c.showTabs=true;
    const a=h.item("Node",1080,2400);a.nodeTab=true;
    h.item("QuickJS",720,1280);
    c.panelFrame={left:101,right:2355,top:60,bottom:1000};
    c.dividerPx=4;
    c.cmdResize({w:16000,h:16000},r);h.drain();
    // 940 usable pixels less 110 toolbar, 4 divider, 90 tab row, 95 Node grip.
    assert.equal(r.data.calcW,2254);assert.equal(r.data.calcH,641);
    assert.equal(c.setW,2254);assert.equal(w.hostArea.height,641);
    c.cmdResize({w:1800},r);h.drain();
    assert.equal(c.setH,0);assert.equal(w.hostArea.height,641);
    c.cur=1;c.fitHosted(c.currentItem());h.drain();
    assert.equal(w.hostArea.height,736);
    c.cur=0;c.fitHosted(a);h.drain();
    assert.equal(w.hostArea.height,641);
});
test("display rotation clamps overflow while preserving a user-sized viewport that fits", function () {
    const h=foldedHarness(),c=h.c,w=h.win;
    let callback,dm={widthPixels:1080,heightPixels:2400};
    c.android.view.ViewTreeObserver={OnGlobalLayoutListener:function(o){return o;}};
    w.root.getViewTreeObserver=()=>({addOnGlobalLayoutListener:o=>{callback=o.onGlobalLayout;}});
    w.root.getResources=()=>({getDisplayMetrics:()=>dm});
    w.barLine={getLayoutParams:()=>({height:3})};
    w.root.getWindowVisibleDisplayFrame=rect=>{
        rect.right=dm.widthPixels;rect.bottom=dm.heightPixels-80;
    };
    c.watchPanelBounds(); c.toggleBar();h.drain();
    c.cmdResize({w:780,h:620},{});h.drain();callback();h.drain();
    dm={widthPixels:2400,heightPixels:1080}; callback(); h.drain();
    assert.equal(c.setW,780);assert.equal(c.setH,620);
    c.cmdResize({w:1960,h:620},{});h.drain();
    dm={widthPixels:1080,heightPixels:2400}; callback(); h.drain();
    assert.equal(c.setW,1080); assert.equal(c.setH,620);
});
test("selected tab is revealed after layout on width change, stale selection is ignored", function () {
    const h=harness(),c=h.c;
    let scroll=0,right=0;
    const chip={getParent:()=>({}),getLayoutParams:()=>({width:196}),getLeft:()=>right-196,getRight:()=>right};
    c.hostTabs=Array.from({length:5},()=>({chip}));
    c.selectedTab=c.hostTabs[4]; c.setW=500;
    c.tabScroll={getWidth:()=>500,getScrollX:()=>scroll,scrollTo:x=>{scroll=x;}};
    c.sizeTabStrip();h.frame();right=1022;h.drain();assert.equal(scroll,532);
    c.revealSelectedTab();h.frame();right=328;c.selectedTab=null;h.drain();assert.equal(scroll,532);
});
test("old drag frame cannot overwrite later RPC resize", function () {
    var h = harness(), a = h.item("page", 1080, 1800);
    h.c.applyStack(); h.drain(); h.c.applyDragGeom(800, 1300);
    var r = {}; h.c.cmdResize({ w: 900, h: 500 }, r); h.drain();
    assert(!r.err, r.err); assert.strictEqual(h.c.setW, 900); assert.strictEqual(h.win.root.lp.width, 900);
    assert.strictEqual(h.win.hostArea.lp.height, 500); h.noErrors();
});
test("RPC resize burst settles with bounded fits and latest dimensions", function () {
    var h = harness(), a = h.item("page", 1080, 1800), count = 0;
    // New versions expose the synchronous pass. Older versions enqueue each pass
    // through applyStack; instrument that public entry instead of counting zero.
    var fitName = typeof h.c.applyStackNow === "function" ? "applyStackNow" : "applyStack";
    var fit = h.c[fitName];
    assert.strictEqual(typeof fit, "function", "stack layout API missing");
    h.c[fitName] = function () { count++; return fit.apply(this, arguments); };
    for (var i = 0; i < 30; i++) { var r = {}; h.c.cmdResize({ w: 700 + i, h: 500 }, r); assert(!r.err, r.err); }
    h.drain(); assert.strictEqual(h.c.setW, 729); assert.strictEqual(h.win.root.lp.width, 729);
    assert(count <= 5, "30 requests generated " + count + " layout calls via " + fitName);
    assert.strictEqual(h.timers.length, 0); assert.strictEqual(a.v.lp.width, 1080);
    if (h.c.resizePerf) measurements.push({ scenario: "30 RPC resize before draining", fitPasses: h.c.resizePerf.fitPasses,
        contentLayoutUpdates: a.v.stats.lp, contentAddsAfterInitialAttach: a.v.stats.add - 1, contentRemoves: a.v.stats.remove,
        finalWidth: h.c.setW, finalHeight: h.c.setH });
});
test("same-name same-size item replacement cannot reuse old attachment", function () {
    var h = harness(), a = h.item("same", 1080, 1800, 1, 0);
    h.c.applyStack(); h.drain();
    a.hosted = false; var b = h.item("same", 1080, 1800, 2, 0); h.c.cur = 1;
    h.c.applyStack(); h.drain();
    assert.strictEqual(a.wrap.parent, null); assert.strictEqual(b.wrap.parent, h.win.hostArea);
    assert.strictEqual(b.v.parent, b.wrap);
});
test("popup dismissal removes dimmer without detaching base page", function () {
    var h = harness(), a = h.item("page", 1080, 1800, 1, 0), b = h.item("popup", 800, 300, 2, 1);
    h.c.applyStack(); h.drain(); var before = snapshot(a);
    assert.strictEqual(h.win.hostArea.children.length, 3);
    b.hosted = false; h.c.applyStack(); h.drain();
    assert.strictEqual(h.win.hostArea.children.length, 1);
    assert.strictEqual(h.win.hostArea.children[0], a.wrap); assert.strictEqual(b.wrap.parent, null);
    assertStable(a, before);
});
test("Z-order changes reorder existing wrappers without detaching", function () {
    var h = harness(), a = h.item("a", 1080, 1800, 1, 0), b = h.item("b", 800, 300, 2, 1);
    h.c.applyStack(); h.drain(); var sa = snapshot(a), sb = snapshot(b);
    a.winIdx = 2; h.c.applyStack(); h.drain();
    assert.strictEqual(h.win.hostArea.children[0], b.wrap);
    assert.strictEqual(h.win.hostArea.children[2], a.wrap); assertStable(a, sa); assertStable(b, sb);
});
test("minimum sizes left by older layout cannot block shrinking", function () {
    var h = harness(), a = h.item("page", 1080, 1800);
    a.wrap.setMinimumWidth(1000); a.wrap.setMinimumHeight(2000);
    h.c.applyStack(); h.drain(); h.c.applyDragGeom(540, 900); h.drain();
    assert.strictEqual(a.wrap.minW, 0); assert.strictEqual(a.wrap.minH, 0);
    assert.strictEqual(a.wrap.lp.width, 540); assert.strictEqual(a.wrap.lp.height, 900);
});
test("explicit resize height can be released by width-only resize", function () {
    var h = harness(), a = h.item("page", 1080, 1800);
    var r = {}; h.c.cmdResize({ w: 900, h: 500 }, r); h.drain(); assert.strictEqual(h.c.sizePinned, true);
    h.c.cmdResize({ w: 600 }, r); h.drain();
    assert.strictEqual(h.c.setH, 0); assert.strictEqual(h.c.sizePinned, false);
    assert.strictEqual(h.win.hostArea.lp.height, 1000); approx(a.v.sx, 600 / 1080);
});
test("all dead items leave no wrappers or dimmer in host area", function () {
    var h = harness(), a = h.item("page", 1080, 1800, 1, 0), b = h.item("popup", 800, 300, 2, 1);
    h.c.applyStack(); h.drain(); a.dead = true; b.dead = true; h.c.applyStack(); h.drain();
    assert.strictEqual(h.win.hostArea.children.length, 0);
    assert.strictEqual(h.win.hostArea.lp.height, -2);
});
test("single-page drag UP releases temporary height before later zoom", function () {
    var h = harness(), a = h.item("page", 1080, 1800);
    h.c.stackMode = false; h.c.applyFit(a); h.drain(); h.c.bindResizer();
    h.touch(0); h.touch(2, 100, 0); h.touch(1, 100, 0); h.drain();
    assert.strictEqual(h.c.setH, 0);
    h.c.zoomV = 0.3; h.c.fitHosted(a); h.drain();
    assert.strictEqual(h.win.hostArea.height, 540, "single-page area retained previous drag height");
});
test("switching from stack to single-page does not retain stack height", function () {
    var h = harness(), a = h.item("page", 1080, 1800, 1, 0), b = h.item("popup", 800, 300, 2, 1);
    h.c.applyStack(); h.drain(); h.c.stackMode = false; h.c.cur = 0;
    h.c.zoomV = 0.3; h.c.fitHosted(a); h.drain();
    assert.strictEqual(h.win.hostArea.children.length, 1); assert.strictEqual(b.wrap.parent, null);
    assert.strictEqual(h.win.hostArea.height, 540, "single-page area retained previous stack height");
});
test("restore during pending drag returns views and clears host children", function () {
    var h = harness(), a = h.item("page", 1080, 1800, 1, 0), b = h.item("popup", 800, 300, 2, 1);
    h.c.applyStack(); h.drain(); h.c.applyDragGeom(800, 1300); h.c.restoreAll(); h.drain();
    assert.strictEqual(a.v.parent, a.cv); assert.strictEqual(b.v.parent, b.cv);
    assert.strictEqual(a.v.sx, 1); assert.strictEqual(b.v.sx, 1);
    assert.strictEqual(h.win.hostArea.children.length, 0);
});
test("single-page restore removes its empty wrapper", function () {
    var h = harness(), a = h.item("page", 1080, 1800);
    h.c.stackMode = false; h.c.applyFit(a); h.drain(); h.c.restoreAll(); h.drain();
    assert.strictEqual(a.v.parent, a.cv); assert.strictEqual(h.win.hostArea.children.length, 0);
});
test("animation already queued becomes inert when window closes", function () {
    var h = harness(), a = h.item("page", 1080, 1800);
    h.c.applyStack(); h.drain(); var before = snapshot(a), dimensions = h.sizes.length;
    h.c.applyDragGeom(800, 1300); h.c.fitHosted(a); h.c._winClosed = true; h.drain();
    assertStable(a, before); assert.strictEqual(h.sizes.length, dimensions);
});
test("UP without moving resumes layout requested while handle was held", function () {
    var h = harness(); h.item("page", 1080, 1800, 1, 0);
    h.c.applyStack(); h.drain(); h.c.bindResizer(); h.touch(0);
    var popup = h.item("popup", 800, 300, 2, 1); h.c.fitHosted(popup); h.drain();
    h.touch(1); h.drain(); assert.strictEqual(popup.wrap.parent, h.win.hostArea);
});
test("CANCEL without moving resumes layout requested while handle was held", function () {
    var h = harness(); h.item("page", 1080, 1800, 1, 0);
    h.c.applyStack(); h.drain(); h.c.bindResizer(); h.touch(0);
    var popup = h.item("popup", 800, 300, 2, 1); h.c.fitHosted(popup); h.drain();
    h.touch(3); h.drain(); assert.strictEqual(popup.wrap.parent, h.win.hostArea);
});
test("zoom at limit is a no-op", function () {
    var h = harness(), a = h.item("page", 1080, 1800), calls = 0;
    h.c.applyStack(); h.drain(); h.c.zoomV = h.c.zoomMax;
    h.c.fitHosted = function () { calls++; }; h.c.nudgeZoom(1.15);
    assert.strictEqual(calls, 0, "upper limit queued another fit");
    h.c.zoomV = 0.05; h.c.nudgeZoom(1 / 1.15); assert.strictEqual(calls, 0, "lower limit queued another fit");
});

test("diagonal grip paths do not jump when the leading axis changes", function () {
    var h = harness();
    h.item("page", 1080, 2160);
    h.c.applyStack(); h.drain(); h.c.bindResizer();
    h.touch(0,0,0); h.touch(2,150,149); h.frame();
    var before=h.win.root.lp.width;
    h.touch(2,150,151); h.frame();
    assert(Math.abs(h.win.root.lp.width-before)<=2);
    h.touch(1,150,151); h.drain();
});
test("zoom animation rebases repeated taps and yields to a new resize", function () {
    var h=harness(), item=h.item("page",1080,1800), c=h.c, samples=[], commits=0;
    c.applyStack(); h.drain();
    c.VH_CONFIG={};
    c.applyDragGeomNow=function(w,ht,z){samples.push(z);};
    c.fitHosted=function(){commits++;};
    var max=c.zoomMax;
    c.nudgeZoom(1/1.15);h.frame();h.frame();
    assert(samples.length===2 && samples[0]<max && samples[1]<samples[0]);
    c.nudgeZoom(1/1.15);h.drain();
    assert.strictEqual(commits,1);
    assert(samples.every(function(z,i){return !i||z<=samples[i-1];}));
    c.nudgeZoom(1.15);h.frame();
    var before=samples.length;
    c.cancelDragPreview();h.drain();
    assert.strictEqual(samples.length,before);
    assert.strictEqual(c._zoomActive,false);
    assert.strictEqual(commits,1);
});
test("zooming back to fit releases the manual ceiling",function(){
    var h=harness(), item=h.item("page",1080,1800);
    h.c.applyStack();h.drain();h.c.nudgeZoom(1/1.15);h.drain();
    h.c.nudgeZoom(1.15);h.drain();
    assert.strictEqual(h.c.zoomV,0);
    h.c.setW=810;h.c.fitHosted(item);h.drain();
    approx(item.v.sx,810/1080);
});

if (require.main === module) {
var failures = 0;
cases.forEach(function (t) {
    try { t.run(); console.log("PASS " + t.name); }
    catch (e) { failures++; console.error("FAIL " + t.name + "\n" + e.stack); }
});
console.log("\n" + (cases.length - failures) + "/" + cases.length + " passed");
measurements.forEach(function (m) { console.log("METRIC " + JSON.stringify(m)); });
process.exitCode = failures ? 1 : 0;

}
module.exports = { harness: harness };
