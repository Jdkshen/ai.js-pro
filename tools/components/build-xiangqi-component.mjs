#!/usr/bin/env node
// File-form Xiangqi distribution: one compiled plugin implementation, no package installation.
import fs from "node:fs";
import path from "node:path";
import { pathToFileURL } from "node:url";
import { sha256Hex } from "../lib/sha256.mjs";
import { buildZip, readZip, validateManifest, manifestJson, dexInfo, dexContainsDescriptor,
    elfInfo, MAX_ENTRIES, MAX_ENTRY_BYTES, MAX_TOTAL_BYTES, MAX_MANIFEST_BYTES,
    readManifestSafeNameRule } from "./lib/component-format.mjs";

const ABI = "arm64-v8a";
const PREFIX = "com.jdkshen.xiangqi.plugin.";
const LIBS = ["libxiangqi_engine.so", "libxiangqi_engine_dotprod.so", "libxiangqi_uci.so", "libxiangqi_uci_dotprod.so", "libxiangqi_cpu.so"];
const REQUIRED_ASSETS = ["assets/pikafish.nnue", "assets/scripts/index.js", "assets/scripts/engine.js",
    "assets/scripts/library.js", "assets/scripts/uci-client.js", "assets/scripts/uci-parser.js",
    "assets/scripts/src/vision/board-reader.js", "assets/scripts/src/vision/pipeline-factory.js",
    "assets/scripts/assets/board-sift/board.png", "assets/scripts/assets/board-sift/calibration.json"];

export function parseArgs(argv) {
    const opts = { apk: null, out: null, version: null, versionCode: null, minAppVersion: null, compress: "deflate", help: false };
    for (let i=0; i<argv.length; ++i) {
        const arg=argv[i];
        if (arg==="--help" || arg==="-h") { opts.help=true; continue; }
        const keys={"--apk":"apk","--out":"out","--version":"version","--version-code":"versionCode","--min-app-version":"minAppVersion","--compress":"compress"};
        if (!keys[arg]) throw new Error("未知参数："+arg);
        const value=argv[++i];
        if (!value || value.startsWith("--")) throw new Error(arg+" 缺少取值");
        opts[keys[arg]]=value;
    }
    if (!["deflate","store"].includes(opts.compress)) throw new Error("--compress 必须为 deflate/store");
    if (opts.versionCode!=null) {
        opts.versionCode=Number(opts.versionCode);
        if (!Number.isSafeInteger(opts.versionCode) || opts.versionCode<0) throw new Error("version-code 必须为非负整数");
    }
    if (opts.minAppVersion!=null) opts.minAppVersion=resolveMinAppVersion(opts.minAppVersion);
    return opts;
}

/** An explicit zero is an override; omitted values keep the existing source metadata. */
export function resolveMinAppVersion(override, fallback=0) {
    if (override==null) return fallback||0;
    const value=typeof override==="number" ? override : (/^[0-9]+$/.test(override) ? Number(override) : NaN);
    if (!Number.isSafeInteger(value) || value<0) throw new Error("--min-app-version 必须为非负安全整数");
    return value;
}

function safePath(name) {
    return !!name && !name.includes("\\") && !name.startsWith("/") && !name.includes("\0") &&
        name.split("/").every(s=>s!==".." && s!==".");
}

