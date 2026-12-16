'use strict';
const {strict:assert}=require('node:assert');
const fs=require('node:fs'), path=require('node:path'), vm=require('node:vm');
const src=fs.readFileSync(path.resolve(__dirname,'../../../apps/app/src/main/assets/mcp/viewhost/lib/integration.js'),'utf8');
const actions=[];
let live=true, refuse=false, drawing=false;
const png={write(frame,dest,replace,current) {
    assert(!drawing);
    assert.equal(dest,'/work/test.png');
    assert.equal(replace,false);
    if (!current() || refuse) throw new Error('cancelled');
    actions.push('write');
    return 700;
}};
class File {
    constructor(dir,name) { this.name=name ? dir+'/'+name : dir; }
    getParentFile(){return '/work';}
    getAbsolutePath(){return this.name;}
    exists(){return refuse;}
    isFile(){return true;}
    length(){return 700;}
    renameTo(dest){ assert.equal(this.name,'/work/.vh-node-ID.png'); assert.equal(dest.name,'/work/test.png'); actions.push('rename');return true; }
    delete(){actions.push('cleanup');}
}
const c=vm.createContext({
    java:{lang:{Integer:{toHexString:n=>n.toString(16)}},io:{File},util:{UUID:{randomUUID:()=>'ID'}}},
    Packages:{com:{stardust:{autojs:{engine:{node24:{ViewHostPng:png}}}}}},
    vhInFlight:{}, vhRequestLive:()=>live,
    vhError(code){throw new Error(code);},
    vhNodeApi:()=>({alive:()=>true}),
    vhNodeInvoke(t,action,p) {assert.equal(action,'snap');return {path:p.path,bytes:700};},
    cmdSnap(o,result) {
        assert(drawing);
        result.data={frame:{getPixel(){assert(!drawing);return 255;},recycle(){actions.push('recycle');}},
            w:80,h:96,whole:o.whole};
    }
});
vm.runInContext(src.slice(src.indexOf('function vhDrawSnapshot('),src.indexOf('function vhWholeNodeSnapshot(')),c);
const p={path:'/work/test.png'}, deadline=Date.now()+30000;
function render() {
    drawing=true;
    const data=c.vhDrawSnapshot({vw:80,vh:96},p,true);
    drawing=false;
    return c.vhSaveSnapshot(data,p,deadline);
}
const data=render();
assert.equal(data.dialog,true);
assert.equal(data.bytes,700);
assert.equal(data.frame,undefined);
assert.equal(data.px,'#ff #ff #ff');
assert.deepEqual(actions.splice(0),['write','recycle']);
console.log('PASS drawing hands off pixels to background encoding and releases them once');
live=false;
assert.throws(render,/SNAP_FAILED/);
assert.deepEqual(actions.splice(0),['recycle']);
console.log('PASS revoked encoding drops the bitmap without publishing');
assert.throws(()=>c.vhNodePageSnapshot({},p,deadline),/REQUEST_EXPIRED/);
assert.deepEqual(actions.splice(0),['cleanup']);
live=true;refuse=true;
assert.throws(()=>c.vhNodePageSnapshot({},p,deadline),/SNAP_FAILED/);
assert.deepEqual(actions.splice(0),['cleanup']);
console.log('PASS stale and conflicting Node requests discard the staging file');
refuse=false;
assert.equal(c.vhNodePageSnapshot({},p,deadline).path,p.path);
assert.deepEqual(actions.splice(0),['rename','cleanup']);
console.log('PASS only the controller publishes the final Node output name');
