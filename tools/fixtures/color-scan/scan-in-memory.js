// Supply "rhino"; "quickjs"; or "nodejs"; as the first line when required.
// 1920x1080 PNG, #304050 background, two 4-point patterns near the bottom.
// The second pattern differs by four blue levels at its anchor.
(function (api) {
    var png = 'iVBORw0KGgoAAAANSUhEUgAAB4AAAAQ4CAMAAADfDTFxAAAAElBMVEUwQFDAQCDAQCQQIKAwoGCQkNDn13nCAAAIBklEQVR42u3QBw0AIAADsPH8W0YGYWklNAE' + new Array(2527).join('A') + 'ID/HQUAAABUW8mwAAAAAAAAAFBjKw' + new Array(35).join('A') + 'XjgKAAAAqLaSaQEAAAAAAACgxlY' + new Array(87).join('A') + 'LS72KQAHJQ6cWYAAAAASUVORK5CYII=';
    var frame = api.fromBase64(png);
    var paths = [[-3,0,'#1020a0'], [0,4,'#30a060'], [5,-2,'#9090d0']];
    var now = typeof performance === 'object' && typeof performance.now === 'function'
        ? function () { return +performance.now(); }
        : function () { return Number(java.lang.System.nanoTime()) / 1000000; };
    var times = {};
    function bench(label, fn, x, y) {
        var samples = [];
        for (var i = -6; i < 31; i++) {
            var t = now();
            var p = fn();
            if (i >= 0) samples.push(now() - t);
            if (x === null ? p != null : p == null || +p.x !== x || +p.y !== y)
                throw new Error(label + ' incorrect point ' + String(p));
        }
        samples.sort(function (a,b) { return a-b; });
        times[label] = [+samples[15].toFixed(3), +samples[29].toFixed(3)];
    }
    try {
        var all = api.findMultiColorsAllPacked(frame, '#c04020', paths, {threshold:4});
        if (all.length !== 4 || +all[0] !== 1800 || +all[1] !== 1020 || +all[2] !== 1850 || +all[3] !== 1040)
            throw new Error('multi-point row order or tolerance mismatch');
        bench('exact', function () { return api.findColor(frame,'#c04024',{threshold:0}); },1850,1040);
        bench('exactMiss', function () { return api.findColor(frame,'#ffffff',{threshold:0}); },null);
        bench('multi', function () { return api.findMultiColors(frame,'#c04020',paths,{threshold:4}); },1800,1020);
        bench('denseBase', function () { return api.findMultiColors(frame,'#304050',[[1,0,'#c04020']],{threshold:4}); },1799,1020);
        console.log('COLOR_SCAN_MS_P50_P95 ' + JSON.stringify(times));
    } finally { frame.recycle(); }
})(typeof images === 'object' || typeof images === 'function' ? images : require('images'));
