'use strict';
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const assets = path.resolve(__dirname, '../apps/app/src/main/assets/editor/ace');
const source = fs.readFileSync(path.join(assets, 'editorShortcut.js'), 'utf8');

function posOf(text, offset) {
    const before = text.slice(0, offset).split('\n');
    return {row: before.length - 1, column: before[before.length - 1].length};
}
function offsetOf(text, row, column) {
    const lines = text.split('\n');
    let value = 0;
    for (let r = 0; r < row; r++) value += lines[r].length + 1;
    return value + column;
}
// Minimal Ace-like editor: insert() replaces the selection and leaves the
// cursor after the inserted text; undo/redo are grouped exactly like one Ace
// command per shortcut click. insertCalls records every editor.insert argument.
function makeEditor(initial) {
    let text = initial;
    let selection = {start: 0, end: 0};
    const undoStack = [], redoStack = [], insertCalls = [];
    const snapshot = () => ({text, start: selection.start, end: selection.end});
    const restore = snap => { text = snap.text; selection = {start: snap.start, end: snap.end}; };
    const editor = {
        getValue: () => text,
        getSelectionRange: () => ({start: posOf(text, selection.start), end: posOf(text, selection.end)}),
        getCursorPosition: () => posOf(text, selection.start),
        insert(value) {
            insertCalls.push(value);
            undoStack.push(snapshot());
            redoStack.length = 0;
            const lo = Math.min(selection.start, selection.end);
            const hi = Math.max(selection.start, selection.end);
            text = text.slice(0, lo) + value + text.slice(hi);
            selection = {start: lo + value.length, end: lo + value.length};
        },
        undo() {
            if (!undoStack.length) return;
            redoStack.push(snapshot());
            restore(undoStack.pop());
        },
        redo() {
            if (!redoStack.length) return;
            undoStack.push(snapshot());
            restore(redoStack.pop());
        },
        session: {doc: {getLine(row) { return text.split(String.fromCharCode(10))[row] || ""; }}}
    };
    const sandbox = {window: null};
    sandbox.window = sandbox;
    vm.runInNewContext(source, sandbox, {filename: "editorShortcut.js"});
    const api = sandbox.installEditorShortcut(editor);
    return {
        insert: symbol => api.insertShortcut(symbol),
        value: () => text,
        selection: () => ({...selection}),
        cursor: () => posOf(text, selection.start),
        selectOffsets(start, end) { selection = {start, end}; },
        selectPositions(sr, sc, er, ec) { selection = {start: offsetOf(text, sr, sc), end: offsetOf(text, er, ec)}; },
        moveTo(row, column) { const o = offsetOf(text, row, column); selection = {start: o, end: o}; },
        undo: editor.undo, redo: editor.redo,
        insertCalls
    };
}

const singleCases = [
  ['URL 末尾补斜杠：https:/ → https://', 'https:/', 7, null, 'https://', 8],
  ['行首空位：▏/ → //', '/', 0, null, '//', 1],
  ['光标在已有 / 后：/▏ → //', '/', 1, null, '//', 2],
  ['已有 / 后（a/b 光标在 / 后）', 'a/b', 2, null, 'a//b', 3],
  ['已有 / 前（a/b 光标在 / 前）', 'a/b', 1, null, 'a//b', 2],
  ['已有 * 前（a*b）', 'a*b', 1, null, 'a/*b', 2],
  ['两侧同时命中（a/*b 光标在 / 后 * 前）', 'a/*b', 2, null, 'a//*b', 3],
  ['选词替换且紧邻 /：var x = a /[b];', 'var x = a /b;', null, [11, 12], 'var x = a //;', 12],
  ['选区含前后空格只替换选区', 'var x = a / b ;', null, [11, 14], 'var x = a //;', 12],
  ['普通文本中间插入', 'xy', 1, null, 'x/y', 2],
  ['普通文本末尾插入', 'x', 1, null, 'x/', 2],
  ['路径 /sdcard/foo/ 末尾', '/sdcard/foo/', 12, null, '/sdcard/foo//', 13],
  ['file:///sdcard/ 末尾', 'file:///sdcard/', 15, null, 'file:///sdcard//', 16],
  ['已有行注释内插入', '// keep me', 3, null, '// /keep me', 4],
  ['块注释内插入', '/* a */', 3, null, '/* /a */', 4],
  ['空文本插入', '', 0, null, '/', 1],
  ['跨行选区只替换选区', 'var a = 1;\nvar b = 2;\nvar c = 3;', null, [5, 16], 'var a/ = 2;\nvar c = 3;', 6],
  ['选区替换为单个斜杠（a/b 选 b）', 'a/b', null, [2, 3], 'a//', 3],
  ['非斜杠符号不受影响（*）', 'a/b', 2, null, 'a/*b', 3, '*'],
  ['TAB 多字符仍一次插入', 'x', 1, null, 'x    ', 5, '    '],
];

