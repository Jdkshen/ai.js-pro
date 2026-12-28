"ui quickjs";
// Trigger a real async batch. No clearing of the global log, no MCP required.
ui.layout('<vertical><console id="left" h="240"/><console id="right" h="240"/></vertical>');
const left = ui.left, right = ui.findView('right');
const mark = 'QJS_FILTER19_';
for (const logView of [left, right]) {
    logView.setConsole(runtime.console);
    logView.setInputEnabled(false);
    logView.setSearchQuery(mark);
}
let runs = 0;
function warn(item) {
    runs++;
    return item.level === 'WARN' && item.content.startsWith(mark) && item.time > 0;
}
left.setLogFilter(warn);
console.log(mark + 'debug');
console.warn(mark + 'warn');
function count(view) { return view.getContentView().getAdapter().getItemCount(); }
function verify(label, expected, all, next) {
    const end = Date.now() + 4500;
    function check() {
        try {
            const pair = ui.run(() => count(left) + '/' + count(right));
            if (pair === expected + '/' + all) return next();
            if (Date.now() >= end) throw Error(label + ': ' + pair + ' calls=' + runs);
            setTimeout(check, 90);
        } catch (err) {
            console.error('QUICKJS_UI_CONSOLE_FILTER_FAIL ' + String(err));
            ui.finish();
        }
    }
    setTimeout(check, 150);
}
verify('first', 1, 2, () => {
    if (ui.findView('left').getLogFilter() !== warn) throw Error('getLogFilter');
    const previous = runs;
    console.warn(mark + 'second');
    verify('tail', 2, 3, () => {
        if (runs !== previous + 1) throw Error('not incremental');
        left.setLogFilter(item => item.level === 'DEBUG');
        verify('replace', 1, 3, () => {
            left.setLogFilter(null);
            left.reload();
            verify('clear', 3, 3, () => {
                if (left.getLogFilter() !== null) throw Error('filter not cleared');
                // A native proxy and its id-based proxy must refer to one binding.
                const native = ui.inflate('<vertical><console id="direct" h="240"/></vertical>');
                ui.run(() => {
                    const direct = ui.findByStringId(native, 'direct');
                    direct.setSearchQuery(mark);
                    direct.setLogFilter(warn);
                });
                ui.setContentView(native);
                if (ui.direct.getLogFilter() !== warn) throw Error('shared filter identity');
                ui.direct.reload();
                setTimeout(function () {
                    try {
                        if (ui.run(() => count(ui.direct)) !== 2) throw Error('native reload');
                        ui.direct.setLogFilter(null);
                        const single = ui.inflate('<console id="solo" h="240"/>');
                        single.setLogFilter(warn);
                        if (single.getLogFilter() !== warn) throw Error('standalone inflation');
                        single.setLogFilter(null);
                        console.log('QUICKJS_UI_CONSOLE_FILTER_OK');
                    } finally { ui.finish(); }
                }, 400);
            });
        });
    });
});
