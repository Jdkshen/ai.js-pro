// QuickJS native UI callbacks are serialized by the existing JS task queue.
(function (g) {
    "use strict";
    var subscriptions = new Map(), dispatcher = 0;
    function deliver(token, version, kind, value, tracking) {
        var binding = subscriptions.get(token);
        if (!binding) return;
        if (kind === "close") { subscriptions.delete(token); return; }
        if (version !== binding.version) return;
        var events = binding.events, view = binding.view;
        switch (kind) {
            case "start": events.onStartTrackingTouch(view); break;
            case "progress": events.onProgressChanged(view, value, true, tracking); break;
            case "stop": events.onStopTrackingTouch(view); break;
            case "text": events.onText(value); break;
            case "ime": case "blur": events.onCommit(kind); break;
        }
    }
    function bind(type, view, events) {
        var bridge = g.Java.type("com.stardust.autojs.engine.QuickJsApiExtensions")
            .forEngine(Number(g.engines.myEngine().id));
        // One dispatcher per engine. Releasing an individual component removes
        // its token immediately, including for any callback already in flight.
        if (!dispatcher) dispatcher = g.__aiRegisterCallback(deliver);
        var token = Number(bridge.bindStudioValue(view, type, dispatcher));
        var binding = {view: view, events: events, version: 0};
        subscriptions.set(token, binding);
        function unsubscribe() {
            if (!subscriptions.delete(token)) return;
            bridge.unbindStudioValue(token);
        }
        unsubscribe.mute = function (muted) {
            binding.version = Number(bridge.muteStudioValue(token, muted));
        };
        return unsubscribe;
    }
    g.ui.bindStudioSlider = function (view, events) { return bind("slider", view, events); };
    g.ui.bindStudioInput = function (view, events) { return bind("input", view, events); };
})(global);