export function collectPayload(entries) {
    const payload=new Map();
    const dex=entries.filter(e=>/^classes(?:[0-9]+)?\.dex$/.test(e.name));
    if (dex.length!==1 || dex[0].name!=="classes.dex") throw new Error("象棋组件必须恰有一个 classes.dex");
    if (!dexInfo(dex[0].data).isDex) throw new Error("classes.dex 魔数无效");
    for (const cls of ["PluginRegistry","XiangqiPlugin","NativeEngine","FileComponentPaths"]) {
        if (!dexContainsDescriptor(dex[0].data,PREFIX+cls)) throw new Error("DEX 缺少新版组件类："+PREFIX+cls+"；请先重编译插件");
    }
    payload.set("dex/classes.dex",dex[0].data);
    for (const entry of entries) {
        if (entry.name.endsWith("/")) continue;
        if (entry.name.startsWith("assets/") || entry.name.startsWith("lib/")) {
            if (!safePath(entry.name)) throw new Error("不安全条目："+entry.name);
            if (entry.name.startsWith("lib/") && !entry.name.startsWith("lib/"+ABI+"/")) {
                throw new Error("当前组件只支持 "+ABI+"，发现其它ABI："+entry.name);
            }
            if (payload.has(entry.name)) throw new Error("重复条目："+entry.name);
            payload.set(entry.name,entry.data);
        }
    }
    for (const name of REQUIRED_ASSETS) if (!payload.has(name)) throw new Error("组件缺少必要资产："+name);
    if (payload.get("assets/pikafish.nnue").length<=20_000_000) throw new Error("NNUE 权重不完整");
    if (![...payload.keys()].some(n=>n.startsWith("assets/scripts/assets/glyph-tpl/") && n.endsWith(".png"))) {
        throw new Error("组件没有棋子字形模板，不能提供识别");
    }
    for (const name of LIBS) {
        const lib=payload.get("lib/"+ABI+"/"+name);
        if (!lib) throw new Error("缺少象棋原生载荷："+name);
        const info=elfInfo(lib);
        if (!info.isElf || !info.is64 || info.machine!==0xb7 || info.minLoadAlign<16384) {
            throw new Error("原生载荷 ABI/16KB 校验失败："+name+" "+info.detail);
        }
    }
    const engine=payload.get("lib/"+ABI+"/libxiangqi_engine.so");
    for (const method of ["nativeStart","nativeAnalyze","nativeStop"]) {
        if (!engine.includes(Buffer.from("Java_com_jdkshen_xiangqi_plugin_NativeEngine_"+method))) {
            throw new Error("引擎 JNI 符号与组件类不匹配："+method);
        }
    }
    let bytes=0;
    for (const [name,data] of payload) {
        if (data.length>MAX_ENTRY_BYTES) throw new Error("条目超过组件限额："+name);
        bytes+=data.length;
    }
    if (bytes>MAX_TOTAL_BYTES || payload.size+1>MAX_ENTRIES) throw new Error("组件总大小/条目数超过限额");
    return payload;
}

export function assemble(payload,options) {
    const files={};
    for (const name of [...payload.keys()].sort()) files[name]=sha256Hex(payload.get(name));
    const libraries=[...payload.keys()].filter(n=>n.startsWith("lib/"+ABI+"/")).map(n=>path.posix.basename(n)).sort();
    const manifest={schema:1,id:"xiangqi",version:options.version,versionCode:options.versionCode,
        displayName:"象棋引擎组件",minAppVersion:resolveMinAppVersion(options.minAppVersion),requiresRestart:true,
        entry:{dex:"dex/classes.dex",class:PREFIX+"PluginRegistry",method:"loadDefault"},
        native:{load:"component",abi:ABI,libraries},assetsScriptDir:"scripts",
        notes:"文件组件：Pikafish JNI、Node UCI、NNUE 与完整棋盘识别工程；不需安装组件 APK。只支持 arm64-v8a。",
        files};
    validateManifest(manifest);
    const text=manifestJson(manifest);
    if (Buffer.byteLength(text)>MAX_MANIFEST_BYTES) throw new Error("清单超过64KiB限额");
    return {manifest,entries:[{name:"component.json",data:Buffer.from(text)},
        ...[...payload.entries()].sort((a,b)=>a[0].localeCompare(b[0])).map(([name,data])=>({name,data}))]};
}

function newestSource(root) {
    let newest={path:"",mtime:0};
    function walk(dir) {
        if (!fs.existsSync(dir)) return;
        for (const item of fs.readdirSync(dir,{withFileTypes:true})) {
            if (item.name.startsWith(".") || item.name==="node_modules" || item.name==="__pycache__") continue;
            const full=path.join(dir,item.name);
            if (item.isDirectory()) walk(full);
            else { const mtime=fs.statSync(full).mtimeMs;if(mtime>newest.mtime)newest={path:full,mtime}; }
        }
    }
    walk(path.join(root,"plugins/xiangqi-plugin/src/main/java"));
    walk(path.join(root,"plugins/xiangqi-plugin/src/main/assets"));
    walk(path.join(root,"plugins/xiangqi-plugin/src/main/jniLibs"));
    walk(path.join(root,"samples/象棋自动走棋"));
    const weights=path.join(root,"third-party/Pikafish/src/pikafish.nnue");
    if (fs.existsSync(weights)) {
        const mtime=fs.statSync(weights).mtimeMs;
        if(mtime>newest.mtime)newest={path:weights,mtime};
    }
    return newest;
}

