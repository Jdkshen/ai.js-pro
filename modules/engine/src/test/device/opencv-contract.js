// Run unmodified in each Android engine. This exercises the real JNI bindings.
(function () {
    'use strict';
    var cv = typeof __ajsBuiltinModules === 'object' ? require('@autojs/opencv') : opencv;
    var release = [], passed = [];
    function keep(m) {release.push(m);return m;}
    function check(name, actual, expected) {
        if (JSON.stringify(actual) !== JSON.stringify(expected)) {
            throw new Error(name + ' expected ' + JSON.stringify(expected) + ', got ' + JSON.stringify(actual));
        }
        passed.push(name);
    }
    try {
        var m=keep(new cv.Mat([[1,2],[3,4]],cv.CV_8UC1));
        check('Mat 8UC1',[m.rows,m.cols,m.channels,m.type,m.empty],[2,2,1,0,false]);
        check('stats',[m.mean().at(0),cv.sum(m),m.countNonZero()],[2.5,10,4]);
        check('threshold',keep(m.threshold(2,255,cv.THRESH_BINARY)).countNonZero(),2);
        check('png',keep(cv.imdecode(cv.imencode('.png',m),cv.IMREAD_GRAYSCALE)).at(1,1),4);
        var bgr=keep(new cv.Mat(5,6,cv.CV_8UC3,[10,20,30]));
        check('8UC3 mapping',[bgr.type,bgr.channels,bgr.atRaw(1,1)],[16,3,[10,20,30]]);
        var roi=keep(bgr.getRegion(new cv.Rect(1,1,3,2)));
        roi.set(0,0,new cv.Vec3(255,0,0));
        check('ROI shares data',bgr.at(1,1).x,255);
        check('BGR to gray',keep(bgr.bgrToGray()).at(1,1),29);
        var planes=bgr.split();
        planes.forEach(keep);
        var merged=keep(new cv.Mat(planes));
        check('split and merge',merged.norm(bgr),0);
        var f=keep(m.convertTo(cv.CV_32F,0.25));
        check('float32 bytes',keep(new cv.Mat(f.getData(),2,2,cv.CV_32F)).at([0,1]),0.5);
        var hist=keep(cv.calcHist(m,[{channel:0,bins:2,ranges:[0,6]}]));
        check('histogram',[hist.rows,hist.cols,hist.at(0,0),hist.at(1,0)],[2,1,2,2]);
        var uneven=keep(cv.calcHist(m,[{channel:0,bins:3,ranges:[0,6]}]));
        check('histogram column',uneven.getDataAsArray(),[[1],[2],[1]]);
        var detector=new cv.ORBDetector();
        var empty=keep(new cv.Mat(96,96,cv.CV_8UC1,0));
        check('ORB uniform image',detector.detect(empty).length,0);
        var matches=cv.matchBruteForceHamming(m,m);
        check('Hamming',[matches.length,matches[0].distance,matches[1].trainIdx],[2,0,1]);
        check('NMS',cv.NMSBoxes([new cv.Rect(0,0,8,8),new cv.Rect(1,0,8,8)],[0.9,0.8],0.1,0.5),[0]);
        empty.release();
        var rejected=false;
        try {empty.countNonZero();} catch (_) {rejected=true;}
        check('released Mat',rejected,true);
        console.log('OPENCV_ALL_PASS '+JSON.stringify(passed));
    } catch (err) {
        console.error('OPENCV_FAILURE after '+JSON.stringify(passed)+' '+String(err.stack||err));
        throw err;
    } finally {
        for (var i=release.length-1;i>=0;i--) release[i].release();
    }
})();
