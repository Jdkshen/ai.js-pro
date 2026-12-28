"ui nodejs";
const ui = require('ui');
const marker = 'NLOG' + Date.now();

function check(ok, message) {
    if (!ok) throw Error(message);
}
async function until(done, message) {
    const end = Date.now() + 4000;
    while (!done()) {
        check(Date.now() < end, message);
        await new Promise(resolve => setTimeout(resolve, 60));
    }
}

class LogProbe extends ui.Activity {
    get layoutXml() {
        return '<vertical>' +
            '<com.stardust.autojs.core.console.FileConsoleView id="first" h="180"/>' +
            '<globalconsole id="second" h="180"/></vertical>';
    }
    onContentViewSet(root) {
        this.testFilters(root).then(() => console.log('NODE24_UI_CONSOLE_FILTER_OK'))
            .catch(error => console.error('NODE24_UI_CONSOLE_FILTER_FAIL', error.stack))
            .finally(() => this.finish());
    }
    async testFilters(root) {
        const {first, second} = root.binding;
        const count = view => Number(view.getContentView().getAdapter().getItemCount());
        const seen = [];
        const warn = item => {
            seen.push(item.level);
            return item.level === 'WARN' && item.content.includes(marker);
        };
        first.setSearchQuery(marker);
        second.setSearchQuery(marker);
        first.setLogFilter(warn);
        second.setLogFilter(item => item.content.includes(marker));
        check(root.findView('first').getLogFilter() === warn, 'predicate identity');
        console.log(marker + '-debug');
        console.warn(marker + '-first');
        await until(() => count(first) === 1 && count(second) === 2, 'isolation ' + seen);
        const previous = seen.length;
        console.warn(marker + '-second');
        await until(() => count(first) === 2, 'append');
        check(seen.length === previous + 1, 'replayed existing rows');
        first.setLogFilter(item => item.level === 'DEBUG');
        await until(() => count(first) === 1 && count(second) === 3, 'replace');
        first.setLogFilter(null);
        first.reload();
        check(first.getLogFilter() === null, 'restore predicate');
        await until(() => count(first) === 3, 'restore rows');
        first.setLogLevel('W');
        await until(() => count(first) === 2 && count(second) === 3, 'threshold');
    }
}
ui.setMainActivity(LogProbe);
