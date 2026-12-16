// Run in each engine with the app idle. Exercise the Mat ABI through an algorithm
// that returns no Mat: a separate static runtime cannot increment the host counter.
(function () {
    'use strict';
    var cv = typeof __ajsBuiltinModules === 'object' ? require('@autojs/opencv') : opencv;
    var held = [], passed = [], enabled = false;
    function hold(v) { held.push(v); return v; }
    function check(value, key) {
        if (!value) throw new Error('OpenCV single runtime: ' + key);
        passed.push(key);
    }
    try {
        var parent = hold(new cv.Mat(150, 89, cv.CV_8UC1, 0));
        var roi = hold(parent.getRegion(new cv.Rect(9, 11, 64, 128)));
        roi.drawCircle(new cv.Point2(32, 64), 18, 255, -1);
        var hog = hold(new cv.HOGDescriptor());
        check(!cv.isCustomMatAllocatorEnabled(), 'allocator initially off');
        enabled = cv.dangerousEnableCustomMatAllocator();
        check(enabled, 'allocation diagnostics');
        var before = cv.getMemMetrics();
        var vector = hog.compute(roi);
        check(cv.getMemMetrics().NumAllocations > before.NumAllocations, 'HOG uses host allocator');
        check(vector.length === 3780 && vector.some(function (v) {return v>0;}), 'strided input');
        var g = hog.computeGradient(roi);
        hold(g.grad);
        hold(g.angleOfs);
        check(g.grad.type === cv.CV_32FC2 && g.angleOfs.type === cv.CV_8UC2, 'packed JS types');
        check(parent.atRaw(75,41) === 255 && parent.atRaw(0,0) === 0, 'source unchanged');
        check(cv.dangerousDisableCustomMatAllocator(), 'restore allocator');
        enabled = false;
        hog.release();
        held.splice(held.indexOf(hog),1);
        check(g.grad.rows === 128 && g.grad.cols === 64 &&
              g.grad.atRaw(12,12).length === 2, 'output survives handle release');
    } finally {
        if (enabled) cv.dangerousDisableCustomMatAllocator();
        while (held.length) held.pop().release();
    }
    console.log('OPENCV_SINGLE_PASS ' + JSON.stringify(passed));
})();
