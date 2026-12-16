'use strict';
const assert = require('node:assert/strict');
const { test } = require('node:test');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

// 复用现有两套 Android 模拟环境，截在各自用例运行器之前。
function fixtures(file, marker, names) {
    const filename = path.join(__dirname, file);
    const src = fs.readFileSync(filename, 'utf8');
    const end = src.indexOf(marker);
    assert.ok(end > 0, 'missing fixture marker in ' + file);
    return vm.compileFunction(src.slice(0, end) + '\nreturn {' + names + '};',
        ['require', '__dirname'], { filename })(require, __dirname);
}
const { createEnv, Group } = fixtures('batch2.test.cjs', 'const tests = [];', 'createEnv, Group');
const { wiredSnapEnv } = fixtures('batch3.test.cjs', "test('T09/C16: snap default", 'wiredSnapEnv');

test('同一棵树只读取一次同类名称，不缓存文字、焦点或跨树的类引用', () => {
    const { c } = createEnv(false);
    let reads = 0;
    const type = { getSimpleName() { reads++; return 'Label'; } };
    const label = value => {
        const v = new c.android.widget.TextView();
        v.getClass = () => type;
        v.getText = () => value;
        return v;
    };
    const a = label('a'), b = label('b'), c2 = label('c');
    c2.getClass = () => ({ getSimpleName: () => 'OtherLabel' });
    const tree = new Group('Root', [a, new Group('Inner', [b, c2])]);
    const read = () => {
        const nodes = [];
        assert.equal(c.walk(tree, 0, 0, 0, nodes, true, 10, false), false);
        return nodes.filter(n => n.text).map(n => [n.cls, n.text, n.focus]);
    };
    assert.deepEqual(read(), [['Label', 'a', false], ['Label', 'b', false], ['OtherLabel', 'c', false]]);
    assert.equal(reads, 1);
    b.getText = () => 'updated';
    b.focused = true;
    assert.deepEqual(read()[1], ['Label', 'updated', true]);
    assert.equal(reads, 2);
});

function popup(name = 'DecorView', child = 'Panel') {
    const decor = new Group(name), v = new Group(child), cv = new Group('Content', [v]);
    const p = { type: 2038, x: 23, y: 14, alpha: 0.8, flags: 0, gravity: 0, width: 320, height: 240 };
    return Object.assign(decor, { cv, v, p });
}
function manual(...windows) {
    const env = createEnv(false), c = env.c;
    c.autoWin = false;
    c.reg = [];
    c.winTable = () => ({
        views: { get: i => windows[i], size: () => windows.length },
        params: { get: i => windows[i].p }
    });
    c.isActivityDecor = v => !!v.activity;
    c.attachWinListener = () => {};
    c.applyWinParams = () => true;
    c.contentOf = d => d.ready === false ? null : { v: d.v, cv: d.cv };
    c.syncWindows(); // 让自动扫描先缓存同一份窗口表的指纹。
    assert.equal(c.reg.length, 0);
    return { ...env, windows, host: args => c.exec({ op: 'hostWindow', ...args }) };
}

test('autoWin=false 手动登记仅一个弹窗，重排后按 decor 复用，撤销时原位还原', () => {
    const other = popup(), target = popup('PopupDecorView');
    const { c, windows, host } = manual(other, target);
    const original = { ...target.p };
    const result = host({ cls: 'Popup' });
    assert.equal(result.err, null);
    assert.equal(result.data.reused, false);
    assert.equal(c.autoWin, false);
    assert.equal(c.reg.length, 1);
    assert.equal(c.reg[0].decor, target);
    assert.ok(c.verifyItemMounted(c.reg[0]));
    assert.equal(target.p.alpha, 0);
    assert.equal(other.p.alpha, 0.8);
    assert.equal(other.v.parent, other.cv);
    windows.reverse();
    assert.equal(host({ index: 0 }).data.reused, true);
    assert.equal(c.reg.length, 1);
    assert.equal(c.doUnhost(c.reg[0]).ok, true);
    assert.deepEqual(target.p, original);
    assert.equal(target.v.parent, target.cv);
});

test('hostWindow 拒绝 Activity、控制台、无效下标、非法 wait 和 Compose，预检失败不隐藏', () => {
    const act = popup(), consoleWin = popup('Console'), compose = popup('DecorView', 'ComposeView');
    act.activity = true;
    const { c, host } = manual(act, consoleWin, compose);
    for (const args of [{ index: 0 }, { index: 1 }, { index: 1.5 }, { index: 2, wait: true }, { index: 2, wait: 121 }]) {
        assert.ok(host(args).err);
    }
    assert.equal(c.reg.length, 0);
    assert.match(host({ index: 2 }).err, /Compose/);
    assert.equal(compose.p.alpha, 0.8);
    assert.equal(compose.v.parent, compose.cv);
    assert.ok(host({ index: 2, force: true }).data.mounted);
});

