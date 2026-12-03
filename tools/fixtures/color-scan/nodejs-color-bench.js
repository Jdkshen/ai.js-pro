"nodejs";
// Run via MCP run_script with engine="nodejs" and this entire self-contained file as source.
const ENGINE='nodejs';
const images=require('images'), nativeImage=require('image');
const Bitmap=$java.findClass('android.graphics.Bitmap');
const BitmapConfig=$java.findClass('android.graphics.Bitmap$Config');
const BitmapCompressFormat=$java.findClass('android.graphics.Bitmap$CompressFormat');
const JavaFile=$java.findClass('java.io.File'), FileOutputStream=$java.findClass('java.io.FileOutputStream');
const GlobalContext=$java.findClass('com.stardust.app.GlobalAppContext');
const NativeSearch=$java.findClass('com.stardust.autojs.core.image.NativeColorSearch');
const ScreenMetrics=$java.findClass('com.stardust.util.ScreenMetrics');

// Fixtures use only self-created pixels. No screenshot, permission request or network.
function ColorBenchCore(api, frame, engine, nativeSearch, screenMetrics, setMetrics) {
    var warmup = 6, samples = 31;
    var report = {engine: engine, ok: false, width: 1920, height: 1080, warmup: warmup,
        samples: samples, checks: [], timings: [], checksum: 0,
        includes: 'Full JS API call: normalization, bridge, Bitmap/Mat readback, native scan, response decoding and result allocation',
        excludes: 'Bitmap construction, PNG encode/decode, native class loading, fixture checks',
        capture: 'No screenshot APIs called; fast-capture non-unit logical scaling is not exercised',
        coordinatePolicy: engine === 'rhino' ? 'Legacy explicit ROI applies ScreenMetrics once; no ROI returns image coordinates' :
            engine === 'quickjs' ? 'NativeFrame logical coordinates; this PNG has unit physical/logical scale' : 'Absolute image coordinates'};
    var now = typeof performance === 'object' && typeof performance.now === 'function'
        ? function () { return Number(performance.now()); }
        : function () { return Number(java.lang.System.nanoTime()) / 1000000; };
    function assert(value, name) { if (!value) throw new Error(name); report.checks.push(name); }
    function xy(point) { return point == null ? null : [Number(point.x), Number(point.y)]; }
    function flat(value) { var result = []; for (var i = 0; i < value.length; i++) result.push(Number(value[i])); return result; }
    function pointFlat(value) { var result = []; for (var i = 0; i < value.length; i++) result.push(Number(value[i].x), Number(value[i].y)); return result; }
    function same(a, b, name) { assert(JSON.stringify(a) === JSON.stringify(b), name + ' actual=' + JSON.stringify(a)); }
    function percentile(values, p) { return values[Math.max(0, Math.ceil(values.length * p) - 1)]; }
    function rounded(value) { return Math.round(value * 10000) / 10000; }
    function timed(name, fn) {
        var i, value, measurements = [];
        for (i = 0; i < warmup; i++) value = fn();
        for (i = 0; i < samples; i++) {
            var start = now(); value = fn(); var elapsed = now() - start;
            measurements.push(elapsed);
            report.checksum += value == null ? 0 : typeof value.length === 'number' ? Number(value.length) : Number(value.x) + Number(value.y);
        }
        measurements.sort(function (a, b) { return a - b; });
        report.timings.push({name: name, medianMs: rounded(percentile(measurements, 0.5)),
            p95Ms: rounded(percentile(measurements, 0.95)), minMs: rounded(measurements[0]),
            maxMs: rounded(measurements[measurements.length - 1]), rawMs: measurements.map(rounded)});
    }
    var p1 = [320, 240], p2 = [1600, 900];
    var first = '#c04020';
    var paths = [[-3, 0, '#1020a0'], [0, 4, '#30a060'], [5, -2, '#9090d0']];
    var packedPaths = [[-3, 0, 0xff1020a0 | 0], [0, 4, 0xff30a060 | 0], [5, -2, 0xff9090d0 | 0]];
    var roi = [320, 240, 1, 1];
    try {
        assert(nativeSearch.isNativeAvailable() === true, 'nativeAvailable=true (JNI one-pixel probe succeeded)');
        report.nativeAvailable = true;
        assert(typeof api.findMultiColorsAll === 'function' && typeof api.findMultiColorsAllPacked === 'function', 'new all and packed functions present');
        if (setMetrics) setMetrics(0, 0);
        var point = api.findMultiColors(frame, first, paths, {threshold: 4});
        var all = api.findMultiColorsAll(frame, first, paths, {threshold: 4});
        var packed = api.findMultiColorsAllPacked(frame, first, paths, {threshold: 4});
        same(xy(point), p1, 'first is original base coordinate');
        same(pointFlat(all), p1.concat(p2), 'all has exactly two known anchors in row-major order');
        same(flat(packed), p1.concat(p2), 'packed equals all');
        same(xy(point), xy(all[0]), 'first equals all[0]');
        same(pointFlat(api.findMultiColorsAll(frame, first, paths)), p1.concat(p2), 'default threshold is 4');
        same(pointFlat(api.findMultiColorsAll(frame, 0xffc04020 | 0, packedPaths, {threshold: 4})), p1.concat(p2), 'string and signed packed colors agree');
        same(pointFlat(api.findMultiColorsAll(frame, 0x00c04020, [[-3,0,0x001020a0],[0,4,0x0030a060],[5,-2,0x009090d0]], {threshold: 4})), p1.concat(p2), 'color alpha is ignored');
        same(pointFlat(api.findMultiColorsAll(frame, first, paths, {threshold: 0})), p1, 'threshold 0 excludes second anchor with channel delta 4');
        same(pointFlat(api.findMultiColorsAll(frame, first, paths, {threshold: 3})), p1, 'threshold 3 excludes channel delta 4');
        same(pointFlat(api.findMultiColorsAll(frame, first, paths, {threshold: 4, max: 1})), p1, 'max=1 truncates to first match');
        same(xy(api.findMultiColors(frame, first, paths, {threshold: 4, region: roi})), p1, 'negative/positive offsets may be outside one-pixel ROI');
        same(pointFlat(api.findMultiColorsAll(frame, first, paths, {threshold: 4, region: roi})), p1, 'all uses the same ROI halo policy');
        same(flat(api.findMultiColorsAllPacked(frame, first, paths, {threshold: 4, region: roi})), p1, 'packed uses the same ROI halo policy');
        var boundaryPaths = [[-3, 0, '#304050'], [0, -2, '#304050']];
        var expectedBoundary = [3,2,4,2,5,2];
        same(pointFlat(api.findMultiColorsAll(frame, '#304050', boundaryPaths, {threshold:0,region:[0,0,10,10],max:3})), expectedBoundary, 'negative offsets clip against full frame, retaining row-major order');
        same(xy(api.findMultiColors(frame, '#304050', boundaryPaths, {threshold:0,region:[0,0,10,10]})), [3,2], 'first agrees at negative-offset frame boundary');
        same(pointFlat(api.findMultiColorsAll(frame, '#304050', [], {threshold:0,max:17})),
            [0,0,1,0,2,0,3,0,4,0,5,0,6,0,7,0,8,0,9,0,10,0,11,0,12,0,13,0,14,0,15,0,16,0], 'empty paths reduce to first-color scan and max truncates dense output');
        same(flat(api.findMultiColorsAllPacked(frame, first, [[2147483647,0,'#1020a0']], {threshold:4})), [], 'out-of-frame extreme positive offset cannot match');
        if (setMetrics) {
            try {
                setMetrics(1000, 2000);
                var expected = p1;
                if (engine === 'rhino') {
                    var dw = Number(screenMetrics.getDeviceScreenWidth()), dh = Number(screenMetrics.getDeviceScreenHeight());
                    expected = dw > 0 && dh > 0 ? [Math.floor(p1[0] * dw / 1000), Math.floor(p1[1] * dh / 2000)] : p1;
                    report.screenMetricsDevice = [dw, dh];
                }
                same(xy(api.findMultiColors(frame, first, paths, {threshold:4,region:roi})), expected, 'explicit ROI follows engine coordinate policy after nonuniform design metrics');
                same(pointFlat(api.findMultiColorsAll(frame, first, paths, {threshold:4,region:roi})), expected, 'all applies coordinate transform once');
                same(flat(api.findMultiColorsAllPacked(frame, first, paths, {threshold:4,region:roi})), expected, 'packed applies coordinate transform once');
                same(xy(api.findMultiColors(frame, first, paths, {threshold:4})), p1, 'full PNG frame retains image coordinates');
            } finally { setMetrics(0, 0); }
        }
        timed('first-full-two-known', function () { return api.findMultiColors(frame, first, paths, {threshold:4}); });
        timed('all-full-two-known', function () { return api.findMultiColorsAll(frame, first, paths, {threshold:4}); });
        timed('packed-full-two-known', function () { return api.findMultiColorsAllPacked(frame, first, paths, {threshold:4}); });
        timed('first-one-pixel-roi-negative-halo', function () { return api.findMultiColors(frame, first, paths, {threshold:4,region:roi}); });
        timed('all-one-pixel-roi-negative-halo', function () { return api.findMultiColorsAll(frame, first, paths, {threshold:4,region:roi}); });
        timed('packed-one-pixel-roi-negative-halo', function () { return api.findMultiColorsAllPacked(frame, first, paths, {threshold:4,region:roi}); });
        timed('first-miss-full', function () { return api.findMultiColors(frame, '#ffffff', paths, {threshold:0}); });
        timed('all-dense-max1000', function () { return api.findMultiColorsAll(frame, '#304050', [], {threshold:0,max:1000}); });
        timed('packed-dense-max1000', function () { return api.findMultiColorsAllPacked(frame, '#304050', [], {threshold:0,max:1000}); });
        var clocks = [];
        for (var c = 0; c < 31; c++) { var t0 = now(); clocks.push(now() - t0); }
        clocks.sort(function (a,b) { return a-b; });
        report.clockPairMedianMs = rounded(clocks[15]);
        report.ok = true;
        return report;
    } catch (error) {
        report.error = String(error) + '\n' + String(error && error.stack || '');
        throw {colorBenchReport: report, cause: error};
    }
}

