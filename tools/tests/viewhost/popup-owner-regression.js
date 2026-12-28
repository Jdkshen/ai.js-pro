// Use real ViewHost routing with mock Android windows. Native lifecycle and
// callbacks are covered separately by ViewHostControlDeviceTest on Android.
'use strict';
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');
const h = require('./zoom-regression').harness(), c = h.c;
const lib = path.resolve(__dirname, '../../../apps/app/src/main/assets/mcp/viewhost/lib');
c.VH_CONFIG = {sessionId:'popup', generation:'g'};
c.engines = {myEngine: () => ({id:12})};
c.android.os = {Process:{myPid: () => 9}, Build:{VERSION:{SDK_INT:36}}};
c.java.lang.Class = {forName: () => function() {}};
vm.runInContext(fs.readFileSync(path.join(lib, 'integration.js'), 'utf8'), c);
const token = {};
c.win.root.getWindowToken = () => token;
c.win.root.getRootView = () => c.win.root;
c.stackMode = false;
c.showTabs = true;
c.collapsed = false;
c.barMode = 'full';
c.sync = () => {};
c.attachWinListener = () => {};
function page(seq) {
    const item = h.item('same', 850, 1200, seq);
    item.background = true;
    item.v.isShown = () => c.currentItem() === item;
    item.a = {isDestroyed:()=>false, isFinishing:()=>false,
        getHostedDialogRoot:()=>item.popup};
    return item;
}
function menu() {
    return {
        live:true, token:{}, getWindowToken(){return this.token;},
        getClass:()=>({getName:()=> 'android.widget.PopupWindow$PopupDecorView',
            getSimpleName:()=> 'PopupDecorView'}),
        equals(other){return this===other;}, isAttachedToWindow(){return this.live;},
        isShown:()=>true, getWidth:()=>240, getHeight:()=>140
    };
}
const first=page(1), second=page(2), foreign=menu(), a=menu(), b=menu();
const windows=[a,b,foreign];
c.winGlobal=()=>({views:{size:()=>windows.length,get:i=>windows[i]},
    params:{get:()=>({token,type:1000})}});
c.cur=0;
first.popup=a;
second.popup=b;
assert.strictEqual(c.vhPopupOwner(a,{token}),first);
assert.strictEqual(c.vhPopupOwner(b,{token}),null);
assert.strictEqual(c.vhPopupOwner(foreign,{token}),null);
assert.strictEqual(c.vhInteractionItem(first).v,a); // no targets() prerequisite
const records=c.vhScan(), window=records.find(x=>x.kind==='window');
assert.equal(records.length,3);
assert.equal(window.ownerTargetId,c.vhOwnTargetId(first));
assert.equal(window.widthPx,240);
assert.strictEqual(c.vhTarget(window,true),first);
assert.throws(()=>c.vhTarget(window,false),e=>e.viewhostCode==='TARGET_UNSUPPORTED');
assert.equal(c.vhScan().length,3);
c.stackMode=true;
assert.strictEqual(c.vhPopupOwner(a,{token}),null);
c.stackMode=false;
c.cur=1;
assert.throws(()=>c.vhTarget(window,true),e=>e.viewhostCode==='TARGET_GONE');
assert.strictEqual(c.vhPopupOwner(a,{token}),null);
assert.strictEqual(c.vhPopupOwner(b,{token}),second);
assert.equal(c.vhScan().length,3);
c.cur=0;
a.token={};
assert.throws(()=>c.vhTarget(window,true),e=>e.viewhostCode==='TARGET_GONE');
a.live=false;
first.popup=null;
assert.strictEqual(c.vhInteractionItem(first),first);
assert.equal(c.vhScan().length,2);
console.log('PASS popup identity, shared tokens, launch behind, direct query, switch, release and stale window ID');
