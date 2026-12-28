// Exercise shipped JS forwarding paths without a device, clipboard or dialog service.
'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const root = path.resolve(__dirname, '../../modules/engine/src/main');
const read = filename => fs.readFileSync(path.join(root, filename), 'utf8').replace(/\r\n/g, '\n');
const legacy = name => read('assets/modules/__' + name + '__.js');
const cpp = read('cpp/quickjs_jni.cpp');
const javaSelector = read('java/com/stardust/autojs/core/accessibility/UiSelector.java');
const methods = [...javaSelector.matchAll(/public boolean (\w+)\(/g)].map(m => m[1]);
const checked = [];

function section(source, start, end) {
    const pos = source.indexOf(start);
    const stop = source.indexOf(end, pos + start.length);
    assert(pos >= 0 && stop > pos, 'Missing production section ' + start);
    return source.slice(pos, stop);
}

for (const engine of ['rhino','quickjs']) {
    const rhino = engine === 'rhino';
    const pass = name => checked.push([engine, 'global', name]);
    const calls = [];
    let accepted = true, available = 2;
    function recorder(receiver, name, value) {
        return function (...args) {
            assert.equal(this, receiver);
            calls.push([name, ...args]);
            return value();
        };
    }
    const scrolls = ['scrollForward','scrollBackward','scrollLeft','scrollRight','scrollUp','scrollDown','scrollTo'];
    const nodes = [0, 1].map(index => {
        const node = {};
        for (const name of scrolls) {
            node[name] = recorder(node, 'node' + index + '.' + name, () => accepted);
        }
        return node;
    });
    const selector = {};
    for (const name of methods) selector[name] = recorder(selector, name, () => accepted);
    selector.scrollable = recorder(selector, 'scrollable', () => selector);
    selector.enabled = recorder(selector, 'enabled', () => selector);
    selector.findOnce = function (index) {
        assert.equal(this, selector);
        calls.push(['findOnce', index]);
        return index < available ? nodes[index] : null;
    };
    const runtime = {selector: () => selector, automator: {}};
    const context = vm.createContext({module: {}, java: {lang: {Object}}, runtime});
    const run = source => vm.runInContext(source, context, {timeout: 1000});
    run('var global=this;');
    if (rhino) {
        const init = read('assets/init.js');
        assert.match(init, /'automator'.*'selector'/);
        run(section(init, 'global.__asGlobal__ =', 'global.__exitIfError__ ='));
        const automator = runtime.automator;
        for (const name of ['press','gesture','gestureAsync','swipe','scrollMaxForward',
                            'scrollMaxBackward','scrollBackward','scrollForward']) {
            automator[name] = recorder(automator, name, () => accepted);
        }
        run(legacy('automator'));
        run('global.automator=module.exports(runtime,global);');
        // Java bean-style names can enumerate even though they have no getter.
        selector.progress = undefined;
        selector.selection = undefined;
        run(legacy('selector'));
        run('global.selector=module.exports(runtime,global);');
    } else {
        context.selector = runtime.selector;
        context.dialogs = {};
        context.dialogs.select = recorder(context.dialogs, 'dialogs.select', () => 1);
        run(section(cpp, "['find', 'findOnce', 'findOne', 'untilFind'", '// findAndReturnList(node'));
        run(section(cpp, "['alert', 'confirm', 'prompt', 'select'", 'global.random ='));
        run(section(cpp, 'global.automator = Object.freeze(', '// context 模块'));
    }
    function exercise(name, args, expected, result=accepted, owner=context) {
        calls.length = 0;
        assert.equal(owner[name](...args), result, engine + '.' + name);
        assert.deepEqual(calls, expected, engine + '.' + name);
    }
    const actions = {
        accessibilityFocus:[], clearAccessibilityFocus:[], clearFocus:[], collapse:[],
        contextClick:[], copy:[], cut:[], dismiss:[], expand:[], focus:[], paste:[],
        setProgress:[0.25], setSelection:[2,7], show:[]
    };
    if (rhino) Object.assign(actions, {clickCenter:[], select:[]});
    for (const [name, args] of Object.entries(actions)) {
        for (accepted of [false, true]) exercise(name, args, [[name,...args]]);
        pass(name);
    }
    if (rhino) {
        for (const [alias, name] of [['progress','setProgress'],['selection','setSelection']]) {
            assert.equal(context[alias], context[name]);
            const args = actions[name];
            for (accepted of [false, true]) exercise(alias, args, [[name,...args]]);
            pass(alias);
        }
    }
    if (!rhino) {
        const args = ['Choice97', ['A','B']];
        exercise('select', args, [['dialogs.select',...args]], 1);
        pass('select');
    }
    for (const name of scrolls) {
        const vertical = name === 'scrollDown' || name === 'scrollUp';
        if (rhino && vertical) {
            // __automator__ installs these before __selector__, preserving the max-area policy.
            const direction = name === 'scrollDown' ? 'Forward' : 'Backward';
            for (accepted of [false, true]) {
                exercise(name, [], [['scrollMax' + direction]]);
                exercise(name, [1], [['scroll' + direction,1]]);
            }
        } else {
            const args = name === 'scrollTo' ? [3,5] : [];
            const trace = index => [['scrollable',true],['enabled',true],['findOnce',index]];
            for (accepted of [false, true]) {
                const expected = [...trace(0), ['node0.'+name,...args]];
                exercise(name, args, expected);
                if (vertical) exercise(name, args, expected, accepted, context.automator);
                if (!args.length) exercise(name, [1], [...trace(1),['node1.'+name]]);
            }
            available = 0;
            exercise(name, args, trace(0), false);
            available = 2;
            if (!args.length) {
                for (const index of [-1, 1.5, '1', Infinity, 2147483647]) {
                    calls.length = 0;
                    assert.throws(() => context[name](index), /scroll index/);
                    assert.deepEqual(calls, []);
                }
            }
        }
        pass(name);
    }
}
console.log(JSON.stringify(checked));
