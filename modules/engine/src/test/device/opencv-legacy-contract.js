// Android ARM64. Requires overlay permission. May override cvTestDir and
// cvTestFace (the OpenCV samples/data/lena.jpg fixture) before running.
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

    var modelFiles=[testDir+'/svm-check-'+nonce+'.xml',testDir+'/hog-check-'+nonce+'.yml'];
    try {
        (function () {
            var models=[], mats=[];
            function keep(m) {mats.push(m);return m;}
            function model(options) {var s=options?new cv.SVM(options):new cv.SVM();models.push(s);return s;}
            function rejects(fn,k) {var failed=false;try {fn();}catch (e) {failed=true;}assert(failed,k);}
            try {
                var data=[],labels=[];
                for (var i=1;i<=12;i++) {
                    data.push([-i,1],[i,-1]);
                    labels.push([2],[7]);
                }
                var x=keep(new cv.Mat(data,cv.CV_32F)), y=keep(new cv.Mat(labels,cv.CV_32S));
                var w=keep(new cv.Mat([[1],[1]],cv.CV_32F));
                var td=new cv.TrainData(x,cv.ml.ROW_SAMPLE,y);
                var svc=model({kernelType:cv.ml.SVM.LINEAR,c:2,classWeights:w});
                assert(td.varType[2]===cv.ml.VAR_CATEGORICAL && !svc.isTrained && svc.varCount===0,'SVM init');
                assert(svc.kernelType===cv.ml.SVM.LINEAR && keep(svc.classWeights).rows===2,'SVM params');
                assert(svc.train(td) && svc.isTrained && svc.varCount===2,'SVM train');
                assert(svc.predict([4,-1])===7 && svc.predict([-4,1])===2,'SVM predict single');
                var values=svc.predict(x);
                assert(values.length===24 && values[0]===2 && values[23]===7,'SVM predict Mat');
                var error=svc.calcError(td,false);keep(error.responses);
                assert(error.error===0 && error.responses.rows===24,'SVM calcError');
                var df=svc.getDecisionFunction();keep(df.alpha);keep(df.svidx);
                assert(!df.alpha.empty && !df.svidx.empty && isFinite(df.rho) &&
                       keep(svc.getSupportVectors()).cols===2,'SVM decision function');
                rejects(function () {svc.predict([1]);},'SVM rejects wrong width');
                rejects(function () {new cv.TrainData(x,cv.ml.ROW_SAMPLE,y,[2]);},'TrainData rejects bad index');
                var path=modelFiles[0];
                svc.save(path);
                var loaded=model();loaded.load(path);
                assert(loaded.isTrained && loaded.predict([5,-1])===7,'SVM load');
                var grid=new cv.ParamGrid(cv.ml.SVM.C);
                assert(grid.minVal>0 && grid.maxVal>grid.minVal && grid.logStep>1,'ParamGrid default');
                var auto=model();auto.setParams(1,0,0,1,0,0,cv.ml.SVM.LINEAR);
                assert(auto.trainAuto(td,3,new cv.ParamGrid(0.5,4,2)) && auto.predict([-3,1])===2,'SVM trainAuto');
                var raw=model({kernelType:cv.ml.SVM.LINEAR});
                assert(raw.train(x,cv.ml.ROW_SAMPLE,y) && raw.predict([7,-1])===7,'SVM train raw');
                var xx=keep(new cv.Mat([[-4,-3,-2,2,3,4],[1,1,1,1,1,1]],cv.CV_32F));
                var yy=keep(new cv.Mat([[2,2,2,7,7,7]],cv.CV_32S));
                var subset=new cv.TrainData(xx,cv.ml.COL_SAMPLE,yy,[0],[0,1,4,5]);
                assert(raw.train(subset) && raw.varCount===1 && raw.predict([3])===7 &&
                    raw.calcError(subset,false).error===0,'SVM column samples and subset');
                var reg=model({svmType:cv.ml.SVM.EPS_SVR,kernelType:cv.ml.SVM.LINEAR,c:10,p:0.01});
                var yyNum=keep(new cv.Mat([[-8,-6,-4,4,6,8]],cv.CV_32F));
                assert(reg.train(xx,cv.ml.COL_SAMPLE,yyNum) && Math.abs(reg.predict([3,1])-6)<0.1,'SVM regression');
                raw.release();
                rejects(function () {raw.predict(x);},'SVM closed');
            } finally {
                while (models.length) models.pop().release();
                while (mats.length) mats.pop().release();
            }
        })();

        (function () {
            var resources=[];
            function keep(v) {resources.push(v);return v;}
            function rejects(fn,key) {
                var bad=false;
                try {fn();} catch (e) {bad=true;}
                assert(bad,key);
            }
            try {
                var img=keep(new cv.Mat(192,192,cv.CV_8UC1,0));
                for (var y=0;y<5;y++) for (var x=0;x<5;x++)
                    img.drawCircle(new cv.Point2(30+x*33,30+y*33),5+(x+y)%6,255,-1);
                var agast=keep(new cv.AGASTDetector({threshold:12}));
                assert(agast instanceof cv.KeyPointDetector && agast.detect(img).length>0,'AGAST keypoints');
                var mser=keep(new cv.MSERDetector(5,32,800)), regions=mser.detectRegions(img);
                assert(regions.msers.length>0 && regions.msers[0][0] instanceof cv.Point2 &&
                    regions.bboxes.length===regions.msers.length && regions.bboxes[0].width>0,'MSER regions');
                [new cv.BRISKDetector(),new cv.KAZEDetector(),new cv.AKAZEDetector()].forEach(function (d,i) {
                    keep(d);
                    var keys=d.detect(img);
                    assert(d instanceof cv.FeatureDetector && keys.length>0 && keys[0] instanceof cv.KeyPoint,
                           'feature keys '+i);
                    var desc=keep(d.compute(img,keys));
                    assert(desc.rows>0 && desc.cols===[64,64,61][i],'feature descriptors '+i);
                    rejects(function () {d.compute(img,[new cv.KeyPoint(new cv.Point2(0,0),1)]);},
                            'foreign key rejected '+i);
                });
                var patch=keep(new cv.Mat(128,64,cv.CV_8UC1,0));
                patch.drawCircle(new cv.Point2(32,64),18,255,-1);
                var hog=keep(new cv.HOGDescriptor());
                var descriptor=hog.compute(patch);
                assert(descriptor.length===3780 && descriptor.some(function (n) {return n>0;}),'HOG descriptor');
                var grads=hog.computeGradient(patch);
                keep(grads.grad);keep(grads.angleOfs);
                assert(grads.grad.rows===128 && grads.grad.channels===2 && grads.angleOfs.cols===64 &&
                    grads.angleOfs.channels===2,'HOG gradient');
                rejects(function () {hog.detect(patch);},'HOG missing weights');
                rejects(function () {hog.setSVMDetector([1,2]);},'HOG invalid weights');
                var people=hog.getDefaultPeopleDetector();
                assert(people.length===3781 && hog.getDaimlerPeopleDetector().length===1981,'HOG people models');
                hog.setSVMDetector(people);
                var roi=new cv.DetectionROI();
                roi.locations.push(new cv.Point2(0,0));
                var hit=hog.detectROI(patch,roi.locations,-1000);
                assert(hog.checkDetectorSize() && hit.foundLocations.length===1 &&
                    hit.confidences.length===1 && isFinite(hit.confidences[0]),'HOG ROI');
                assert(hog.detect(patch,-1000).weights.length===1,'HOG detect');
                assert(hog.detectMultiScale(patch,-1000,undefined,undefined,1.05,0).foundLocations.length===1,
                       'HOG multi');
                assert(hog.detectMultiScaleROI(patch,-1000,0).length===1,'HOG multi ROI');
                var box=new cv.Rect(0,0,64,128);
                assert(hog.groupRectangles([box,box],[1,2],1,0.2).length===1,'HOG group');
                var path=modelFiles[1];
                hog.save(path);
                var restored=keep(new cv.HOGDescriptor(new cv.Size(48,96)));
                restored.load(path);
                assert(restored.winSize.width===64 &&
                    Math.abs(restored.detectROI(patch,roi.locations,-1000).confidences[0]-hit.confidences[0])<0.001,
                    'HOG model roundtrip');
                restored.release();
                rejects(function () {restored.compute(patch);},'HOG released');
            } finally {
                while(resources.length) resources.pop().release();
            }
        })();

        (function () {
            var constants=Object.keys(cv).filter(function (k) {return /^(HAAR|LBP)_/.test(k);});
            assert(constants.length===22,'model count');
            var positive=typeof cvTestFace==='string';
            var img=positive?cv.imread(cvTestFace):new cv.Mat(160,160,cv.CV_8UC3,[0,0,0]);
            var gray=img.bgrToGray();
            try {
                constants.forEach(function (k) {
                    var m=new cv.CascadeClassifier(cv[k]);
                    try {
                        assert(typeof cv[k]==='string' && cv[k].charAt(0)==='/',k);
                        if(k==='HAAR_FRONTALFACE_DEFAULT'||k==='LBP_FRONTALFACE') {
                            var r=m.detectMultiScale(img,1.1,3,0,new cv.Size(36,36));
                            assert(r.objects.length===r.numDetections.length,k+' counts');
                            if (k==='HAAR_FRONTALFACE_DEFAULT') {
                                assert(positive?r.objects.some(function (b) {return b.x>150 && b.x<300 && b.width>96;}):r.objects.length===0,'face detection');
                                var v=m.detectMultiScaleWithRejectLevels(gray,1.1,3);
                                assert((!positive || v.objects.length>0) && v.objects.length===v.rejectLevels.length && v.objects.length===v.levelWeights.length,'weights');
                                var bad=false;
                                try {m.detectMultiScale(gray,1);} catch(e){bad=true;}
                                assert(bad,'reject bad scale');
                                var big=new cv.Mat(1080,1920,cv.CV_8UC1,0);
                                bad=false;
                                try {m.detectMultiScale(big,1.01);} catch(e){bad=String(e).indexOf('pyramid')>=0;}
                                finally {big.release();}
                                assert(bad,'bound pyramid');
                            }
                        }
                    } finally {m.release();}
                });
            } finally {gray.release();img.release();}
        })();

        (function () {
            function frame(shift) {
                var data=[];
                for(var y=0;y<120;y++) {
                    var row=[];
                    for(var x=0;x<160;x++) {
                        var dx=x-56-shift,dy=y-40;
                        var fg=dx>=0 && dy>=0 && dx<36 && dy<36;
                        var v=fg?60+((dx*37+dy*53+dx*dy*19)%196):(x*7+y*13)%31;
                        row.push(v);
                    }
                    data.push(row);
                }
                return new cv.Mat(data,cv.CV_8UC1);
            }
            function rejects(fn,key) {
                var failed=false;
                try {fn();} catch(e) {failed=true;}
                assert(failed,key);
            }
            var initial=frame(0), next=frame(2), box=new cv.Rect(56,40,36,36);
            var tiny=new cv.Mat(16,16,cv.CV_8UC1,0);
            try {
                var kp=new cv.TrackerKCFParams(), bp=new cv.TrackerBoostingParams();
                assert(kp.sigma>0 && typeof kp.resize==='boolean' && kp.max_patch_size>0,'TrackerKCF defaults');
                assert(bp.featureSetNumFeatures===bp.numClassifiers*10+bp.iterationInit,'Boosting defaults');
                rejects(function () {new cv.TrackerTLD().init(tiny,new cv.Rect(0,0,16,16));},'TLD no background');
                rejects(function () {new cv.TrackerBoosting({featureSetNumFeatures:1}).init(initial,box);},'Boosting bad feature count');
                rejects(function () {new cv.TrackerKCF({desc_pca:0,desc_npca:0}).init(initial,box);},'KCF no descriptors');
                var trackers=[
                    new cv.TrackerKCF(kp),
                    new cv.TrackerMedianFlow(8),
                    new cv.TrackerBoosting(bp),
                    new cv.TrackerTLD()
                ];
                var names=['KCF','MedianFlow','Boosting','TLD'];
                trackers.forEach(function (tracker,i) {
                    try {
                        assert(tracker.init(initial,box)===true,names[i]+' init');
                        rejects(function () {tracker.update(tiny);},names[i]+' bad size');
                        var found=tracker.update(i===0 || i===1 ? next : initial);
                        assert(found.width>0 && found.height>0 && Math.abs(found.x-box.x)<12 &&
                            Math.abs(found.y-box.y)<12,names[i]+' update');
                        if (i===1) assert(found.x>box.x,'MedianFlow moved');
                    } finally {tracker.clear();}
                    rejects(function () {tracker.update(initial);},names[i]+' cleared');
                });
                var multi=new cv.MultiTracker();
                try {
                    assert(multi.addKCF(initial,box) && multi.addMEDIANFLOW(initial,box),'MultiTracker add');
                    assert(multi.update(next).length===2,'MultiTracker update');
                } finally {multi.clear();}
            } finally { initial.release();next.release();tiny.release(); }
        })();

        (function () {
            var resources=[];
            function keep(v) {resources.push(v);return v;}
            function rejects(fn,key) {
                var bad=false;
                try {fn();} catch (e) {bad=true;}
                assert(bad,key);
            }
            function check(detector,kind) {
                keep(detector);
                var img=detector.image;
                rejects(function () {return detector.labels;},kind+' requires iterate');
                detector.iterate(2);
                var labels=keep(detector.labels), contour=keep(detector.labelContourMask);
                var n=detector.numCalculatedSuperpixels, mm=labels.minMaxLoc();
                assert(labels.rows===img.rows && labels.cols===img.cols && labels.type===cv.CV_32S,
                    kind+' labels shape');
                assert(n>1 && mm.minVal>=0 && mm.maxVal<n && mm.maxVal>mm.minVal,kind+' label IDs');
                assert(contour.type===cv.CV_8UC1 && contour.rows===img.rows && contour.cols===img.cols &&
                    contour.countNonZero()>0,kind+' contour mask');
                detector.iterate(1);
                detector.release();
                assert(labels.minMaxLoc().maxVal===mm.maxVal && !img.empty,kind+' independent snapshots');
                rejects(function () {detector.iterate(1);},kind+' release');
            }
            try {
                var img=keep(new cv.Mat(96,128,cv.CV_8UC3,[15,20,60]));
                img.drawCircle(new cv.Point2(64,48),26,[130,240,60],-1);
                check(new cv.SuperpixelSLIC(img),'SLICO');
                check(new cv.SuperpixelSLIC(img,cv.SLIC,12,8),'SLIC');
                check(new cv.SuperpixelLSC(img,12,0.075),'LSC');
                check(new cv.SuperpixelSEEDS(img,48,3,2,5,true),'SEEDS');
                rejects(function () {new cv.SuperpixelLSC(img,0);},'LSC invalid regionSize');
                rejects(function () {new cv.SuperpixelSLIC(img,999);},'SLIC invalid algorithm');
                rejects(function () {new cv.SuperpixelSEEDS(img,12288,4);},'SEEDS excessive grid density');
            } finally {
                while (resources.length) resources.pop().release();
            }
        })();

        (function () {
            var bgr=new cv.Mat(128,192,cv.CV_8UC3,[24,156,255]);
            var gray=new cv.Mat(80,152,cv.CV_32FC1,0.5);
            var bad=new cv.Mat(6,8,cv.CV_8UC2,[0,1]);
            function rejects(fn,key) {
                var rejected=false;
                try {fn();} catch (e) {rejected=true;}
                assert(rejected,key);
            }
            try {
                assert(typeof cv.imshowWait==='function','imshowWait exported');
                rejects(function () {cv.imshow('',bgr);},'empty HighGUI name rejected');
                // Missing overlay permission must fail the probe, never be skipped.
                cv.imshow('OpenCV BGR',bgr);
                cv.moveWindow('OpenCV BGR',32,148);
                rejects(function () {cv.imshow('OpenCV BGR',bad);},'reject unsupported 2-channel image');
                cv.imshow('OpenCV Gray',gray);
                cv.moveWindow('OpenCV Gray',32,510);
                assert(cv.waitKeyEx(480)===-1,'waitKeyEx timeout');
                cv.imshow('OpenCV BGR',gray);
                cv.destroyWindow('OpenCV BGR');
                rejects(function () {cv.moveWindow('OpenCV BGR',0,0);},'destroy one window');
                cv.moveWindow('OpenCV Gray',40,220);
                assert(cv.waitKey(100)===-1,'waitKey timeout');
                cv.destroyAllWindows();
                rejects(function () {cv.moveWindow('OpenCV Gray',0,0);},'destroy all windows');
                assert(cv.waitKey()===-1,'no windows left');
            } finally {
                cv.destroyAllWindows();
                bgr.release(); gray.release(); bad.release();
            }
        })();

    } finally {modelFiles.forEach(remove);}
    console.log('OPENCV_LEGACY_PASS '+JSON.stringify(passed));
})();
