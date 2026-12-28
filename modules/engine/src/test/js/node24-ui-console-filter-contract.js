'use strict';
const assert = require('node:assert/strict');
const events = [], results = [], ended = [];
let next = 0, active = null, polls = 0;
globalThis.__autojsHost = text => {
    const r = JSON.parse(text);
    if (r.op === 'pollEvents') return JSON.stringify({ok: true, events: events.splice(0)});
    let value = null;
    if (r.op === 'newRef') value = {$obj: 7, $class: r.cls, $view: true};
    if (r.op === 'member') value = {kind: /LogFilter$/.test(r.name) ? 'method' : 'unknown'};
    if (r.method === 'startLogFilter') {
        assert.deepEqual(r.args, [{$obj: 7}, 7]);
        value = active = String(++next);
    } else if (r.method === 'pollLogFilter') {
        ++polls;
        assert.equal(r.args[0], active);
        value = JSON.stringify({batch: 'batch' + polls, items: [
            {level: 'INFO', content: 'first', time: 12},
            {level: 'WARN', content: 'second', time: 13}
        ]});
    } else if (r.method === 'applyLogFilter') {
        results.push(r.args);
        value = true;
    } else if (r.method === 'endLogFilter') {
        ended.push(r.args[0]);
    }
    return JSON.stringify({ok: true, value});
};
require('../../main/assets/node24/prelude.js');
let ui;
globalThis.__ajsRegisterModule = (name, factory) => { ui = factory({}); };
require('../../main/assets/node24/ui.js');
const View = $java.findClass('com.stardust.autojs.core.console.FileConsoleView');
const first = new View(null), sameHandle = new View(null);
const ready = token => events.push({type: 'console_filter_ready', handle: 7, token});
const warn = item => item.level === 'WARN' && item.getContent() === 'second' && item.getTime() === 13;
first.setLogFilter(warn);
assert.equal(sameHandle.getLogFilter(), warn);
ui.__viewProtocolPoll();
assert.equal(polls, 0, 'idle consoles must not call Java for batches');
ready(active);
ui.__viewProtocolPoll();
assert.deepEqual(results.pop(), ['1', 'batch1', '01']);
ready(active);
sameHandle.setLogFilter(item => item.getLevel() === 'INFO');
ready(active);
ui.__viewProtocolPoll();
assert.deepEqual(results.pop(), ['2', 'batch2', '10']);
assert.equal(polls, 2, 'previous token ignored');
const errors = [], original = console.error;
try {
    console.error = (...args) => errors.push(args);
    first.setLogFilter(() => { throw Error('broken predicate'); });
    ready(active);
    ui.__viewProtocolPoll();
} finally {
    console.error = original;
}
assert.equal(errors.length, 1);
assert.deepEqual(results.pop(), ['3', 'batch3', '!']);
ready(active);
first.setLogFilter(null);
assert.equal(first.getLogFilter(), null);
ui.__viewProtocolPoll();
assert.equal(polls, 3);
assert.throws(() => first.setLogFilter('invalid'), TypeError);
first.setLogFilter(warn);
ui.close();
assert.deepEqual(ended, ['3', '4']);
console.log('PASS Node console filter callbacks, retargeting, pause, reset and cleanup');