// Lead 2026-11-21：防降级守卫。project-versions.json 曾长期落后于已发布组件（象棋 1.1.4/VC7 vs 已发 1.2.2/VC10），
// 不带 --version 重建会悄悄产出更低版本号。已发布目录：.artifacts/updates/components/components.json。
export function publishedVersionCode(rootDir, id) {
    const catalog = path.join(rootDir, ".artifacts/updates/components/components.json");
    if (!fs.existsSync(catalog)) return null;
    let parsed;
    try { parsed = JSON.parse(fs.readFileSync(catalog, "utf8").replace(/^\uFEFF/, "")); } catch (e) { return null; }
    const list = (parsed && parsed.components) || [];
    const hits = list.filter((x) => x && x.id === id);
    if (!hits.length) return null;
    hits.sort((a, b) => (b.versionCode || 0) - (a.versionCode || 0));
    return { version: hits[0].version, versionCode: hits[0].versionCode || 0 };
}

export function assertNotDowngrade(rootDir, id, name, code) {
    const published = publishedVersionCode(rootDir, id);
    if (!published) return;
    if (Number(code) < published.versionCode) {
        throw new Error("拒绝降级构建：" + id + " 本次 " + name + "/VC" + code + " 低于已发布 "
            + published.version + "/VC" + published.versionCode
            + "（project-versions.json 或 --version 写错；确需降级请先改 .artifacts/updates/components/components.json）");
    }
}

export function main(argv=process.argv.slice(2)) {
    const opts=parseArgs(argv);
    if (opts.help) {
        console.log("node tools/components/build-xiangqi-component.mjs [--apk 新编译插件APK] [--out 任务目录] [--version 版本] [--version-code 整数] [--min-app-version 非负安全整数] [--compress deflate|store]\n"+
            "--min-app-version 覆盖 component.json.minAppVersion；省略时沿用 project-versions.json 的 appVersionCode。\n"+
            "先编译 :xiangqi-plugin:assembleRelease；输入APK仅作为编译中间产物，输出/发布为ZIP组件。旧DEX/缺NNUE/缺识别资产/错误JNI或ABI会直接失败。");
        return;
    }
    const root=process.cwd();
    const versions=JSON.parse(fs.readFileSync(path.join(root,"project-versions.json"),"utf8").replace(/^\uFEFF/,""));
    const apk=path.resolve(root,opts.apk||"plugins/xiangqi-plugin/build/outputs/apk/release/xiangqi-plugin-release.apk");
    if (!fs.existsSync(apk)) throw new Error("源APK不存在；请编译 :xiangqi-plugin:assembleRelease："+apk);
    const latest=newestSource(root);
    if (fs.statSync(apk).mtimeMs<latest.mtime) throw new Error("源APK早于插件源码/载荷："+latest.path+"；请重编译，禁止用旧DEX发包");
    const input=fs.readFileSync(apk);
    const payload=collectPayload(readZip(input).entries);
    const version=opts.version||versions.xiangqiPluginVersionName;
    const versionCode=opts.versionCode==null?versions.xiangqiPluginVersionCode:opts.versionCode;
    assertNotDowngrade(root,"xiangqi",version,versionCode);
    const result=assemble(payload,{version,versionCode,minAppVersion:resolveMinAppVersion(opts.minAppVersion,versions.appVersionCode)});
    validateManifest(result.manifest,{safeNamePattern:readManifestSafeNameRule(root).pattern});
    const archive=buildZip(result.entries,{compress:opts.compress});
    const date=new Date().toLocaleDateString("en-CA",{timeZone:"Asia/Shanghai"}).replaceAll("-","");
    const out=path.resolve(root,opts.out||".artifacts/xiangqi-component-pack-"+date);
    fs.mkdirSync(out,{recursive:true});
    const zip=path.join(out,"xiangqi-component-"+version+".zip");
    fs.writeFileSync(zip,archive.buffer);
    const sha=sha256Hex(archive.buffer);
    fs.writeFileSync(zip+".sha256",sha+"  "+path.basename(zip)+"\n");
    const report={id:"xiangqi",version,versionCode,abi:ABI,nativeLoad:"component",sourceApk:path.basename(apk),
        sourceSha256:sha256Hex(input),zip,bytes:archive.buffer.length,sha256:sha,entries:archive.entries};
    fs.writeFileSync(path.join(out,"pack-report.json"),JSON.stringify(report,null,2)+"\n");
    console.log(JSON.stringify({...report,entries:archive.entries.length},null,2));
}

if (process.argv[1] && import.meta.url===pathToFileURL(path.resolve(process.argv[1])).href) {
    try { main(); } catch (error) { console.error("[xiangqi-pack] FAIL "+error.message);process.exitCode=1; }
}
