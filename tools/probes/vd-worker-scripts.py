"""Generate three matching JS probes, to run through vdscript on a pre-existing virtual display."""
import argparse
import json
from pathlib import Path

CHECK = r"""
function verify(plugin) {
    var p = plugin.probe();
    var checks = report.errors;
    var id = report.screen.displayId;
    report.worker = p;
    function check(value, message) {
        if (!value) checks.push(message);
    }
    try {
        check(p.ok && !p.error, 'launch ' + p.error);
        check(p.pluginPackage === pkg && p.workerPackage === pkg, 'different plugin');
        check(p.hostPackage === 'com.jdkshen.aijspro', 'unexpected host');
        check(p.hostPid > 0 && p.workerPid > 0 && p.hostPid !== p.workerPid, 'pid');
        check(p.hostUid > 0 && p.workerUid > 0 && p.hostUid !== p.workerUid, 'uid');
        check(p.workerProcess === pkg + ':worker', 'process');
        check(p.hostDisplay === id && p.pluginDisplay === id && p.displayId === id, 'binding target');
        check(p.ackDisplay === id && p.activityDisplay === id, 'activity target');
        check(p.width === report.screen.width && p.height === report.screen.height &&
              p.dpi === report.screen.dpi, 'display metrics');
        check(p.task > 0 && p.isTaskRoot && p.windowWidth > 0 && p.windowHeight > 0, 'window');
        check(String(p.hostLegacy).indexOf('VD_PLUGIN_PROTOCOL_REQUIRED') >= 0, 'legacy host');
        check(String(p.pluginLegacy).indexOf('VD_PLUGIN_PROTOCOL_REQUIRED') >= 0, 'legacy plugin');
    } finally {
        if (!keep && p.task > 0) {
            report.closed = plugin.finish();
            check(report.closed, 'finish');
        }
    }
    report.ok = checks.length === 0;
}
"""


def script(engine, path, keep):
    node = engine == "Node"
    directive = "nodejs" if node else engine.lower()
    api = 'require("plugins")' if node else '$plugins'
    writer = 'require("fs").writeFileSync' if node else 'files.write'
    call = 'await api.load(pkg)' if node else 'api.load(pkg)'
    body = f"""
var pkg = 'org.aijsprobe.vdworker', keep = {json.dumps(keep)};
var report = {{engine: '{engine}', ok: false, errors: []}};
{CHECK}
try {{
    var api = {api};
    report.screen = api.getDisplayInfo();
    if (!report.screen || !(report.screen.displayId > 0)) throw new Error('Use virtual display only');
    verify({call});
}} catch (error) {{
    report.errors.push(String(error) + ' ' + (error.stack || ''));
}}
{writer}({json.dumps(path, ensure_ascii=False)}, JSON.stringify(report));
console.log('VD_WORKER ' + JSON.stringify(report));
if (!report.ok) throw new Error(report.errors.join(', '));
"""
    if node:
        body = """(async function () {\n""" + body + """
})().catch(function (error) { console.error(String(error)); process.exitCode = 1; });
"""
    return f'"{directive}";\n' + body


def generate():
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--device-dir", required=True, help="Existing absolute directory on the phone")
    parser.add_argument("--keep-page", action="store_true", help="Leave plugin Activity open for a screenshot")
    args = parser.parse_args()
    if not args.device_dir.startswith("/") or ".." in args.device_dir.split("/"):
        parser.error("--device-dir must be an absolute Android directory")
    args.out.mkdir(parents=True, exist_ok=True)
    for engine in ("Rhino", "QuickJS", "Node"):
        output = args.out / f"{engine}39.js"
        path = f"{args.device_dir.rstrip('/')}/result{engine}.txt"
        output.write_text(script(engine, path, args.keep_page), encoding="utf8")
        print(f"{output} -> {path}")


if __name__ == "__main__":
    generate()
