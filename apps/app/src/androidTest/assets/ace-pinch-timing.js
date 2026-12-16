// Opt-in diagnostics for the 1 MiB pinch regression. Never included in the app.
(() => {
    const r = editor.renderer, s = editor.session;
    const start = performance.now(), events = [], undo = [];
    const time = () => Math.round((performance.now() - start) * 10) / 10;
    function wrap(object, name, label) {
        if (!object || typeof object[name] !== 'function') return;
        const own = Object.hasOwnProperty.call(object, name), original = object[name];
        object[name] = function(...args) {
            const t = time();
            try { return original.apply(this, args); }
            finally {
                const ms = time() - t;
                if (ms >= .4 || label === 'font' || label === 'freeze')
                    events.push([t, +ms.toFixed(1), label, label === 'font' ? args[0] : undefined]);
            }
        };
        undo.push(() => { if (own) object[name] = original; else delete object[name]; });
    }
    for (const name of ['touchstart', 'touchend', 'touchcancel']) {
        const marker = event => events.push([time(), 0, name, event.touches.length]);
        window.addEventListener(name, marker, true);
        undo.push(() => window.removeEventListener(name, marker, true));
    }
    wrap(editor, 'setFontSize', 'font');
    wrap(r, 'freeze', 'freeze');
    wrap(r, 'onResize', 'resize');
    wrap(r, '$renderChanges', 'render');
    wrap(r, '$computeLayerConfig', 'config');
    wrap(r, 'updateFull', 'update');
    wrap(r, 'textToScreenCoordinates', 'coords');
    wrap(r, 'screenToTextCoordinates', 'hit');
    wrap(r.$fontMetrics, '$measureSizes', 'metrics');
    wrap(r.$textLayer, 'update', 'text');
    wrap(r.$textLayer, 'scrollLines', 'scroll');
    wrap(r.$gutterLayer, 'update', 'gutter');
    wrap(s, '$computeWidth', 'width');
    wrap(s, 'getScreenLength', 'length');
    wrap(s, 'adjustWrapLimit', 'limit');
    wrap(s, '$updateWrapData', 'wrap');
    wrap(s, 'getValue', 'value');
    wrap(s.doc, 'positionToIndex', 'index');
    if (s.bgTokenizer) {
        const tokens = s.bgTokenizer;
        // A previously queued worker may already hold the original callback.
        // Keep progress markers as well as spans for newly queued batches.
        wrap(tokens, '$worker', 'highlight');
        const progress = () => events.push([time(), 0, 'highlighted', tokens.currentLine]);
        tokens.on('update', progress);
        undo.push(() => tokens.off('update', progress));
    }
    let last, frame;
    function tick(t) {
        if (last && t - last >= 25) events.push([+(last - start).toFixed(1), +(t - last).toFixed(1), 'gap']);
        last = t;
        frame = requestAnimationFrame(tick);
    }
    frame = requestAnimationFrame(tick);
    window.stopPinchTiming = () => {
        cancelAnimationFrame(frame);
        undo.reverse().forEach(fn => fn());
        delete window.stopPinchTiming;
        return events;
    };
    return true;
})()
