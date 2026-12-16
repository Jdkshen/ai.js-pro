// Exercise real MCP command routing with two script owners and a modal stack.
// Only rendering, Android views and native event delivery are simulated here.
'use strict';
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const lib = path.resolve(__dirname, '../../../apps/app/src/main/assets/mcp/viewhost/lib');
process.env.VIEWHOST_LIB_DIR = lib;
const h = require('./zoom-regression').harness(), c = h.c;
const Frame = c.android.widget.FrameLayout;
class Field extends Frame {
    setText(value) { this.text = value; }
    getText() { return {length: () => this.text.length, toString: () => this.text}; }
    setSelection(n) { assert.equal(n, this.text.length); }
}
c.android.widget.EditText = Field;
c.android.view.ViewGroup = Frame;
c.VH_CONFIG = {sessionId:'modal', generation:'g'};
c.engines = {myEngine: () => ({id:12})};
c.android.os = {Process:{myPid: () => 9}, Build:{VERSION:{SDK_INT:36}}};
c.java.lang.Class = {forName: () => function() {}};
c.Packages = {com:{jdkshen:{aijspro:{viewhost:{ViewHostUi:{
    runBefore(deadline, run) { run(); return true; }
}}}}}};
vm.runInContext(fs.readFileSync(path.join(lib, 'integration.js'), 'utf8'), c);
c.drainUiQueue = () => true;
c.vhSaveSnapshot = data => data; // This suite substitutes metadata for the Android bitmap.
c.showTabs = true;
const posts = [];
c.Packages.com.stardust = {autojs:{engine:{node24:{ViewHostTap:{
    postLocal(root, owner, decor, args) {
        posts.push({root, owner, decor, args:JSON.parse(args)});
        return JSON.stringify({queued:true});
    }
}}}}};
c.Packages.com.stardust.autojs.engine.node24.NodeHostedActions = {
    performLocal(root, action, raw) {
        if (action === 'query') return JSON.stringify({nodes:[{text:root.title,vis:true,visibleBounds:{left:0}}]});
        const {index,value} = JSON.parse(raw);
        const field = root.getChildAt(index);
        if (!field) return JSON.stringify({code:'NODE_NOT_FOUND',message:'missing field'});
        field.setText(value);
        return JSON.stringify({index,value});
    }
};
c.cmdSnap = (options, result, item) => {
    result.data = {title:item.v.title, width:item.vw, height:item.vh};
};
function dialog(title, width = 320) {
    const root = new Frame();
    Object.assign(root, {width, height:200, title, isAttachedToWindow:()=>true, isShown:()=>true});
    root.addView(new Field());
    return root;
}
function createPage(id) {
    const item = h.item('same name', 1080, 2400, id);
    item.v.title = 'background ' + id;
    item.v.addView(new Field());
    item.a = {isDestroyed:()=>false, isFinishing:()=>false,
        getHostedDialogRoot:()=>item.dialog};
    item.dialog = dialog('dialog ' + id);
    return item;
}
const first = createPage(1), second = createPage(2);
const id = c.vhOwnTargetId(first), page = first.v, popup = first.dialog;
c.cur = 1;
function send(action, params = {}, targetId = id) {
    const reply = c.vhCommand({sessionId:'modal', action, deadline:Date.now()+2000,
        params:{targetId, path:'test.png', ...params}});
    return reply.result || reply;
}
function fails(code, fn) { assert.throws(fn, e => e.viewhostCode === code); }

assert.equal(send('query').nodes[0].text, 'dialog 1');
assert.equal(send('query', {}, c.vhOwnTargetId(second)).nodes[0].text, 'dialog 2');
assert.equal(send('query').nodes[0].vis, false);
assert.strictEqual(send('query').nodes[0].visibleBounds, null);
fails('TARGET_NOT_VISIBLE', () => send('tap', {text:'确定'}));
fails('TARGET_NOT_VISIBLE', () => send('setText', {value:'hidden'}));
assert.strictEqual(c.currentItem(), second);
c.cur = 0;
assert.equal(send('query').nodes[0].vis, true);
assert.equal(send('snap').title, 'dialog 1');
assert.equal(send('snap').width, 320);
assert.equal(send('setText', {value:'typed'}).targetId, id);
assert.equal(popup.getChildAt(0).text, 'typed');
assert.equal(page.getChildAt(0).text, undefined);
assert.equal(second.dialog.getChildAt(0).text, undefined);
assert(send('tap', {text:'确定'}).dialog);
assert.equal(send('tap', {x:319, y:199}).targetId, id);
for (const p of posts) {
    assert.strictEqual(p.root, popup);
    assert.strictEqual(p.decor, popup);
    assert.strictEqual(p.owner, first.a);
}
assert.strictEqual(c.currentItem(), first);
assert.strictEqual(first.v, page);
assert.equal(c.reg.length, 2);
console.log('PASS query/snap/setText/tap select only the requested modal and preserve tabs');

fails('INVALID_ARGUMENT', () => send('tap', {x:320, y:20}));
fails('INVALID_ARGUMENT', () => send('tap', {x:12, y:200}));
first.dialog = dialog('new modal', 0);
for (const action of ['query','snap','tap','setText'])
    fails('VIEW_NOT_READY', () => send(action, {text:'确定', value:'blocked'}));
first.dialog.width = 480;
first.dialog.removeAllViews();
fails('NODE_NOT_FOUND', () => send('setText', {value:'must not hit background'}));
assert.equal(posts.length, 2);
assert.equal(page.getChildAt(0).text, undefined);
console.log('PASS no click-through on bad coordinates, pending layout or missing input');

