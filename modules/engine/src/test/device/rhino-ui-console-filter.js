"ui";
"rhino";
// Run as a regular Activity. Only the local console is changed.
var decor = activity.getWindow().getDecorView();
if (!(decor.getHeight() > 0 && decor.getWidth() > 0)) throw Error("window not measured");
ui.layout(
    <vertical>
        <console id="localLog" h="240" />
        <console id="otherLog" h="240" />
    </vertical>
);
var left = ui.localLog, right = ui.otherLog;
left.setConsole(runtime.console);
right.setConsole(runtime.console);
var calls = 0;
function check(ok, why) { if (!ok) throw Error("CONSOLE_FILTER: " + why); }
function count(view) { return view.getContentView().getAdapter().getItemCount(); }
function phase(fn) { setTimeout(function () { ui.run(fn); }, 300); }
right.setSearchQuery("filter19-");
left.setSearchQuery("filter19-");
left.setLogFilter(function (item) {
    calls++;
    return item.level == "WARN" && String(item.content).indexOf("FILTER19-") >= 0;
});
console.log("FILTER19-debug");
console.warn("FILTER19-first");
phase(function () {
    check(left.getLogFilter() != null && count(left) == 1 && count(right) == 2, "isolation");
    var previous = calls;
    console.warn("FILTER19-second");
    phase(function () {
        check(calls == previous + 1 && count(left) == 2, "incremental");
        left.setLogFilter(null);
        left.reload();
        phase(function () {
            check(left.getLogFilter() == null && count(left) == 3, "restore");
            left.setLogLevel("W");
            phase(function () {
                check(count(left) == 2 && count(right) == 3, "level");
                console.log("RHINO_UI_CONSOLE_FILTER_OK");
                ui.finish();
            });
        });
    });
});
