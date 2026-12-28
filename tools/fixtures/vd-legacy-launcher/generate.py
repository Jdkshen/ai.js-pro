"""Generate one ordinary SDK plugin test per AI.js Pro engine."""
import argparse
import json
from pathlib import Path

VERIFY = r"""
function verify(plugin) {
    var info = plugin.probe();
    report.worker = info;
    function check(ok, message) {
        if (!ok) report.errors.push(message);
    }
    var screen = report.screen;
    check(info.hostDisplay === screen.displayId && info.pluginDisplay === screen.displayId, 'context');
    check(info.pages.length === 3, 'positive count');
    var tasks = {};
    report.closed = true;
    info.pages.forEach(function (p) {
        var name = p['case'];
        check(p.activityDisplay === screen.displayId, name + ' display');
        check(p.workerPid > 0 && info.hostPid > 0 && p.workerPid !== info.hostPid, name + ' pid');
        check(p.workerUid > 0 && info.hostUid > 0 && p.workerUid !== info.hostUid, name + ' uid');
        check(p.workerProcess === pkg + ':worker', name + ' process');
        check(p.task > 0 && p.isTaskRoot && !tasks[p.task], name + ' task');
        tasks[p.task] = true;
        check(p.width === screen.width && p.height === screen.height, name + ' size');
        report.closed = report.closed && !!p.closed;
    });
    check(report.closed, 'not all pages closed');
    var cases = ['otherPackage', 'otherActivity', 'extras', 'options', 'data', 'multiple'];
    cases.forEach(function (key) {
        check(String(info.rejected[key]).indexOf('VD_PLUGIN_UI_UNSUPPORTED') >= 0,
              'guard ' + key + ': ' + info.rejected[key]);
    });
    report.ok = report.errors.length === 0;
}
"""


def script(engine, destination):
    node = engine == "Node"
    directive = "nodejs" if node else engine.lower()
    api = 'require("plugins")' if node else '$plugins'
    write = 'require("fs").writeFileSync' if node else 'files.write'
    body = f"""
var api = {api}, pkg = 'org.aijsprobe.vdlegacy';
var report = {{engine: '{engine}', ok: false, errors: []}};
{VERIFY}
try {{
    report.screen = api.getDisplayInfo();
    if (!report.screen || !(report.screen.displayId > 0)) throw new Error('Virtual display required');
    verify({'await ' if node else ''}api.load(pkg));
}} catch (error) {{
    report.errors.push(String(error) + ' ' + (error.stack || ''));
}}
{write}({json.dumps(destination, ensure_ascii=False)}, JSON.stringify(report));
console.log('VD_WORKER legacy-launcher ' + JSON.stringify(report));
if (!report.ok) throw new Error(report.errors.join(', '));
"""
    if node:
        body = """(async function () {\n""" + body + """
})().catch(function (error) { console.error(String(error)); process.exitCode = 1; });
"""
    return f'"{directive}";\n' + body


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--device-dir", default="/sdcard/脚本/__vd40qa")
    args = parser.parse_args()
    if not args.device_dir.startswith("/") or ".." in args.device_dir.split("/"):
        parser.error("Choose an absolute test directory on the device")
    args.out.mkdir(parents=True, exist_ok=True)
    for engine in ["Rhino", "QuickJS", "Node"]:
        path = args.out / (engine + "40.js")
        destination = args.device_dir.rstrip("/") + "/result" + engine + ".txt"
        path.write_text(script(engine, destination), encoding="utf8")
        print(path, "->", destination)


if __name__ == "__main__":
    main()
