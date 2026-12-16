// Run as a standalone script in each engine on Android with the OpenCV runtime.
(function () {
    'use strict';
    var node = typeof __ajsBuiltinModules === 'object';
    var cv = node ? require('@autojs/opencv') : opencv;
    var passed = [];
    function assert(value, name) {
        if (!value) throw new Error('Failed ' + name + ' after ' + passed.join(','));
        passed.push(name);
    }

    (function extra() {
        var owned=[];
        function keep(v){owned.push(v);return v;}
        var x=new cv.Point2(20,20),white=[255,255,255],red=[0,0,255];
        try {
            var a=keep(new cv.Mat(48,48,cv.CV_8UC3,white)),b=keep(a.copy());
            var mask=keep(new cv.Mat(48,48,cv.CV_8UC1,0));
            mask.drawCircle(x,4,255,-1);
            b.drawCircle(x,4,[0,0,0],-1);
            var fixed=keep(cv.inpaint(b,mask,4,cv.INPAINT_TELEA));
            assert(fixed.atRaw(20,20)[0]>235 && b.atRaw(20,20)[0]===0,'inpaint preserves source');
            assert(keep(cv.fastNlMeansDenoisingColored(a)).atRaw(20,20)[1]>248,'denoise');
            var big=keep(new cv.Mat(96,96,cv.CV_8UC3,[24,24,24]));
            assert(keep(cv.seamlessClone(b,big,mask,new cv.Point2(48,48),cv.NORMAL_CLONE)).rows===96,'clone');
            var blobs=new cv.SimpleBlobDetectorParams();
            blobs.minArea=10;blobs.filterByConvexity=false;
            var grey=keep(new cv.Mat(96,96,cv.CV_8UC1,255));
            grey.drawCircle(x,7,0,-1);
            var keys=new cv.SimpleBlobDetector(blobs).detect(grey);
            assert(keys.length===1 && Math.abs(keys[0].pt.x-20)<1,'blob');
            var kp=keep(cv.drawKeyPoints(grey,keys));
            assert(kp.channels===3 && kp.cols===96,'draw keys');
            var pair=keep(cv.drawMatches(grey,grey,keys,keys,[new cv.DescriptorMatch(0,0,0)]));
            assert(pair.cols===192,'draw matches');
            var p=[new cv.Point2(0,0),new cv.Point2(0,2),new cv.Point2(30,30),new cv.Point2(32,32)];
            var groups=cv.kmeans(p,2,2,new cv.TermCriteria(3,30,0.01),cv.KMEANS_PP_CENTERS);
            assert(groups.labels.length===4 && groups.labels[0]===groups.labels[1] && groups.labels[1]!==groups.labels[2] &&
                   groups.centers[groups.labels[0]].y===1,'kmeans');
            assert(cv.partition(p,function (a,b){return Math.abs(a.y-b.y)<4;}).numLabels===2,'partition');
            var target=new cv.Rect(2,3,24,24);
            cv.drawDetection(a,target,{color:red,thickness:2});
            assert(a.atRaw(3,2)[0]===0,'detection');
            cv.drawTextBox(a,{x:1,y:1},[{text:'A',color:white}],0.8);
            assert(a.atRaw(2,2)[1]<100,'text box');
            var hist=keep(new cv.Mat([[2],[4],[3]],cv.CV_32FC1));
            cv.plot1DHist(hist,b,red);
            assert(b.atRaw(0,24)[0]===0,'plot');
            ['KNN','MOG2'].forEach(function(name){
                var model=new cv['BackgroundSubtractor'+name](16,32,false);
                try {
                    for (var i=0;i<12;i++) keep(model.apply(grey));
                    assert(keep(model.apply(grey,0)).countNonZero()===0,name+' learns static frame');
                } finally {model.release();}
            });
        } finally {owned.forEach(function (m) {m.release();});}
    })();

    (function contour() {
        var box=new cv.Contour([[2,2],[12,2],new cv.Point2(12,12),[2,12]]);
        assert(box.area===100 && box.numPoints===4 && box.isConvex,'contour area');
        assert(box.arcLength(true)===40 && box.arcLength(false)===30,'contour perimeter');
        assert(box.boundingRect().width===11 && box.getPoints()[1].x===12,'contour bounds');
        assert(box.pointPolygonTest(new cv.Point2(7,7))===1 &&
            box.pointPolygonTest(new cv.Point2(2,2))===0 &&
            box.pointPolygonTest(new cv.Point2(0,0))===-1,'contour contains');
        var approx=box.approxPolyDPContour(0.1,true);
        assert(approx.numPoints===4 && approx.matchShapes(box,cv.CV_CONTOURS_MATCH_I1)<1e-6,'approxPolyDP & matchShapes');
        var notch=new cv.Contour([[0,0],[12,0],[12,12],[6,6],[0,12]]);
        var defects=notch.convexityDefects(notch.convexHullIndices());
        assert(!notch.isConvex && notch.convexHull().area===144 && defects.length===1 && defects[0].at(2)===3,'convexity');
        var ellipse=new cv.Contour([[10,0],[16,2],[20,5],[16,8],[10,10],[4,8],[0,5],[4,2]]).fitEllipse();
        assert(ellipse instanceof cv.RotatedRect && Math.abs(ellipse.center.x-10)<0.01,'fitEllipse');
        var rot=box.minAreaRect(),circle=box.minEnclosingCircle();
        assert(Math.abs(rot.size.width*rot.size.height-100)<0.01 && Math.abs(circle.radius-Math.sqrt(50))<0.01 &&
            box.minEnclosingTriangle().length===3,'enclosing geometry');
        var m=box.moments(),hu=m.huMoments();
        assert(m instanceof cv.Moments && m.m00===100 && m.m10===700 && hu.length===7 &&
            Math.abs(hu[0]-1/6)<1e-6,'contour moments');
        var img=new cv.Mat(20,20,cv.CV_8UC1,0),dest=new cv.Mat(20,20,cv.CV_8UC1,0),found;
        try {
            img.drawContours([box],new cv.Vec3(255,0,0),-1,0,new cv.Point2(1,1),cv.LINE_8,-1);
            assert(img.at(3,3)===255 && img.at(2,2)===0 && img.moments().m00===121*255 &&
                img.moments(true).m00===121,'drawContours & raster moments');
            img.drawContours([new cv.Contour([[6,6],[10,6],[10,10],[6,10]])],0,-1,0,null,8,-1);
            found=img.findContours(cv.RETR_TREE,cv.CHAIN_APPROX_SIMPLE,new cv.Point2(1,0));
            assert(found.length===2 && found[1].hierarchy.at(3)===0 && found[0].hierarchy.at(2)===1,'contour hierarchy');
            assert(found[0].numPoints===4 && found[1].numPoints===8,'OpenCV 5 vector lengths');
            dest.drawContours(found,255,0,0,null,8,-1);
            assert(dest.at(8,8)===255,'maxLevel=0');
            dest.setTo(0);
            dest.drawContours(found,255,0,1,null,8,-1);
            assert(dest.at(8,8)===0 && dest.at(3,4)===255,'maxLevel=1');
            dest.setTo(0);
            dest.drawContours([box],255,-1,0,null,8,-1,1);
            assert(dest.at(1,1)===255 && dest.at(9,9)===0,'fixed-point drawing');
        } finally {img.release();dest.release();}
        assert(found[0].area===100 && found[0].boundingRect().x===4,'detached contour');
    })();

    (function geometry() {
        var mats=[];
        function own(m) { mats.push(m);return m; }
        function near(a,b) { return Math.abs(a-b)<0.001; }
        try {
            var V=cv.Vec3, P=cv.Point3, zero=new V(0,0,0), eye=new V(0,0,5);
            var K=own(new cv.Mat([[320,0,160],[0,320,120],[0,0,1]],cv.CV_64F));
            var X=[new P(-1,-1,0),new P(1,-0.7,1.4),new P(0,1,0.3),new P(1,1,2),
                new P(1,0,0.5),new P(-1,1,0.7),new P(0,-1,2.1),new P(0.5,1,1.5),
                new P(-1,0,1.1),new P(-0.7,0.5,0),new P(0,0,0.8),new P(0.5,-0.5,0.2)];
            var projection=cv.projectPoints(X,[],zero,eye,K,[]);
            var a=projection.imagePoints;
            own(projection.jacobian);
            assert(a.length===X.length && near(a[0].x,96) && near(a[0].y,56) &&
                    projection.jacobian.rows===2*X.length,'projectPoints');
            var second=cv.projectPoints(X,zero,new V(0.6,0,5),K,[0,0,0,0]),b=second.imagePoints;
            own(second.jacobian);
            var dist=own(new cv.Mat(1,5,cv.CV_64F,0)),normalized=cv.undistortPoints(a,K,dist);
            assert(near(normalized[0].x,-0.2) && near(normalized[0].y,-0.2),'undistortPoints');
            var pose=cv.solvePnP(X,a,K,[],false,cv.SOLVEPNP_ITERATIVE);
            assert(pose.returnValue && near(pose.tvec.z,5) && near(pose.rvec.y,0),'solvePnP');
            var robust=cv.solvePnP(X,a,K,[],false,100,2,0.99,cv.SOLVEPNP_EPNP);
            assert(robust.returnValue && near(robust.tvec.z,5) && robust.inliers.length===X.length,'solvePnPRansac');
            var tri=cv.solveP3P(X.slice(0,3),a.slice(0,3),K,[],cv.SOLVEPNP_AP3P);
            tri.rvecs.forEach(own);tri.tvecs.forEach(own);
            assert(tri.returnValue && tri.rvecs.length===tri.tvecs.length && tri.tvecs.some(function (t) {
                return near(t.at(2,0),5);
            }),'solveP3P');
            var composed=cv.composeRT(zero,eye,zero,new V(1,2,3));
            Object.keys(composed).forEach(function (key) {if(key[0]==='d') own(composed[key]);});
            assert(near(composed.tvec3.x,1) && near(composed.tvec3.z,8) && near(composed.dt3dt2.at(2,2),1),'composeRT');
            var affine=cv.estimateAffine3D(X,X.map(function (p) {return new P(p.x+2,p.y-1,p.z+4);}),0.05,0.99);
            own(affine.out);own(affine.inliers);
            assert(affine.returnValue===1 && affine.out.rows===3 && near(affine.out.at(0,3),2),'estimateAffine3D');
            var F=own(new cv.Mat([[0,0,0],[0,0,-1],[0,1,0]],cv.CV_64F));
            var lines=cv.computeCorrespondEpilines(a,1,F);
            assert(lines.length===a.length && near(Math.abs(lines[0].z),a[0].y),'computeCorrespondEpilines');
            assert(near(cv.sampsonDistance(a[0],b[0],F),0) &&
                    near(cv.sampsonDistance(a[0],new cv.Point2(96,58),F),2),'sampsonDistance');
            var fm=cv.findFundamentalMat(a,b,cv.FM_8POINT);own(fm.F);own(fm.mask);
            assert(fm.F.rows===3 && fm.F.cols===3 && !fm.mask.empty,'findFundamentalMat');
            var center=new cv.Point2(160,120);
            var fit=cv.findEssentialMat(a,b,320,center);own(fit.E);own(fit.mask);
            assert(fit.E.rows===3 && fit.E.cols===3 && !fit.mask.empty,'findEssentialMat');
            var recovered=cv.recoverPose(F,a,b,320,center,fit.mask);own(recovered.R);
            assert(recovered.returnValue>0 && near(Math.abs(recovered.T.x),1) && recovered.R.rows===3,'recoverPose');
            var bounds=new cv.Rect(0,0,100,80),roi=cv.getValidDisparityROI(bounds,bounds,0,16,5);
            assert(roi.x===17 && roi.y===2 && roi.width===81 && roi.height===76,'getValidDisparityROI');
            var bad=false;
            try {cv.solvePnP(X,a.slice(0,2),K,[]);} catch (error) {bad=true;}
            assert(bad,'mismatched pairs should fail');
        } finally {
            mats.forEach(function (m) {m.release();});
        }
    })();

    (function calibration() {
        var mats=[];
        function own(m) { mats.push(m);return m; }
        try {
            var K=own(new cv.Mat([[450,0,159.5],[0,450,119.5],[0,0,1]],cv.CV_64F));
            var second=own(K.copy()),size=new cv.Size(320,240);
            var grid=[], rot=[[0.16,0.05,0.08],[-0.27,0.1,-0.11],[0.32,-0.22,0.04],[0,-0.28,-0.02],[0.18,0.25,-0.02]];
            for (var i=-2;i<=2;i++) for (var j=-3;j<=3;j++) grid.push(new cv.Point3(j*0.3,i*0.35,0));
            var world=[],left=[],right=[];
            rot.forEach(function (r,index) {
                var t=new cv.Vec3(-0.2+0.09*index,0.1,4+index*0.3);
                var a=cv.projectPoints(grid,r,t,K,[]),b=cv.projectPoints(grid,r,new cv.Vec3(t.x+0.35,t.y,t.z),K,[]);
                a.jacobian.release();b.jacobian.release();
                left.push(a.imagePoints);right.push(b.imagePoints);world.push(grid);
            });
            var initial=own(cv.initCameraMatrix2D(world,left,size,1));
            assert(initial.cols===3 && Math.abs(initial.at(0,0)-450)<1,'initCameraMatrix2D');
            var flags=cv.CALIB_FIX_K1|cv.CALIB_FIX_K2|cv.CALIB_FIX_K3|cv.CALIB_ZERO_TANGENT_DIST;
            var mono=cv.calibrateCamera(world,left,size,initial,[],flags);
            assert(mono.returnValue<0.05 && mono.rvecs.length===5 && mono.tvecs.length===5 &&
                mono.distCoeffs.length>=4 && Math.abs(initial.at(0,0)-450)<1,'calibrateCamera');
            var extended=cv.calibrateCameraExtended(world,left,size,initial,[],flags,new cv.TermCriteria(3,20,1e-8));
            own(extended.stdDeviationsIntrinsics);own(extended.stdDeviationsExtrinsics);
            assert(extended.perViewErrors.length===5 && extended.returnValue<0.05 &&
                !extended.stdDeviationsIntrinsics.empty && !extended.stdDeviationsExtrinsics.empty,'calibrateCameraExtended');
            var result=cv.stereoCalibrate(world,left,right,K,[0,0,0,0,0],second,[0,0,0,0,0],size);
            own(result.R);own(result.E);own(result.F);
            assert(result.returnValue<0.05 && result.R.cols===3 && Math.abs(result.T[0].x-0.35)<0.01,'stereoCalibrate');
            var corrected=cv.stereoRectifyUncalibrated(left[0],right[0],result.F,size,5);
            own(corrected.H1);own(corrected.H2);
            assert(corrected.returnValue && corrected.H1.rows===3 && corrected.H2.rows===3,'stereoRectifyUncalibrated');
            var bad=false;
            try {cv.initCameraMatrix2D(world,left.slice(0,2),size);} catch(e) {bad=true;}
            assert(bad,'unequal view count should fail');
        } finally {
            mats.forEach(function (m) {m.release();});
        }
    })();

    (function tracker() {
        var data=new Uint8Array(128*96);
        for (var y=0;y<96;y++) for (var x=0;x<128;x++)
            data[128*y+x]=(x>=44 && x<76 && y>=32 && y<60) ?
                ((Math.floor(x/6)+Math.floor(y/6))%2)*131+121 : (x*17+y*3+(x*y)%51)%64;
        var frame=new cv.Mat(data,96,128,cv.CV_8UC1),other,tracker,multi;
        var box=new cv.Rect(44,32,32,28);
        function rejects(fn,name) {var failed=false;try {fn();} catch(e){failed=true;}assert(failed,name);}
        function check(result) {
            assert(result instanceof cv.Rect && result.width===32 && result.height===28 &&
                Math.abs(result.x-44)<25 && Math.abs(result.y-32)<25,'MIL static object rect');
        }
        try {
            var p=new cv.TrackerMILParams();
            assert(p.featureSetNumFeatures===250 && p.samplerSearchWinSize===25,'MIL native defaults');
            rejects(function () {new cv.TrackerMIL({featureSetNumFeatures:12});},'unsafe classifier size');
            rejects(function () {new cv.TrackerMIL({samplerSearchWinSize:10000});},'oversize MIL grid');
            rejects(function () {new cv.TrackerMIL({samplerInitMaxNegNum:1.5});},'fractional sample count');
            tracker=new cv.TrackerMIL(p);
            rejects(function () {tracker.update(frame);},'MIL uninitialized');
            rejects(function () {tracker.init(frame,new cv.Rect(0,0,1,1));},'MIL tiny box');
            rejects(function () {tracker.init(frame,new cv.Rect(110,30,32,28));},'MIL outside frame');
            rejects(function () {tracker.init(frame,new cv.Rect(0,0,128,96));},'MIL full frame');
            assert(tracker.init(frame,box),'MIL init');
            other=new cv.Mat(64,128,cv.CV_8UC1,0);
            rejects(function () {tracker.update(other);},'MIL changed dimensions');
            check(tracker.update(frame));
            tracker.clear();
            rejects(function () {tracker.update(frame);},'MIL cleared');
            multi=new cv.MultiTracker();
            assert(multi.addKCF(frame,box),'addKCF');
            assert(multi.addMil(frame,box),'addMil');
            var result=multi.update(frame);
            assert(result.length===2,'MultiTracker count');
            check(result[0]);
            check(result[1]);
        } finally {
            if (multi) multi.clear();
            if (tracker) tracker.clear();
            if (other) other.release();
            frame.release();
        }
    })();
    console.log('OPENCV_EXTENDED_PASS '+JSON.stringify(passed));
})();
