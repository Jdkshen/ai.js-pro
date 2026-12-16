// Requires Android accessibility on the foreground test app. No interaction is sent.
(function () {
    'use strict';
    var result = {}, calls = 0;
    var windows = auto.windows;
    if (!windows.length || !auto.root) throw new Error('Accessibility test needs at least one visible window');
    result.enumerated = windows.length;
    var selected = windows.filter(function (w) { return w.isActive(); })[0];
    if (!selected) throw new Error('No active window');
    var selectedId = selected.getId();
    var pkg = String(auto.root.packageName());
    var selector = packageName(pkg);
    result.before = selector.exists();
    try {
        $auto.setWindowFilter(function () { calls++; return false; });
        result.denied = auto.root == null && !selector.exists() && auto.windowRoots.length === 0;
        var previous = calls;
        auto.setWindowFilter(function (win) { calls++; return win.getId() === selectedId; });
        result.included = !!auto.root && selector.exists() && auto.windowRoots.length === 1;
        result.reevaluated = calls > previous + windows.length;
        try { auto.setWindowFilter(function () { throw new Error('predicate failure'); }); }
        catch (e) { result.preserved = !!auto.root && String(e).indexOf('predicate failure') >= 0; }
    } finally {
        auto.setWindowFilter(null);
    }
    result.restored = !!auto.root && selector.exists();
    console.log('PROBE=' + JSON.stringify(result));
    Object.keys(result).forEach(function (key) { if (!result[key]) throw new Error('Failed: ' + key); });
})();