let passed = 0, failed = 0;
function check(name, fn) {
    try { fn(); passed++; console.log("PASS " + name); }
    catch (error) { failed++; console.log("FAIL " + name + "\n  " + String(error.message).split("\n").join("\n  ")); }
}

for (const [name, initial, cursorOffset, selectionOffsets, expected, expectedCursor, symbol = "/"] of singleCases) {
    check(name, () => {
        const editor = makeEditor(initial);
        if (selectionOffsets) editor.selectOffsets(selectionOffsets[0], selectionOffsets[1]);
        else editor.moveTo(...Object.values(posOf(initial, cursorOffset)));
        editor.insert(symbol);
        assert.equal(editor.value(), expected, "结果文本");
        assert.equal(editor.selection().start, expectedCursor, "光标位置");
        assert.equal(editor.selection().end, expectedCursor, "无残留选区");
        assert.deepEqual(editor.insertCalls, [symbol], "一次点击只调用一次 insert 且只插入该符号");
        assert.equal(editor.value(), initial.slice(0, selectionOffsets ? Math.min(...selectionOffsets) : cursorOffset) + symbol + initial.slice(selectionOffsets ? Math.max(...selectionOffsets) : cursorOffset), "不改变选区外任何字符（含空格）");
        editor.undo();
        assert.equal(editor.value(), initial, "单次撤销恢复原文");
        editor.redo();
        assert.equal(editor.value(), expected, "重做结果一致");
        assert.deepEqual(editor.cursor(), posOf(expected, expectedCursor), "重做后光标一致");
    });
}

check("空行从零连按两次得到 //，每次只写一个 /", () => {
    const initial = 'var a = 1;\n\nvar b = 2;';
    const editor = makeEditor(initial);
    editor.moveTo(1, 0);
    editor.insert('/');
    assert.equal(editor.value(), 'var a = 1;\n/\nvar b = 2;');
    assert.deepEqual(editor.cursor(), {row: 1, column: 1});
    editor.insert('/');
    assert.equal(editor.value(), 'var a = 1;\n//\nvar b = 2;');
    assert.deepEqual(editor.cursor(), {row: 1, column: 2});
    assert.deepEqual(editor.insertCalls, ['/', '/']);
    editor.undo();
    assert.equal(editor.value(), 'var a = 1;\n/\nvar b = 2;', '撤销第二次恢复第一次结果');
    editor.undo();
    assert.equal(editor.value(), initial, "撤销两次恢复原文");
    editor.redo(); editor.redo();
    assert.equal(editor.value(), 'var a = 1;\n//\nvar b = 2;');
});

check("缩进行连按两次得到缩进后 //", () => {
    const editor = makeEditor('    code');
    editor.moveTo(0, 4);
    editor.insert('/');
    assert.equal(editor.value(), '    /code');
    editor.insert('/');
    assert.equal(editor.value(), '    //code');
    assert.deepEqual(editor.insertCalls, ['/', '/']);
    assert.deepEqual(editor.cursor(), {row: 0, column: 6});
});

check("连续快速点击 5 次按真实次数写入", () => {
    const editor = makeEditor('https:/');
    editor.moveTo(0, 7);
    for (let i = 0; i < 5; i++) editor.insert('/');
    assert.equal(editor.value(), 'https:/' + '/'.repeat(5));
    assert.equal(editor.insertCalls.length, 5);
    assert.deepEqual(editor.insertCalls, ['/', '/', '/', '/', '/']);
    assert.deepEqual(editor.cursor(), {row: 0, column: 12});
    for (let i = 0; i < 5; i++) editor.undo();
    assert.equal(editor.value(), 'https:/');
    for (let i = 0; i < 5; i++) editor.redo();
    assert.equal(editor.value(), 'https:/' + '/'.repeat(5));
});

check("多标签会话不串文件", () => {
    const a = makeEditor('a');
    const b = makeEditor('b/');
    a.moveTo(0, 1);
    b.moveTo(0, 2);
    a.insert('/');
    b.insert('/');
    assert.equal(a.value(), 'a/');
    assert.equal(b.value(), 'b//');
    assert.deepEqual(a.insertCalls, ['/']);
    assert.deepEqual(b.insertCalls, ['/']);
});

check("已有 // 与 /* */ 内插入保持直接字符", () => {
    const line = makeEditor('// keep me');
    line.moveTo(0, 3);
    line.insert('/');
    assert.equal(line.value(), '// /keep me');
   const block = makeEditor('/* a */');
    block.moveTo(0, 3);
   block.insert('/');
   assert.equal(block.value(), '/* /a */');
});

check("空选区与非空选区都只插一个字符且光标在字符后", () => {
    const editor = makeEditor('x');
    editor.moveTo(0, 1);
    editor.insert('/');
    assert.deepEqual(editor.cursor(), {row: 0, column: 2});
    assert.deepEqual(editor.selection(), {start: 2, end: 2});
});

if (failed) { console.error(failed + " failed, " + passed + " passed"); process.exit(1); }
console.log('All ' + passed + ' shortcut insertion cases passed.');
