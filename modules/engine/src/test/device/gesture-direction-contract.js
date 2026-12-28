// Main display, standalone Rhino or QuickJS worker only.
// Start with touch exploration OFF. Confirm once, then swipe left in the next 6s.
// Use a real touchscreen or a test touch device. Check that single-tap works
// again after the first event, after cancellation, and after the timeout.
(function () {
    var seen = 0;
    var first;
    function receive(direction) {
        if (++seen > 1) throw Error("unexpected duplicate gesture");
        first = String(direction);
        events.removeListener("gesture", receive);
    }
    events.observeGesture();
    events.on("gesture", receive);
    setTimeout(function () {
        events.removeListener("gesture", receive);
        if (seen !== 1 || first !== "left") throw Error("expected one left swipe");
        console.log("GESTURE_OK=left");
    }, 6000);
})();