assert.equal(send('query').nodes[0].text, 'new modal');
assert(send('tap', {x:479, y:80}).dialog);
assert.strictEqual(posts[2].root, first.dialog);
first.dialog = popup;
assert.equal(send('query').nodes[0].text, 'dialog 1');
first.dialog = null;
assert.equal(send('snap').title, 'background 1');
assert.equal(send('query').targetId, id);
assert.equal(send('query').dialog, false);
assert.strictEqual(c.currentItem(), first);
c.cur = 1;
fails('TARGET_NOT_VISIBLE', () => send('tap', {x:1,y:1}));
assert.strictEqual(c.currentItem(), second);
c.cur = 0;
assert.equal(send('tap', {x:980, y:2300}).dialog, false);
assert.strictEqual(posts[3].root, page);
console.log('PASS dismissal restores the previous dialog then the original script root');

let visible = true, draws = 0;
c.localWindowState = () => ({contentVisible:visible});
page.isAttachedToWindow = page.isShown = () => true;
first.dialog = popup;
c.cmdSnap = (o, result, item) => {
    draws++;
    result.data = {whole:o.whole, title:item.v.title};
};
assert.equal(send('snap', {whole:true}).whole, true);
assert.equal(send('snap', {whole:false}).whole, false);
assert.equal(send('snap').dialog, true);
c.cur = 1;
fails('TARGET_NOT_VISIBLE', () => send('snap', {whole:true}));
assert.strictEqual(c.currentItem(), second);
c.cur = 0;
visible = false;
fails('TARGET_NOT_VISIBLE', () => send('snap', {whole:true}));
assert.equal(draws, 3);
popup.isShown = () => false;
assert.equal(send('snap').title, 'dialog 1');
fails('VIEW_NOT_READY', () => send('tap', {text:'确定'}));
console.log('PASS whole requires current visible tab and never changes default snapshot or tap routing');

let bound = [];
page.getContext = () => ({});
first.background = true;
first.a.setHostedDialogContainer = layer => bound.push(layer);
const before = first.wrap.getChildCount();
c.bindPageDialogs(first);
assert.strictEqual(bound[0], first.dialogLayer);
assert.equal(first.wrap.getChildCount(),before+1);
c.unbindPageDialogs(first);
assert.strictEqual(bound[1],null);
assert.equal(first.wrap.getChildCount(),before);
c.unbindPageDialogs(first);
assert.equal(bound.length,2);
console.log('PASS script-owned dialog layers unbind once and leave the natural content intact');

// A Node plane is captured outside the local UI thread. Swapping tabs between
// that capture and the local draw must not export another script's window.
{
    visible = true;
    const slot = {id:'node:7',ticket:'qa',tab:first};
    const log = [];
    let replaced = false;
    c.snapOutDir = () => '/private/';
    c.java.util = {UUID:{randomUUID:()=> 'qa'}};
    c.java.io = {File: function(path) {
        assert.equal(path,'/private/plane-qa.png');
        this.delete = () => log.push('deleted');
    }};
    const frame = {recycle:() => log.push('recycled')};
    c.android.graphics.BitmapFactory = {decodeFile:() => frame};
    const api = c.Packages.com.stardust.autojs.engine.node24;
    api.NodeHostedCommands = {alive:t => t === slot.ticket};
    api.NodeHostedSurface = {setSnapshot(v,b) {
        assert.strictEqual(v, page);
        assert(b === null || b === frame);
        log.push(b ? 'mounted' : 'cleared');
    }};
    c.vhNodeInvoke = (target, action, p) => {
        assert.equal(action,'snap');
        assert.strictEqual(p.whole,true);
        if (replaced) c.cur = 1;
        return {whole:true, path:p.path, w:first.vw, h:first.vh, dialog:true};
    };
    const draw = () => c.vhWholeNodeSnapshot(slot,{whole:true,path:'host.png'},Date.now()+2000);
    assert.equal(draw().dialog,true);
    assert.deepEqual(log.splice(0),['mounted','cleared','recycled','deleted']);
    c.cmdSnap = (o, result) => { result.err = 'no space'; };
    fails('SNAP_FAILED', draw);
    assert.deepEqual(log.splice(0),['mounted','cleared','recycled','deleted']);
    replaced = true;
    fails('TARGET_NOT_VISIBLE', draw);
    assert.deepEqual(log,['recycled','deleted']);
}
console.log('PASS Node whole snapshots recheck the active tab and clear temporary pixels on failure');

// The real Android MDButton scrolls its own centered single-line text by
// ~524k. Only scrolls of ancestors belong in the control's location.
const actualWalk = fs.readFileSync(path.join(lib, 'host.js'), 'utf8');
class Group {
    constructor(children) { this.children = children; }
    getChildCount() { return this.children.length; }
    getChildAt(i) { return this.children[i]; }
}
function measured(view, x, y, sx, sy) {
    return Object.assign(view, {
        getClass:()=>({getSimpleName:()=>'View'}), getVisibility:()=>0,
        getLeft:()=>x, getTop:()=>y, getWidth:()=>198, getHeight:()=>132,
        getScrollX:()=>sx, getScrollY:()=>sy, getId:()=>-1,
        isClickable:()=>!(view instanceof Group), isEnabled:()=>true, isFocused:()=>false,
    });
}
const walkContext = {android:{view:{ViewGroup:Group}}};
vm.runInNewContext(actualWalk.slice(actualWalk.indexOf('function walk('), actualWalk.indexOf('function query()')), walkContext);
const button = measured({}, 695, 303, 524222, 0);
const parent = measured(new Group([button]), 43, 634, 12, 70); // centered card in a larger plane
const nodes = [];
walkContext.walk(parent, 0, 0, 0, nodes);
assert.deepStrictEqual([nodes[0].x, nodes[0].y, nodes[0].cx], [683, 233, 782]);
console.log('PASS modal origin and internal text scrolling do not move the local button, ancestor scrolling does');