test('hostWindow 等待内容就绪和请求过期，窗口被替换时不误搬新窗口', () => {
    const d = popup();
    const e = manual(d);
    const start = e.now();
    e.c.contentOf = () => e.now() >= start + 50 ? d : null;
    assert.equal(e.host({ index: 0, wait: 0.2 }).err, null);
    assert.ok(e.now() >= start + 50);
    const empty = manual();
    const until = empty.now() + 35;
    assert.match(empty.host({ cls: 'DecorView', wait: 1, deadlineMono: until }).err, /过期/);
    assert.equal(empty.now(), until);
    const a = popup(), b = popup(), drift = manual(a);
    drift.c.contentOf = () => { drift.windows[0] = b; return null; };
    assert.match(drift.host({ index: 0, wait: 1 }).err, /关闭/);
    assert.equal(b.p.alpha, 0.8);
    assert.equal(drift.c.reg.length, 0);
});

test('手动隐藏失败后保持原内容与窗口参数', () => {
    const d = popup(), { c, host } = manual(d);
    const original = { ...d.p };
    let attempts = 0;
    c.applyWinParams = () => ++attempts > 1;
    assert.ok(host({ index: 0 }).err);
    assert.equal(d.v.parent, d.cv);
    assert.deepEqual(d.p, original);
    assert.equal(c.reg[0].hiddenBySelf, false);
});

test('布局重建中的临时脱离不能触发孤儿清理，重建失败后恢复正常检查', () => {
    const d = popup(), { c, host } = manual(d);
    assert.equal(host({ index: 0 }).err, null);
    const area = c.win.hostArea;
    const remove = area.removeAllViews.bind(area);
    let during;
    area.removeAllViews = () => {
        remove();
        during = [c.layoutBusy, c.verifyItemMounted(c.reg[0]), c.isWinOwned(d)];
        throw new Error('injected layout fault');
    };
    c.lastSig = '';
    assert.equal(c.layout(), false);
    assert.deepEqual(during, [true, false, true]);
    assert.equal(c.layoutBusy, false);
    assert.equal(c.isWinOwned(d), false);
    area.removeAllViews = remove;
    assert.equal(c.layout(), true);
    assert.ok(c.verifyItemMounted(c.reg[0]));
});

test('布局瞬态复核超时不清掉 hosted，不二次搬运，恢复后允许复用', () => {
    const d = popup(), { c, host, ui, now } = manual(d);
    assert.equal(host({ index: 0 }).err, null);
    const item = c.reg[0], wrap = item.wrap;
    ui.auto = false;
    c.layoutBusy = true;
    c.win.hostArea.removeView(wrap);
    assert.ok(host({ index: 0, deadlineMono: now() + 50 }).err);
    assert.equal(item.hosted, true);
    assert.equal(item.wrap, wrap);
    c.win.hostArea.addView(wrap);
    c.layoutBusy = false;
    ui.auto = true;
    assert.equal(host({ index: 0 }).data.reused, true);
});

test('snap 继承 poll 的忙期，压缩后超时不覆盖目标文件', () => {
    const { svc, media } = wiredSnapEnv();
    const c = svc.c;
    const leases = [];
    c.renewLease = (...args) => leases.push(args);
    const path = '/out/before.jpg';
    assert.equal(c.exec({ op: 'snap', path }).err, null);
    assert.equal(leases.length, 0);
    const old = media.files.get(path);
    const compress = media.encodeBitmap;
    media.encodeBitmap = (...args) => { svc.advance(60); return compress(...args); };
    const result = c.exec({ op: 'snap', path, deadlineMono: svc.now() + 50 });
    assert.match(result.err, /过期/);
    assert.equal(media.files.get(path), old);
    assert.ok(!Array.from(media.files.keys()).some(f => f.includes('.tmp-')));
});

test('回图解码超时停止压缩、释放位图、仅清除临时原图', () => {
    for (const keep of [false, true]) {
        const { api, media } = wiredSnapEnv();
        const initialCount = media.files.size;
        const factory = api.c.android.graphics.BitmapFactory;
        const decode = factory.decodeFile;
        factory.decodeFile = (path, opts) => {
            const out = decode(path, opts);
            if (!opts.inJustDecodeBounds) api.advance(200);
            return out;
        };
        const r = api.c.handle('dev_snap', { maxWidth: 80, keep, timeoutMs: 150 });
        assert.equal(r.isError, true);
        assert.match(r.text, /预算/);
        assert.equal(r.image, undefined);
        assert.equal(media.ctl.live.size, 0);
        assert.equal(media.ctl.encodeLog.length, 1);
        assert.equal(media.files.size, initialCount + (keep ? 1 : 0));
    }
});

test('复用原图编码也受同一预算限制，显式 path 保留', () => {
    const { api, media } = wiredSnapEnv();
    const read = api.c.files.read;
    api.c.files.read = (...args) => { api.advance(200); return read(...args); };
    const r = api.c.handle('dev_vh', { op: 'snap', format: 'jpeg', path: '/out/a.jpg', timeoutMs: 150 });
    assert.equal(r.isError, true);
    assert.match(r.text, /预算/);
    assert.ok(media.files.has('/out/a.jpg'));
});
