// Uses two temporary AVI files. An optional global cvTestDir overrides the writable working directory.
(function () {
    'use strict';
    var node = typeof __ajsBuiltinModules === 'object';
    var cv = node ? require('@autojs/opencv') : opencv;
    var passed = [];
    function assert(value, name) {
        if (!value) throw new Error('Failed ' + name + ' after ' + passed.join(','));
        passed.push(name);
    }

    var fs = node ? require('fs') : files;
    var testDir = typeof cvTestDir === 'string' ? cvTestDir : (node ? process.cwd() : files.cwd());
    var nonce = Date.now()+'-'+Math.random().toString(36).slice(2);
    function remove(path) {
        if (node) {
            if (fs.existsSync(path)) fs.unlinkSync(path);
        } else if (fs.exists(path)) fs.remove(path);
    }

    (function () {
        var filename=testDir+'/cv-video-'+nonce+'.avi';
        var code=cv.VideoWriter.fourcc('MJPG'),writer,capture,owned=[];
        function keep(m) {owned.push(m);return m;}
        function rejects(fn,name) {var failed=false;try {fn();} catch(e){failed=true;}assert(failed,name);}
        try {
            assert(code===0x47504a4d,'fourcc MJPG');
            rejects(function () {cv.VideoWriter.fourcc('two');},'invalid fourcc');
            rejects(function () {new cv.VideoCapture(filename+'.missing');},'missing video');
            writer=new cv.VideoWriter(filename,code,12,new cv.Size(64,48));
            assert(!writer.set(cv.VIDEOWRITER_PROP_NSTRIPES,2),'reject unused stripes');
            assert(writer.set(1,91) && writer.get(1)===91,'MJPG writer quality');
            rejects(function () {writer.write(keep(new cv.Mat(48,64,cv.CV_8UC1,0)));},'reject bad video channels');
            rejects(function () {writer.write(keep(new cv.Mat(16,16,cv.CV_8UC3,0)));},'reject bad video dimensions');
            var red=keep(new cv.Mat(48,64,cv.CV_8UC3,[0,0,255]));
            var green=keep(new cv.Mat(48,64,cv.CV_8UC3,[0,255,0]));
            writer.write(red);writer.write(green);
            writer.release();writer.release();
            rejects(function () {writer.write(red);},'closed video writer');
            capture=new cv.VideoCapture(filename);
            assert(capture.get(3)===64 && capture.get(4)===48 && capture.get(5)===12 && capture.get(7)===2,'capture metadata');
            function frame(channel) {
                var m=keep(capture.read());
                assert(!m.empty && m.rows===48 && m.cols===64 && m.channels===3 && m.atRaw(24,32)[channel]>210,'video pixel '+channel);
            }
            frame(2);frame(1);
            assert(keep(capture.read()).empty,'video eof');
            capture.reset();frame(2);
            assert(capture.set(1,1),'video seek');frame(1);
            rejects(function () {capture.set(1,-3);},'negative seek');
            capture.release();capture.release();
            rejects(function () {capture.read();},'closed video capture');
            if(typeof Promise==='function') {
                assert(typeof capture.readAsync==='function' && typeof capture.setAsync==='function' &&
                    typeof writer.writeAsync==='function','video promises');
            }
        } finally {
            if (capture) capture.release();
            if (writer) writer.release();
            owned.forEach(function (m) {m.release();});
            remove(filename);
        }
    })();

    (function () {
        var writer, input, frame, first;
        var name = testDir + '/cv-async-' + nonce + '.avi';
        function close() {
            if (writer) writer.release();
            if (input) input.release();
            if (frame) frame.release();
            if (first) first.release();
            remove(name);
        }
        return Promise.resolve().then(function () {
            writer=new cv.VideoWriter(name, cv.VideoWriter.fourcc('MJPG'), 15, new cv.Size(64,48),false);
            frame=new cv.Mat(48,64,cv.CV_8UC1,117);
            return writer.writeAsync(frame);
        }).then(function () {
            writer.release();
            input=new cv.VideoCapture(name);
            return input.setAsync(1,0);
        }).then(function (ok) {
            assert(ok,'video async seek');
            return input.readAsync();
        }).then(function (mat) {
            first=mat;
            assert(!first.empty && Math.abs(first.atRaw(0,0)[0]-117)<6,'gray video frame via readAsync');
            input.release();
            return input.readAsync().then(function () {throw new Error('closed readAsync succeeded');},function () {});
        }).then(function () {close();return true;},function (err) {close();throw err;});
    })().then(function () {
        console.log('OPENCV_VIDEO_PASS '+JSON.stringify(passed));
    }, function (error) {
        console.error('OPENCV_VIDEO_FAILED '+String(error));
        throw error;
    });
})();
