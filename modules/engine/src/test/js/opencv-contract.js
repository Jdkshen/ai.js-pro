'use strict';
// Checks loading and wire formats. Real numerical results are asserted by the sibling device probe.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const src = fs.readFileSync(path.resolve(__dirname, '../../main/assets/modules/opencv-api.js'), 'utf8');
const typeName = 'com.stardust.autojs.runtime.api.OpenCvJs';
function harness(engine) {
    const calls = [];
    let initializations = 0;
    let released = 0;
    const host = {
        initialize() { initializations++; },
        create(rows,cols,type,fill) {
            calls.push(['create',rows,cols,type,JSON.parse(fill)]);
            return {rows, cols, type, release() { released++; }};
        },
        info(m) {
            const channels = 1 + (m.type >> 3);
            return JSON.stringify([m.rows,m.cols,m.type&7,channels,2,channels*m.cols,channels,false]);
        },
        putValues(_,row,col,data) { calls.push(['put',row,col,JSON.parse(data)]); },
        transformMat(op,m,b,mask,options) {
            calls.push([op,JSON.parse(options),b,mask]);
            return {...m};
        },
        decode(value,flags,file) {
            calls.push(['decode',value,flags,file]);
            return this.create(2,2,0,'[0]');
        },
        encode(ext,m,flags,file) {
            calls.push(['encode',ext,JSON.parse(flags),file]);
            return 'AAEC/w==';
        },
        write(op,m,b,mask,options) { calls.push([op,JSON.parse(options)]); },
        match(a,b,norm,cross,k) { calls.push(['match',norm,cross,k]);return '[]'; }
    };
    const find = name => { assert.equal(name,typeName);return host; };
    const files = { path:p=>'/app/scripts/'+p };
    const ctx = vm.createContext({files});
    function Rect(x=0,y=0,width=0,height=0) {Object.assign(this,{x,y,width,height});}
    if (engine==='node') {
        ctx.Buffer=Buffer;
        ctx.$autojs={java:{findClass:find}};
        ctx.__ajsBuiltinModules={files,'@autojs/opencv':{Rect}};
    } else if (engine==='quick') {
        ctx.Java={type:find};
        ctx.images={};
        ctx.__aiModernModules={};
    } else {
        ctx.module={exports:{}};
        ctx.Packages={com:{stardust:{autojs:{runtime:{api:{OpenCvJs:host}}}}}};
    }
    vm.runInContext(src,ctx);
    if (engine==='rhino') ctx.module.exports(ctx);
    const cv = ctx.opencv;
    assert.equal(cv,ctx.$opencv);
    if (engine==='quick') assert.equal(cv,ctx.__aiModernModules.opencv);
    if (engine==='node') {
        assert.equal(cv,ctx.__ajsBuiltinModules['@autojs/opencv']);
        assert.equal(cv.Rect,Rect);
    }
    assert.equal(initializations,0);
    assert.equal(new cv.Point2(3,4).norm(),5);
    assert.equal(new cv.Vec3(1,2,3).cross(new cv.Vec3(3,2,1)).y,8);
    assert.equal(new cv.Rect(1,2,4,3).and(new cv.Rect(3,2,4,2)).width,2);
    assert.equal(cv.CV_8UC3,16);
    assert.equal(cv.CV_64FC4,30);
    assert.equal(initializations,0);
    const m = new cv.Mat([[0,1],[2,3]],cv.CV_8UC1);
    assert.deepEqual(calls.splice(0),[['create',2,2,0,[0]],['put',0,0,[0,1]],['put',1,0,[2,3]]]);
    const t = m.threshold(2,255,cv.THRESH_BINARY);
    t.drawRectangle(new cv.Rect(1,2,5,6),new cv.Vec3(7,8,9),-1);
    assert.deepEqual(calls.splice(0),[['threshold',[2,255,0],null,null],['rect',[1,2,5,7,[7,8,9],-1,8,0,0.1]]]);
    const encoded = cv.imencode('.png',m);
    assert.deepEqual(Array.from(encoded),[0,1,2,255]);
    cv.imdecode(encoded,0).release();
    cv.imread('./image.png').release();
    assert.deepEqual(calls.splice(0),[
        ['encode','.png',[],false],['decode','AAEC/w==',0,false],['create',2,2,0,[0]],
        ['decode','/app/scripts/./image.png',1,true],['create',2,2,0,[0]]
    ]);
    new cv.BFMatcher({normType:cv.NORM_HAMMING,crossCheck:true}).match(m,t);
    cv.matchKnnBruteForceL1(m,t,2);
    assert.deepEqual(calls.splice(0),[['match',6,true,0],['match',2,false,2]]);
    assert.throws(()=>cv.matchKnnBruteForceL1(m,t,0),/至少/);
    assert.throws(()=>m.at(2,0),/越界/);
    assert.throws(()=>new cv.Mat([[1],[2,3]],cv.CV_8UC1),/行宽/);
    m.release();
    m.release();
    t.release();
    assert.equal(released,5);
    assert.throws(()=>m.threshold(1,2,3),/已释放/);
    assert.equal(initializations,1);
    return assert.rejects(()=>m.thresholdAsync(1,2,3),/已释放/);
}
Promise.all(['rhino','quick','node'].map(harness)).then(()=>console.log('opencv-contract OK'));
