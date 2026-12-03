import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import { parseArgs,collectPayload,assemble,resolveMinAppVersion } from "./build-xiangqi-component.mjs";
import { validateManifest,buildZip,readZip,elfInfo } from "./lib/component-format.mjs";

test("only explicit version/size options are accepted",()=>{
    assert.equal(parseArgs(["--version","1.2.0","--version-code","8"]).versionCode,8);
    assert.throws(()=>parseArgs(["--version-code","-1"]),/非负整数/);
    assert.throws(()=>parseArgs(["--compress","7z"]),/deflate/);
    assert.throws(()=>parseArgs(["--allow-stale"]),/未知参数/);
});

test("minimum host version accepts nonnegative safe integers and preserves the default when omitted",()=>{
    assert.equal(parseArgs([]).minAppVersion,null);
    assert.equal(resolveMinAppVersion(parseArgs([]).minAppVersion,465),465);
    for (const value of [0,1620,Number.MAX_SAFE_INTEGER]) {
        const options=parseArgs(["--min-app-version",String(value)]);
        assert.equal(options.minAppVersion,value);
        assert.equal(resolveMinAppVersion(options.minAppVersion,465),value);
    }
});

test("invalid or missing minimum host versions fail before collecting build inputs",()=>{
    for (const value of ["","-1","1.5","NaN","Infinity","9007199254740992","0x10","1e3"," "]) {
        assert.throws(()=>parseArgs(["--min-app-version",value]),/min-app-version/);
    }
    assert.throws(()=>parseArgs(["--min-app-version"]),/min-app-version/);
    assert.throws(()=>parseArgs(["--min-app-version","--out","unused"]),/min-app-version/);
});

test("the host version override is written into the serialized component manifest",()=>{
    const payload=new Map([["dex/classes.dex",Buffer.from("fixture")],
        ["lib/arm64-v8a/libxiangqi_engine.so",Buffer.from("fixture")]]);
    for (const expected of [0,1620]) {
        const options=parseArgs(["--min-app-version",String(expected)]);
        const built=assemble(payload,{version:"1.2.0",versionCode:8,
            minAppVersion:resolveMinAppVersion(options.minAppVersion,465)});
        const manifest=JSON.parse(readZip(buildZip(built.entries).buffer).entries.find(e=>e.name==="component.json").data);
        assert.equal(manifest.minAppVersion,expected);
        assert.equal(manifest.versionCode,8);
    }
});

test("old installed-only dex cannot become a file-form component",()=>{
    const dex=Buffer.concat([Buffer.from("dex\n035\0"),Buffer.from("Lcom/jdkshen/xiangqi/plugin/PluginRegistry;Lcom/jdkshen/xiangqi/plugin/XiangqiPlugin;Lcom/jdkshen/xiangqi/plugin/NativeEngine;")]);
    assert.throws(()=>collectPayload([{name:"classes.dex",data:dex}]),/FileComponentPaths/);
});

test("native loading belongs to component classloader and all files are hashed",()=>{
    const payload=new Map([["dex/classes.dex",Buffer.from("dex")],
        ["lib/arm64-v8a/libxiangqi_engine.so",Buffer.from("engine")],
        ["lib/arm64-v8a/libxiangqi_uci.so",Buffer.from("uci")],
        ["lib/arm64-v8a/libxiangqi_uci_dotprod.so",Buffer.from("dotprod")],
        ["assets/scripts/index.js",Buffer.from("module.exports=function(){};")]]);
    const built=assemble(payload,{version:"1.2.0",versionCode:8});
    const parsed=validateManifest(built.manifest);
    assert.equal(parsed.nativeLoad,"component");
    assert.equal(parsed.nativeAbi,"arm64-v8a");
    assert.equal(parsed.libraries.length,3);
    assert.equal(Object.keys(built.manifest.files).length,payload.size);
    const a=buildZip(built.entries),b=buildZip(built.entries);
    assert.deepEqual(a.buffer,b.buffer);
    assert.equal(readZip(a.buffer).entries.length,payload.size+1);
    assert.ok(!built.entries.some(e=>e.name==="AndroidManifest.xml"));
});

test("real UCI launch client forwards the linker argument vector without shell quoting",async()=>{
    const {create}=await import("../../plugins/xiangqi-plugin/src/main/assets/scripts/uci-client.js");
    const {EventEmitter}=await import("node:events");
    let invocation;
    const engine=create({binary:"/system/bin/linker64",binaryArgs:["/component path/libxiangqi_uci.so"],
        spawn:(binary,args)=>{
            invocation={binary,args};
            const child=new EventEmitter();
            child.pid=234;child.stdout=new EventEmitter();child.stderr=new EventEmitter();
            child.stdin={write:(line)=>{
                queueMicrotask(()=>{
                    if(line.trim()==="uci")child.stdout.emit("data",Buffer.from("id name fake-test\nuciok\n"));
                    if(line.trim()==="isready")child.stdout.emit("data",Buffer.from("readyok\n"));
                    if(line.trim()==="quit")child.emit("close",0);
                });return true;
            }};
            child.kill=()=>{child.emit("close",0);return true;};
            return child;
        }});
    const start=await engine.start();
    assert.equal(start.ok,true,JSON.stringify(start));
    assert.deepEqual(invocation,{binary:"/system/bin/linker64",args:["/component path/libxiangqi_uci.so"]});
    await engine.quit();
});

test("invalid launcher arguments are rejected before spawning",async()=>{
    const {create}=await import("../../plugins/xiangqi-plugin/src/main/assets/scripts/uci-client.js");
    for(const args of ["bad",["x\nquit"],["x\0bad"],Array(9).fill("x")]){
        let spawned=false;
        const result=await create({binary:"/system/bin/linker64",binaryArgs:args,spawn:()=>{spawned=true;}}).start();
        assert.equal(result.ok,false);assert.match(result.error,/binaryArgs/);assert.equal(spawned,false);
    }
});

test("actual shipped native binaries match arm64 and 16KB alignment; JNI class matches the DEX API",()=>{
    for(const name of ["libxiangqi_engine.so","libxiangqi_engine_dotprod.so","libxiangqi_uci.so","libxiangqi_uci_dotprod.so","libxiangqi_cpu.so"]){
        const bytes=fs.readFileSync("plugins/xiangqi-plugin/src/main/jniLibs/arm64-v8a/"+name);
        const info=elfInfo(bytes);
        assert.equal(info.machine,0xb7);assert.equal(info.is64,true);assert.ok(info.minLoadAlign>=16384,info.detail);
        if(name==="libxiangqi_engine.so"){
            assert.ok(bytes.includes(Buffer.from("Java_com_jdkshen_xiangqi_plugin_NativeEngine_nativeStart")));
            assert.ok(bytes.includes(Buffer.from("Java_com_jdkshen_xiangqi_plugin_NativeEngine_nativeAnalyze")));
        }
    }
});
