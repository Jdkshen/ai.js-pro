"nodejs";
const floating = require('floating_window');
const marker = 'FLOG' + Date.now();

async function test() {
    if (!floating.canDrawOverlays()) throw Error('floating window permission unavailable');
    const win = floating.createWindow({
        initialPosition: {x: 45, y: 270}, initialSize: {width: 600, height: 355}, touchable: false
    });
    try {
        win.setViewFromXml('<vertical bg="#ffffff"><globalconsole id="logs" w="*" h="100"/></vertical>');
        win.show();
        const output = win.view.binding.logs;
        const warn = item => item.level === 'WARN' && item.content.includes(marker);
        output.setSearchQuery(marker);
        output.setLogFilter(warn);
        if (output.getLogFilter() !== warn) throw Error('predicate identity');
        const adapter = output.getContentView().getAdapter();
        async function expectCount(expected) {
            const end = Date.now() + 4000;
            while (Number(adapter.getItemCount()) !== expected) {
                if (Date.now() > end) throw Error('expected ' + expected + ', got ' + adapter.getItemCount());
                await new Promise(resolve => setTimeout(resolve, 70));
            }
        }
        console.log(marker + '-debug');
        console.warn(marker + '-warn');
        await expectCount(1);
        console.warn(marker + '-append');
        await expectCount(2);
        output.setLogFilter(null);
        output.reload();
        if (output.getLogFilter() !== null) throw Error('clear predicate');
        await expectCount(3);
    } finally {
        win.close();
    }
}
test().then(() => console.log('NODE24_FLOATING_CONSOLE_FILTER_OK'))
    .catch(error => console.error('NODE24_FLOATING_CONSOLE_FILTER_FAIL', error.stack));
