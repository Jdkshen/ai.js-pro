'use strict';
const assert = require('assert'), path = require('path'), cp = require('child_process');
const prelude = path.resolve(__dirname, '../../main/assets/node24/prelude.js');
const filename = path.resolve(__dirname, 'node24-入口脚本.js');

// Run the real prelude in an isolated process with Node24's createRequire and vm bootstrap.
function child() {
    const fs = require('node:fs'), vm = require('node:vm'), path = require('node:path');
    const [, prelude, filename, mode] = process.argv;
    const body = fs.readFileSync(0, 'utf8');
    globalThis.require = require('node:module').createRequire(filename);
    globalThis.__filename = globalThis.__ajsScriptFile = filename;
    globalThis.__dirname = globalThis.__ajsProjectDir = path.dirname(filename);
    globalThis.__autojsHost = request => {
        const message = JSON.parse(request);
        if (message.action === 'scriptError') fs.writeSync(1, request + '\n');
        return JSON.stringify({ ok: true, value: true });
    };
    const script = fs.readFileSync(prelude, 'utf8') +
        '\n;globalThis.__ajsRunMain(\n' + JSON.stringify(body) + ',\nrequire,__filename,__dirname);';
    try {
        vm.runInThisContext(script, { filename, importModuleDynamically: vm.constants.USE_MAIN_CONTEXT_DEFAULT_LOADER });
        if (!globalThis.__ajsMainModule.loaded) throw Error('entry did not finish');
    } catch (error) {
        if (mode !== 'native') throw error;
        // Native TryCatch returns only String(exception), without delivering a Node monitor event.
        fs.writeSync(2, String(error));
        process.exitCode = 1;
    }
}
function probe(body, mode = '') {
    const result = cp.spawnSync(process.execPath, ['-e', '(' + child.toString() + ')()', prelude, filename, mode],
        { input: body, encoding: 'utf8', timeout: 5000 });
    if (result.error) throw result.error;
    return result;
}
for (const [body, expected, mode] of [
    ['const broken = ;', /SyntaxError/, 'native'],
    ['/*' + 'x'.repeat(20000) + '*/const broken = ;', /SyntaxError/, 'native'],
    ['require("./__node24_missing_dependency__");', /Cannot find module/, 'native'],
    ['throw Error("NODE_EXPECTED_SYNC_ERROR");', /NODE_EXPECTED_SYNC_ERROR/, 'native'],
    ['process.on("uncaughtException",()=>{});throw Error("同步异常");', /同步异常/, 'native'],
    ['throw Error("NODE_EXPECTED_RETHROW");', /NODE_EXPECTED_RETHROW/],
    ['setTimeout(function(){throw Error("NODE_EXPECTED_TIMER_ERROR");},1);', /NODE_EXPECTED_TIMER_ERROR/],
    ['Promise.reject(Error("NODE_EXPECTED_REJECTION_ERROR"));', /NODE_EXPECTED_REJECTION_ERROR/]
]) {
    const result = probe('"use strict";\n' + body, mode);
    assert.equal(result.status, 1, result.stderr);
    // JSON.parse also rejects duplicate scriptError reports for the same throw.
    const report = JSON.parse(result.stdout.trim());
    assert.equal(report.kind, 'lifecycle');
    assert.equal(report.action, 'scriptError');
    assert(report.args.detail.length <= 16384);
    assert.match(report.args.detail, expected);
    assert(report.args.detail.includes(filename + ':2:') || report.args.detail.includes(filename + ':2\n'), report.args.detail);
    assert.match(result.stderr, expected, 'do not suppress native diagnostics');
}
for (const body of [
    'process.on("uncaughtException",function(){});setTimeout(function(){throw Error("handled");},1);',
    'process.setUncaughtExceptionCaptureCallback(function(){});setImmediate(()=>{throw Error("handled");});',
    'process.on("unhandledRejection",function(){});Promise.reject(Error("handled"));',
    'try { require("./__node24_missing_dependency__"); } catch (error) {}',
    '\uFEFF"nodejs";\r\n/*' + '中文大脚本'.repeat(100000) + '*/\r\n' +
        'if ("中文" !== "\\u4E2D\\u6587") throw Error("bad encoding");',
    'const a=require("node:assert");a.strictEqual(module.exports,this);a.strictEqual(exports,this);' +
        'a.equal(module.loaded,false);a.equal(module.filename,__filename);' +
        'a.equal(require("node:path").dirname(__filename),__dirname);a.ok(require.cache);' +
        'a.ok(require.resolve("./node24-error-monitor-contract.js"));module.exports=42;' +
        'const helper=require("./fixtures/node24-plugin-helper.js");' +
        'import("./fixtures/node24-plugin-helper.js").then(p=>a.strictEqual(p.default,helper));return;throw Error("after return");'
]) {
    const result = probe(body);
    assert.equal(result.status, 0, result.stderr);
    assert.equal(result.stdout, '', 'recovered errors and successful scripts must remain quiet');
}
const normal = probe('process.exit(7);');
assert.equal(normal.status, 7);
assert.equal(normal.stdout, '', 'explicit exits must not be reported as script errors');
console.log('PASS Node error monitor: entry syntax/require/throw, async stacks, recovery, CommonJS/import and exits');
