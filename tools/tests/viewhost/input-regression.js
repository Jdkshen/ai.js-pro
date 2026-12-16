'use strict';
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const lib = path.resolve(__dirname, '../../../apps/app/src/main/assets/mcp/viewhost/lib');
const host = fs.readFileSync(path.join(lib, 'host.js'), 'utf8');
const integrated = fs.readFileSync(path.join(lib, 'integration.js'), 'utf8');

function setup() {
    const actions = [];
    const ctx = vm.createContext({
        actions, barMode: 'full', closed: false, shuttingDown: false,
        collapsed: false, stackMode: false, currentItem: () => ctx.current,
        android: {view:{View:{OnFocusChangeListener: function (callbacks) { return callbacks; }}}},
        logVerbose() {}, logAlways() {},
        win: {requestFocus: () => actions.push('focus'), disableFocus: () => actions.push('release')}
    });
    vm.runInContext(host.slice(host.indexOf('var focusMode ='),host.indexOf('var setW =')),ctx);
    vm.runInContext(integrated.slice(integrated.indexOf('var vhNodeEditor ='),
        integrated.indexOf('function vhForgetSurface(')),ctx);
    const page = () => ({
        hosted:true, dialogLayer:{}, v: {isShown: () => true},
        wrap: {
            isShown: () => true,
            observeInput(layer, relay) {this.layer=layer;this.relay=relay;},
            releaseInput() {this.layer=this.relay=null;}
        },
        surface: {setEditorListener(listener) {this.listener=listener;}}
    });
    return {c:ctx, actions, page};
}

function focus(page, active) {page.wrap.relay.onFocusChange(page.wrap,active);}
function nodeFocus(page, active) {page.surface.listener.onFocusChange(page.v,active);}

function test(name,fn) {fn(); console.log('PASS '+name);}
test('Rhino outside dismissal respects both flags independent of key order',()=>{
    const context = vm.createContext({
        module:{}, threads:{currentThread(){}}, ui:{run:fn=>fn()}
    });
    const source = fs.readFileSync(path.resolve(__dirname,
        '../../../modules/engine/src/main/assets/modules/__dialogs__.js'), 'utf8');
    vm.runInContext(source,context);
    const dialogs = context.module.exports({dialogs:{newBuilder:()=>({
        cancelable(v) {this.canCancel=v; this.outside=v;},
        canceledOnTouchOutside(v) {this.outside=v;},
        buildDialog() {return [this.canCancel,this.outside];}
    })}},{});
    assert.deepEqual(dialogs.build({canceledOnTouchOutside:false,cancelable:true}),[true,false]);
    assert.deepEqual(dialogs.build({cancelable:false,canceledOnTouchOutside:true}),[false,false]);
    assert.deepEqual(dialogs.build({cancelable:true}),[true,true]);
});
test('observation is scoped to one wrapper and never alters script listeners or tags',()=>{
    const {c,page}=setup(), a=c.current=page();
    const business=()=>true;
    a.v.listener=business;
    a.v.setOnTouchListener=l=>{a.v.listener=l;};
    a.v.setTag=()=>assert.fail('business tag changed');
    c.watchFocus(a);
    const relay=a.wrap.relay;
    c.watchFocus(a);
    assert.equal(a.wrap.relay,relay);
    assert.equal(a.wrap.layer,a.dialogLayer);
    c.unwatchFocus(a);
    assert.equal(a.wrap.relay,null);
    assert.equal(a.v.listener,business);
    assert.doesNotMatch(host,/\bwatchTouch\b|TOUCH_KEY/);
});
test('folded, hidden, stale and shutting down pages do not claim focus',()=>{
    const {c,page,actions}=setup(), a=page();
    c.watchFocus(a);
    focus(a,true);
    c.current=a;
    c.collapsed=true;focus(a,true);c.collapsed=false;
    c.barMode='dot';focus(a,true);c.barMode='full';
    a.wrap.isShown=()=>false;focus(a,true);a.wrap.isShown=()=>true;
    c.shuttingDown=true;focus(a,true);c.shuttingDown=false;
    const relay=a.wrap.relay;
    c.unwatchFocus(a);c.watchFocus(a);
    relay.onFocusChange(a.wrap,true);
    assert.deepEqual(actions,[]);
    focus(a,true);
    c.unwatchFocus(a);
    assert.deepEqual(actions,['focus','release']);
});
test('an old local editor cannot release a newer tab',()=>{
    const {c,page,actions}=setup(), a=page(),b=page();
    c.watchFocus(a);c.watchFocus(b);
    c.current=a;focus(a,true);
    c.current=b;focus(b,true);
    focus(a,false);
    c.unwatchFocus(a);
    assert.deepEqual(actions,['focus']);
    focus(b,false);
    assert.deepEqual(actions,['focus','release']);
});
test('switching Node and local pages ignores delayed releases in both directions',()=>{
    const {c,page,actions}=setup(), a=page(),b=page();
    c.watchFocus(a);c.vhWatchNodeEditor(b);
    c.current=a;focus(a,true);
    c.current=b;nodeFocus(b,true);focus(a,false);
    c.current=a;focus(a,true);nodeFocus(b,false);
    assert.deepEqual(actions,['focus']);
    c.unwatchFocus(a);
    assert.deepEqual(actions,['focus','release']);
});