function PopulateColorBenchBitmap(bitmap) {
    bitmap.eraseColor(0xff304050 | 0);
    var actualBackground = Number(bitmap.getPixel(0,0)) | 0;
    if (actualBackground !== (0xff304050 | 0)) throw new Error('Fixture Bitmap background mismatch: expected=ff304050 actual=' + (actualBackground >>> 0).toString(16));
    var origins = [[320,240],[1600,900]];
    for (var i=0;i<origins.length;i++) {
        var x=origins[i][0],y=origins[i][1];
        bitmap.setPixel(x,y,(i===0?0xffc04020:0xffc04420)|0);
        bitmap.setPixel(x-3,y,0xff1020a0|0);
        bitmap.setPixel(x,y+4,(i===0?0xff30a060:0xff30a064)|0);
        bitmap.setPixel(x+5,y-2,0xff9090d0|0);
    }
}

(async function () {
    let bitmap=null,stream=null,file=null,frame=null,result=null;
    try {
        file=JavaFile.createTempFile('color-bench-nodejs-', '.png', GlobalContext.get().getCacheDir());
        bitmap=Bitmap.createBitmap(1920,1080,BitmapConfig.ARGB_8888);
        PopulateColorBenchBitmap(bitmap);
        stream=new FileOutputStream(file);
        if(bitmap.compress(BitmapCompressFormat.PNG,100,stream)!==true)throw new Error('PNG compression returned false');
        stream.close();stream=null;
        frame=await nativeImage.readImage(String(file.getAbsolutePath()));
        result=ColorBenchCore(images,frame,ENGINE,NativeSearch,ScreenMetrics,null);
        const first='#c04020',paths=[[-3,0,'#1020a0'],[0,4,'#30a060'],[5,-2,'#9090d0']];
        const asyncAll=await nativeImage.findMultiColorsAll(frame,first,paths,{threshold:4});
        const asyncPacked=await nativeImage.findMultiColorsAllPacked(frame,first,paths,{threshold:4});
        const coords=asyncAll.flatMap(p=>[p.x,p.y]);
        if(JSON.stringify(coords)!=='[320,240,1600,900]'||JSON.stringify(asyncPacked)!=='[320,240,1600,900]')throw new Error('Node Promise all/packed disagree with synchronous images facade');
        result.checks.push('Node original image module Promise all/packed agree with synchronous images facade');
        for(const entry of [['promise-all-full-two-known',()=>nativeImage.findMultiColorsAll(frame,first,paths,{threshold:4})],
            ['promise-packed-full-two-known',()=>nativeImage.findMultiColorsAllPacked(frame,first,paths,{threshold:4})]]){
            for(let i=0;i<result.warmup;i++)await entry[1]();
            const times=[];
            for(let i=0;i<result.samples;i++){
                const start=performance.now(),value=await entry[1]();times.push(performance.now()-start);result.checksum+=value.length;
            }
            times.sort((a,b)=>a-b);
            const round=n=>Math.round(n*10000)/10000;
            result.timings.push({name:entry[0],medianMs:round(times[Math.ceil(times.length*.5)-1]),
                p95Ms:round(times[Math.ceil(times.length*.95)-1]),minMs:round(times[0]),maxMs:round(times[times.length-1]),rawMs:times.map(round)});
        }
    } catch(error) {
        result=error.colorBenchReport||{engine:ENGINE,ok:false,stage:'bitmap/setup-or-Promise',error:String(error) + '\n' + String(error && error.stack || '')};
        result.ok=false;
    } finally {
        var cleanup={streamClosed:stream===null,frameRecycled:frame===null,bitmapRecycled:bitmap===null,tempRemoved:file===null,errors:[]};
        if(stream)try{stream.close();cleanup.streamClosed=true;}catch(e){cleanup.errors.push('stream: '+String(e));}
        if(frame)try{frame.recycle();cleanup.frameRecycled=true;}catch(e){cleanup.errors.push('frame: '+String(e));}
        if(bitmap)try{bitmap.recycle();cleanup.bitmapRecycled=bitmap.isRecycled()===true;}catch(e){cleanup.errors.push('bitmap: '+String(e));}
        if(file)try{cleanup.tempRemoved=file.delete()===true||file.exists()===false;}catch(e){cleanup.errors.push('temp: '+String(e));}
        if(result){result.cleanup=cleanup;if(cleanup.errors.length||!cleanup.streamClosed||!cleanup.frameRecycled||!cleanup.bitmapRecycled||!cleanup.tempRemoved)result.ok=false;}
    }
    console.log('COLOR_BENCH_RESULT '+JSON.stringify(result));
    if(!result||!result.ok)process.exitCode=1;
})().catch(error=>{console.error('COLOR_BENCH_RESULT '+JSON.stringify({engine:ENGINE,ok:false,error:String(error) + '\n' + String(error && error.stack || '')}));process.exitCode=1;});
