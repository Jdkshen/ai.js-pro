'use strict';
const assert = require('node:assert/strict');
const events = [], results = [], ended = [];
let handle = 7, token = 0, closed = 0, tick;
globalThis.__autojsHost = text => {
    const r = JSON.parse(text);
    const reply = fields => JSON.stringify({ok: true, ...fields});
    if (r.op === 'floatingWindow') {
        switch (r.action) {
            case 'reload': ++handle;
            // fall through
            case 'show': return reply({overlayId: 'local-1', views: {logs: 42}});
            case 'rawView': return reply({value: {$obj: handle, $view: true,
                $class: 'com.stardust.autojs.core.console.GlobalConsoleView'}});
            case 'startLogFilter':
                assert.equal(r.viewId, 42);
                assert.equal(r.handle, handle);
                return reply({token: String(++token)});
            case 'pollEvents': return reply({events: events.splice(0)});
            case 'close': ++closed; return reply({});
        }
    }
    if (r.op === 'member') return reply({value: {kind: 'method'}});
    if (r.method === 'pollLogFilter') return reply({value: JSON.stringify({
        batch: '1', items: [{level: 'WARN'}, {level: 'DEBUG'}]
    })});
    if (r.method === 'applyLogFilter') results.push(r.args);
    if (r.method === 'endLogFilter') ended.push(r.args[0]);
    return reply({value: null});
};
require('../../main/assets/node24/prelude.js');
require('../../main/assets/node24/ui.js');
require('../../main/assets/node24/modules/floating_window.js');
const floating = require('floating_window');
const win = floating.createWindow({});
const xml = '<vertical><globalconsole id="logs"/></vertical>';
const warn = item => item.getLevel() === 'WARN';
const ready = () => events.push({type: 'console_filter_ready', handle, token: String(token)});
const original = globalThis.setInterval;
globalThis.setInterval = function (fn) { tick = fn; return {unref() {}}; };
try {
    win.setViewFromXml(xml);
    win.view.binding.logs.setLogFilter(warn);
    win.show();
    assert.equal(win.view.binding.logs.getLogFilter(), warn);
    ready();
    tick();
    assert.deepEqual(results, [['1', '1', '10']]);
    ready();
    win.reload(xml);
    ready();
    tick();
    assert.deepEqual(results, [['1', '1', '10'], ['2', '1', '10']]);
    win.view.binding.logs.setLogFilter(null);
    assert.equal(win.view.binding.logs.getLogFilter(), null);
    win.view.binding.logs.setLogFilter(warn);
} finally {
    win.close();
    globalThis.setInterval = original;
}
assert.equal(closed, 1);
assert.deepEqual(ended, ['1', '2', '3']);
console.log('PASS Node floating console predicate, reload, stale events, reset and close');
