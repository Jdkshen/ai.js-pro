// ARM64. Set cvTestDir to a writable folder with the two OpenCV 4.12
// contrib/modules/text/samples/OCRHMM classifier fixtures renamed
// ocr-nm.xml.gz and ocr-cnn.xml.gz. Run with no other allocator lease.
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

    (function(){
        var a,b,shared;
        assert(!cv.isCustomMatAllocatorEnabled(),'starts disabled');
        assert(cv.dangerousEnableCustomMatAllocator() && cv.dangerousEnableCustomMatAllocator(),'enable idempotent');
        try {
            var before=cv.getMemMetrics();
            a=new cv.Mat(100,100,cv.CV_8UC3,[10,20,30]);
            b=a.bgrToGray();
            var used=cv.getMemMetrics();
            assert(used.TotalAlloc>=before.TotalAlloc+40000 && used.TotalKnownByJS>=before.TotalKnownByJS+40000,'real Mat bytes');
            assert(used.NumAllocations>=before.NumAllocations+2 && cv.isCustomMatAllocatorEnabled(),'allocation count');
            shared=a.getRegion(new cv.Rect(10,10,30,30));
            assert(cv.getMemMetrics().TotalKnownByJS===used.TotalKnownByJS,'ROI not counted twice');
            a.release();
            assert(cv.getMemMetrics().TotalKnownByJS===used.TotalKnownByJS,'ROI retains buffer');
            assert(cv.dangerousDisableCustomMatAllocator() && !cv.isCustomMatAllocatorEnabled(),'restore allocator');
            shared.release();b.release();
            var after=cv.getMemMetrics();
            assert(after.NumDeAllocations>=before.NumDeAllocations+2 && after.TotalAlloc===before.TotalAlloc && after.TotalKnownByJS===before.TotalKnownByJS,'release after restore');
        } finally {if(a)a.release();if(b)b.release();if(shared)shared.release();cv.dangerousDisableCustomMatAllocator();}
    })();

    (function(){
        var img=new cv.Mat(192,192,cv.CV_8UC1,0);
        function check(detector,width){
            var desc;
            try {
                var points=detector.detect(img);
                assert(points.length>0 && detector instanceof cv.FeatureDetector,'SURF positive '+width);
                desc=detector.compute(img,points);
                assert(desc.type===cv.CV_32F && desc.cols===width && desc.rows>0,'SURF descriptor '+width);
            } finally {if(desc)desc.release();detector.release();}
        }
        try {
            for (var j=0;j<5;j++)for(var i=0;i<5;i++)
                img.drawCircle(new cv.Point2(30+i*33,30+j*33),5+(i+j)%6,255,-1);
            check(new cv.SURFDetector(100,4,3,false,true),64);
            check(new cv.SURFDetector({extended:true}),128);
            var fail=false;
            try {new cv.SURFDetector({nOctaves:0});}catch(e){fail=true;}
            assert(fail,'SURF reject invalid octave');
            assert(cv.REGULAR===1 && cv.SOLVEPNP_DLS===cv.SOLVEPNP_EPNP && cv.SOLVEPNP_UPNP===cv.SOLVEPNP_EPNP,'old constants');
        } finally {img.release();}
    })();

    (function () {
        var samples=[],labels=[],owned=[],saved=[];
        function synthetic(kind,variation) {
            var rows=[];
            for (var y=0;y<32;y++) {
                var row=[];
                for (var x=0;x<32;x++) {
                    var band=kind===0?x:kind===1?y:x+y;
                    var noise=(x*17+y*3+variation*(x*y+7*y+11)+2*variation*variation)%43;
                    row.push((band%8<4?30:185)+noise);
                }
                rows.push(row);
            }
            return new cv.Mat(rows,cv.CV_8UC1);
        }
        function keep(x) {owned.push(x);return x;}
        function reject(fn,tag) {
            var bad=false;
            try {fn();} catch (e) {bad=true;}
            assert(bad,'face reject '+tag);
        }
        function check(model,tag) {
            [0,5,10].forEach(function (i) {
                var r=model.predict(samples[i]);
                assert(r.label===labels[i] && isFinite(r.confidence) && r.confidence>=0,tag+' prediction '+i);
            });
        }
        try {
            for (var i=0;i<12;i++) {
                samples.push(keep(synthetic(i%3,i)));
                labels.push(10+i%3);
            }
            reject(function () {new cv.LBPHFaceRecognizer(1,30);},'neighbors');
            var small=keep(new cv.Mat(5,4,cv.CV_8U,0));
            var wrong=samples.slice();
            wrong[10]=small;
            var eig=keep(new cv.EigenFaceRecognizer(6)),fisher=keep(new cv.FisherFaceRecognizer()),
                lbph=keep(new cv.LBPHFaceRecognizer(1,8,4,4));
            reject(function () {fisher.train(samples.slice(0,3),labels.slice(0,3));},'Fisher singleton classes');
            [eig,fisher,lbph].forEach(function (m,index) {
                var tag=['Eigen','Fisher','LBPH'][index];
                assert(m instanceof cv.FaceRecognizer,tag+' inherits FaceRecognizer');
                reject(function () {m.predict(samples[0]);},tag+' untrained');
                m.train(samples,labels);
                check(m,tag);
                reject(function () {m.train(wrong,labels);},tag+' bad final batch');
                assert(m.predict(samples[0]).label===10,tag+' failed retrain preserves model');
                var path=testDir+'/faces-'+index+'-'+Date.now()+'.yml';
                saved.push(path);
                m.save(path);
                var restored=keep(new cv.FaceRecognizer());
                restored.load(path);
                check(restored,tag+' reload');
                restored.release();
                reject(function () {restored.predict(samples[0]);},tag+' released');
            });
            reject(function () {eig.load(saved[2]);},'cross-model load');
            assert(eig.predict(samples[0]).label===10,'face failed load preserves model');
            var threshold=keep(new cv.LBPHFaceRecognizer(1,8,4,4,0));
            threshold.train(samples,labels);
            assert(threshold.predict(samples[0]).label===-1,'face threshold rejection');
            var base=keep(new cv.FaceRecognizer());
            base.train(samples,labels);
            check(base,'generic LBPH');
        } finally {
            while (owned.length) owned.pop().release();
            saved.forEach(function (path) {
                if (typeof __ajsBuiltinModules==='object') {
                    var fs=require('fs');
                    if (fs.existsSync(path)) fs.unlinkSync(path);
                } else if (files.exists(path)) files.remove(path);
            });
        }
    })();

    (function () {
        var node=typeof __ajsBuiltinModules==='object', fs=node?require('fs'):files;
        var prefix=testDir+'/cv-test-'+Date.now()+'-'+Math.random().toString(36).slice(2);
        var txt=prefix+'.prototxt', trackerTxt=prefix+'-track.prototxt';
        function save(path,body) {if(node) fs.writeFileSync(path,body,'utf8');else fs.write(path,body);}
        function remove(path) {
            if(node) {if(fs.existsSync(path)) fs.unlinkSync(path);}
            else if(fs.exists(path)) fs.remove(path);
        }
        var owned=[];
        function hold(m) {owned.push(m);return m;}
        function rejects(fn,key) {
            var rejected=false;
            try {fn();} catch(e) {rejected=true;}
            assert(rejected,key);
        }
        var tracker;
        try {
            // Weight-free fixtures use real OpenCV Caffe inference on both inputs.
            save(txt,"name:\"relu_fixture\"\ninput:\"blob\" input_shape {dim:1 dim:1 dim:2 dim:3}\nlayer {name:\"relu\" type:\"ReLU\" bottom:\"blob\" top:\"relu\"}\nlayer {name:\"double\" type:\"Power\" bottom:\"relu\" top:\"double\" power_param {power:1 scale:2}}\n");
            save(trackerTxt,"name: \"goturn_fixture\"\ninput: \"data1\" input_shape {dim:1 dim:3 dim:227 dim:227}\ninput: \"data2\" input_shape {dim:1 dim:3 dim:227 dim:227}\nlayer {name:\"a\" type:\"Pooling\" bottom:\"data1\" top:\"a\" pooling_param {pool:AVE global_pooling:true}}\nlayer {name:\"b\" type:\"Pooling\" bottom:\"data2\" top:\"b\" pooling_param {pool:AVE global_pooling:true}}\nlayer {name:\"ab\" type:\"Concat\" bottom:\"a\" bottom:\"b\" top:\"ab\" concat_param {axis:1}}\nlayer {name:\"scale\" type:\"Slice\" bottom:\"ab\" top:\"coords\" top:\"spare\" slice_param {axis:1 slice_point:4}}\n");
            rejects(function () {cv.readNetFromCaffe(txt+'.missing');},'Caffe missing prototxt');
            rejects(function () {cv.readNetFromCaffe(txt,txt+'.missing');},'Caffe missing weights');
            var net=hold(cv.readNetFromCaffe(txt));
            assert(net instanceof cv.Net && typeof cv.readNetFromCaffeAsync==='function' &&
                typeof net.forwardAsync==='function' && typeof net.setInputAsync==='function','Caffe API');
            rejects(function () {net.forward();},'Caffe missing input');
            var img=hold(new cv.Mat([[1,0,-1],[3,2,-2]],cv.CV_32F));
            var blob=hold(cv.blobFromImage(img));
            net.setInput(blob,'blob');
            var out=hold(net.forward());
            assert(out.sizes.join(',')==='1,1,2,3' && out.atRaw([0,0,1,0])===6 &&
                out.atRaw([0,0,0,2])===0,'Caffe NCHW forward');
            net.setInput(blob);
            var two=net.forward(['relu','double']);
            two.forEach(hold);
            assert(two.length===2 && two[0].atRaw([0,0,1,1])===2 &&
                two[1].atRaw([0,0,1,1])===4,'Caffe multi-output');
            assert(hold(net.forward('relu')).atRaw([0,0,1,0])===3,'Caffe named output');
            net.release();
            rejects(function () {net.forward();},'Caffe closed');
            assert(out.atRaw([0,0,1,0])===6,'Caffe independent result');
            var frame=hold(new cv.Mat(120,160,cv.CV_8UC3,[185,185,255]));
            var next=hold(new cv.Mat(120,160,cv.CV_8UC3,[255,189,255]));
            var box=new cv.Rect(40,40,32,32);
            tracker=new cv.TrackerGOTURN({modelTxt:trackerTxt,modelBin:''});
            rejects(function () {tracker.update(frame);},'GOTURN uninitialized');
            rejects(function () {tracker.init(frame,new cv.Rect(-1,3,4,5));},'GOTURN bad box');
            assert(tracker.init(frame,box),'GOTURN init');
            rejects(function () {tracker.update(img);},'GOTURN size mismatch');
            var b=tracker.update(next);
            assert(b.x===40 && b.y===40 && b.width===20 && b.height===20,'GOTURN predicted box');
            tracker.clear();
            rejects(function () {tracker.update(next);},'GOTURN cleared');
        } finally {
            if (tracker) tracker.clear();
            while (owned.length) owned.pop().release();
            remove(txt);remove(trackerTxt);
        }
    })();

    (function () {
        var resources=[];
        function keep(v) {resources.push(v);return v;}
        function rejects(fn,key) {
            var failed=false;
            try {fn();} catch(e) {failed=true;}
            assert(failed,key);
        }
        try {
            var pair=keep(cv.createOCRHMMTransitionsTable('abc',['ab','ab','ac','bc']));
            assert(pair.rows===3 && pair.cols===3 && pair.type===cv.CV_64F && Math.abs(pair.atRaw(0,1)-2/3)<1e-8 &&
                pair.atRaw(1,2)===1 && pair.atRaw(2,1)===0,'OCRHMM transition probabilities');
            rejects(function () {cv.createOCRHMMTransitionsTable('a',['']);},'OCRHMM empty word');
            rejects(function () {cv.createOCRHMMTransitionsTable('ab',['ac']);},'OCRHMM unknown symbol');
            rejects(function () {cv.createOCRHMMTransitionsTable('aba',['ab']);},'OCRHMM duplicate symbol');
            rejects(function () {cv.loadOCRHMMClassifierNM(testDir+'/no-such-ocr-file.xml');},'OCRHMM missing file');
            assert(typeof cv.loadOCRHMMClassifierNMAsync==='function' &&
                typeof cv.loadOCRHMMClassifierCNNAsync==='function' &&
                typeof cv.createOCRHMMTransitionsTableAsync==='function','OCRHMM async exports');
            var chars='abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789';
            var glyph=keep(new cv.Mat(48,48,cv.CV_8UC1,0));
            glyph.drawCircle(new cv.Point2(24,24),16,255,4);
            var empty=keep(new cv.Mat(48,48,cv.CV_8UC1,0));
            var bad=keep(new cv.Mat(15,18,cv.CV_8UC1,255));
            ['NM','CNN'].forEach(function (kind) {
                var model=keep(cv['loadOCRHMMClassifier'+kind](testDir+'/ocr-'+kind.toLowerCase()+'.xml.gz'));
                var t=keep(cv.createOCRHMMTransitionsTable(chars,[chars+chars.charAt(0)]));
                var e=keep(cv.Mat.eye(62,62,cv.CV_64F));
                var alias=keep(new cv.OCRHMMClassifier(model,chars,t,e));
                var hits=alias.eval(glyph);
                assert(model instanceof cv.OCRHMMClassifier && hits.classes.length>0 &&
                    hits.classes.length===hits.confidences.length && hits.classes[0]>=0 && hits.classes[0]<62 &&
                    isFinite(hits.confidences[0]),kind+' real character classifier');
                rejects(function () {new cv.OCRHMMDecoder(model,chars,pair,e);},kind+' invalid table');
                rejects(function () {new cv.OCRHMMDecoder(model,chars,t,e,2);},kind+' invalid decoder mode');
                var decoder=keep(new cv.OCRHMMDecoder(model,chars,t,e,cv.OCR_DECODER_VITERBI));
                model.release();alias.release();t.release();e.release();
                var result=decoder.runWithInfo(glyph);
                assert(result.words.length===1 && result.outputText.length===1 &&
                    result.words[0]===result.outputText && result.rects[0].width===48 &&
                    isFinite(result.confidences[0]),kind+' decoded text and bounds');
                assert(decoder.run(glyph)===result.outputText,kind+' repeatable decoder');
                assert(decoder.run(glyph,glyph,cv.OCR_LEVEL_WORD).length===1,kind+' masked decoder');
                assert(decoder.run(empty)==='',kind+' blank mask');
                rejects(function () {decoder.run(glyph,bad);},kind+' bad mask size');
                rejects(function () {decoder.run(glyph,null,1);},kind+' word level only');
                decoder.release();
                rejects(function () {decoder.run(glyph);},kind+' released decoder');
            });
        } finally {while(resources.length) resources.pop().release();}
    })();
    console.log('OPENCV_COMPAT_PASS '+JSON.stringify(passed));
})();
