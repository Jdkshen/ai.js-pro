#!/usr/bin/env node
// tools/components/build-ocr-component.mjs —— 把 plugins/ocr-plugin 打**文件形态组件包**（task-149 任务 A）。
//
// 一句话：同一个插件源码，既编得出 APK（gradle，既有路径），也打得出契约 zip（本脚本）——
// 本脚本**不重编译任何 Java**；SDK/PP 取插件构建输入，ML Kit 库/完整模型由显式 AAR 输入补齐。
//
// 输入（按 --source 选）：
//   apk            plugins/ocr-plugin/build/outputs/apk/release/ocr-plugin-release.apk（默认）
//                  取的条目：classes.dex / lib/<abi>/*.so / assets/**
//                  扔掉：AndroidManifest.xml、resources.arsc、META-INF/**（文件形态没有安装态，见设计 §0.1 ①）
//   intermediates  build/intermediates/{dex/release/mergeDexRelease, merged_native_libs/…/out/lib/<abi>,
//                  assets/release/mergeReleaseAssets}（没出过 APK 的 CI 也能打）
//
// 输出（默认目录 .artifacts/ocr-component-pack-<YYYYMMDD>/）：
//   ocr-component-<version>.zip   根目录 = 组件版本目录的形状（契约 §2.1/§2.3）：
//       component.json  dex/classes.dex  lib/<abi>/*.so  assets/scripts/index.js  assets/ocr/models/**
//       assets/mlkit-google-ocr-models/**（完整模型树；native.load=host 绑定宿主 OCR Java）
//
// 契约对齐（不另造）：
//   · ComponentManifest.java（299 行，task-148 冻结）：字段与正则逐条对齐，见 tools/components/lib/component-format.mjs
//   · ComponentArchive.java：限额 4096 条 / 单 128MiB / 总 512MiB（:29-31），条目名安全（:130-139）
//   · 设计方案 §2.2 字段口径表 / §2.3 发布包形状（task-147）
//
// 用法：
//   node tools/components/build-ocr-component.mjs                 # 打默认包（deflate）
//   node tools/components/build-ocr-component.mjs --check         # 只重算并与既有包逐字节比对（确定性证明）
//   node tools/components/build-ocr-component.mjs --compress store --out output/x
//   node tools/components/build-ocr-component.mjs --help
//
// 退出码：0 = 成功/校验一致；1 = 失败（点名哪一条）。
import fs from "node:fs";
import path from "node:path";
import os from "node:os";
import { execFileSync } from "node:child_process";
import process from "node:process";
import { pathToFileURL } from "node:url";
import { sha256Hex, shortHex } from "../lib/sha256.mjs";
import { readJson } from "../lib/paths.mjs";
import {
    MANIFEST_NAME, buildZip, readZip, validateManifest, manifestJson,
    dexInfo, elfInfo, SYSTEM_LIB, readManifestSafeNameRule
} from "./lib/component-format.mjs";
import { findDexdump } from "./lib/component-verify.mjs";

const ROOT = process.cwd();
const PLUGIN_DIR = "plugins/ocr-plugin";
const DEFAULT_ABI = "arm64-v8a";
const TAG = "[component-pack]";
const MLKIT_MODELS_PREFIX = "assets/mlkit-google-ocr-models/";
const MLKIT_LIBRARY = "libmlkit_google_ocr_pipeline.so";
const MLKIT_REQUIRED_MODELS = [
    "aksara/aksara_page_layout_analysis_rpn_gcn.binarypb",
    "aksara/aksara_page_layout_analysis_ti_rpn_gcn.binarypb",
    "gocr/gocr_models/line_recognition_legacy_mobile/Hani_ctc/optical/assets.extra/LabelMap.pb",
    "gocr/gocr_models/line_recognition_legacy_mobile/Hani_ctc/optical/conv_model.fb",
    "gocr/gocr_models/line_recognition_legacy_mobile/Hani_ctc/optical/lstm_model.fb",
    "gocr/gocr_models/line_recognition_legacy_mobile/Hani_ctc_cpu.binarypb",
    "gocr/gocr_models/line_recognition_legacy_mobile/Latn_ctc/optical/assets.extra/LabelMap.pb",
    "gocr/gocr_models/line_recognition_legacy_mobile/Latn_ctc/optical/conv_model.fb",
    "gocr/gocr_models/line_recognition_legacy_mobile/Latn_ctc/optical/lstm_model.fb",
    "gocr/gocr_models/line_recognition_legacy_mobile/Latn_ctc_cpu.binarypb",
    "gocr/gocr_models/line_recognition_legacy_mobile/tflite_langid.tflite",
    "gocr/layout/line_clustering_custom_ops/model.tflite",
    "gocr/layout/line_splitting_custom_ops/model.tflite",
    "taser/detector/region_proposal_text_detector_tflite_vertical_mbv2_v1.bincfg",
    "taser/detector/rpn_text_detector_mobile_space_to_depth_quantized_mbv2_v1.tflite",
    "taser/rpn_text_detection_tflite_mobile_mbv2.binarypb",
    "taser/segmenter/tflite_script_detector_0.3.bincfg",
    "taser/segmenter/tflite_script_detector_0.3.conv_model",
    "taser/segmenter/tflite_script_detector_0.3.lstm_model",
    "taser/taser_script_identification_tflite_mobile.binarypb",
    "taser_tflite_gocrchinese_and_latin_mbv2_aksara_layout_gcn_mobile_engine.binarypb",
    "taser_tflite_gocrchinese_and_latin_mbv2_aksara_layout_gcn_mobile_engine_ti.binarypb",
    "taser_tflite_gocrchinese_and_latin_mbv2_aksara_layout_gcn_mobile_recognizer.binarypb",
    "taser_tflite_gocrchinese_and_latin_mbv2_aksara_layout_gcn_mobile_runner.binarypb",
    "taser_tflite_gocrchinese_and_latin_mbv2_aksara_layout_gcn_mobile_runner_ti.binarypb"
];

const USAGE = [
    "用法：node tools/components/build-ocr-component.mjs [选项]",
    "",
    "  --apk <path>             指定插件 APK（默认 plugins/ocr-plugin/build/outputs/apk/release/ocr-plugin-release.apk）",
    "  --source apk|intermediates|auto   输入来源（默认 auto：有 APK 用 APK，否则用构建中间产物）",
    "  --out <dir>              输出目录（默认 .artifacts/ocr-component-pack-<YYYYMMDD>）",
    "  --version <v>            覆盖清单 version（默认取 APK 的 versionName）",
    "  --version-code <n>       覆盖组件 versionCode（非负安全整数）",
    "  --min-app-version <n>    覆盖 minAppVersion（非负安全整数；默认 plugin.json）",
    "  --id <id>                覆盖清单 id（默认取 plugins/ocr-plugin/plugin.json 的 id）",
    "  --compress deflate|store zip 压缩方式（默认 deflate；store 完全去掉 zlib 依赖）",
    "  --mlkit-common-aar <path>   从 bundled-common AAR 提取当前 ABI 的 MLKit pipeline",
    "  --mlkit-chinese-aar <path>  从 Chinese AAR 原样提取完整 MLKit 模型资产",
    "  --include-mlkit-models   兼容旧参数；新版始终要求 MLKit 库和完整模型随包",
    "  --check                  只重算不落盘：与 --out 里既有 zip 逐字节比对（确定性证明）",
    "  --no-dexdump             不调 dexdump 做 ping/nativePing 探测（只影响日志，不影响产物字节）",
    "  --json                   机器可读输出（最后一行 JSON）",
    "  --help                   本说明"
].join("\n");

export function parseArgs(argv) {
    const options = {
        apk: null, source: "auto", out: null, version: null, versionCode: null, minAppVersion: null, id: null, compress: "deflate",
        mlkitCommonAar: null, mlkitChineseAar: null, includeMlkitModels: true, check: false, dexdump: true, json: false
    };
    for (let i = 0; i < argv.length; i++) {
        const arg = argv[i];
        const next = () => {
            const value = argv[++i];
            if (value === undefined) fail(arg + " 缺少取值");
            return value;
        };
        if (arg === "--apk") options.apk = next();
        else if (arg === "--source") options.source = next();
        else if (arg === "--out") options.out = next();
        else if (arg === "--version") options.version = next();
        else if (arg === "--version-code" || arg === "--min-app-version") {
            const value = next();
            try { options[arg === "--version-code" ? "versionCode" : "minAppVersion"] = nonnegativeInteger(value, arg); }
            catch (error) { fail(error.message); }
        }
        else if (arg === "--id") options.id = next();
        else if (arg === "--compress") options.compress = next();
        else if (arg === "--include-mlkit-models") options.includeMlkitModels = true;
        else if (arg === "--mlkit-common-aar") options.mlkitCommonAar = next();
        else if (arg === "--mlkit-chinese-aar") options.mlkitChineseAar = next();
        else if (arg === "--check") options.check = true;
        else if (arg === "--no-dexdump") options.dexdump = false;
        else if (arg === "--json") options.json = true;
        else if (arg === "--help" || arg === "-h") { console.log(USAGE); process.exit(0); }
        else fail("未知参数：" + arg + "（--help 看用法）");
    }
    if (options.compress !== "deflate" && options.compress !== "store") fail("--compress 只能是 deflate 或 store");
    if (!["auto", "apk", "intermediates"].includes(options.source)) fail("--source 只能是 auto/apk/intermediates");
    return options;
}

function nonnegativeInteger(raw, name) {
    const value = typeof raw === "number" ? raw : (/^[0-9]+$/.test(raw) ? Number(raw) : NaN);
    if (!Number.isSafeInteger(value) || value < 0) throw new Error(name + " 必须为非负安全整数");
    return value;
}

/** Merge actual AAR bytes without changing model paths or silently replacing different payloads. */
export function addMlkitPayload(files, options, abi) {
    const sources = [];
    const merge = (name, data) => {
        if (name.includes("\\") || name.includes("\0") || name.split("/").some(p => !p || p === "." || p === "..")) {
            throw new Error("MLKit 条目路径不安全：" + name);
        }
        if (files.has(name) && !files.get(name).equals(data)) throw new Error("MLKit 载荷冲突：" + name);
        files.set(name, data);
    };
    for (const [kind, file] of [["common", options.mlkitCommonAar], ["chinese", options.mlkitChineseAar]]) {
        if (!file) continue;
        const absolute = path.resolve(file);
        const bytes = fs.readFileSync(absolute);
        const entries = readZip(bytes).entries;
        if (kind === "common") {
            const entry = entries.find(e => e.name === "jni/" + abi + "/" + MLKIT_LIBRARY);
            if (!entry) throw new Error("MLKit common AAR 缺少 " + abi + "/" + MLKIT_LIBRARY);
            merge("lib/" + abi + "/" + MLKIT_LIBRARY, entry.data);
        } else {
            const models = entries.filter(e => e.name.startsWith(MLKIT_MODELS_PREFIX) && !e.name.endsWith("/"));
            if (models.length === 0) throw new Error("MLKit Chinese AAR 没有模型资产");
            for (const entry of models) merge(entry.name, entry.data);
        }
        sources.push({ kind, file: path.basename(absolute), bytes: bytes.length, sha256: sha256Hex(bytes) });
    }
    const library = "lib/" + abi + "/" + MLKIT_LIBRARY;
    if (!files.has(library)) throw new Error("OCR 组件缺少 MLKit pipeline；请提供 --mlkit-common-aar");
    for (const relative of MLKIT_REQUIRED_MODELS) {
        const name = MLKIT_MODELS_PREFIX + relative;
        if (!files.has(name) || files.get(name).length === 0) throw new Error("OCR 组件缺少完整 MLKit 模型：" + name + "；请提供 --mlkit-chinese-aar");
    }
    const native = elfInfo(files.get(library));
    if (!native.isElf || !native.is64 || native.machine !== 0xb7 || native.minLoadAlign < 16384) {
        throw new Error("MLKit pipeline 必须为 AArch64 且满足 16KB PT_LOAD 对齐：" + native.detail);
    }
    const modelFiles = [...files.keys()].filter(name => name.startsWith(MLKIT_MODELS_PREFIX)).sort();
    return { library, modelsDir: MLKIT_MODELS_PREFIX.slice(0, -1), modelFiles,
        modelBytes: modelFiles.reduce((sum, name) => sum + files.get(name).length, 0),
        librarySha256: sha256Hex(files.get(library)), sources };
}

function fail(message) {
    console.error(TAG + " FAIL " + message);
    process.exit(1);
}

function today() {
    const now = new Date();
    const pad = (n) => String(n).padStart(2, "0");
    return "" + now.getFullYear() + pad(now.getMonth() + 1) + pad(now.getDate());
}

function rel(target) {
    return path.relative(ROOT, target).split(path.sep).join("/");
}

function readBinaryZip(file) {
    const buffer = fs.readFileSync(file);
    try {
        return { buffer, entries: readZip(buffer).entries };
    } catch (error) {
        fail("读 zip 失败（" + file + "）：" + (error && error.message ? error.message : error));
    }
}

/** 找 aapt2/aapt（可选：只用来核对 versionName/versionCode/package，找不到就退回 plugins.json）。 */
function findAapt2() {
    const candidates = [];
    if (process.env.AAPT2) candidates.push(process.env.AAPT2);
    let sdk = process.env.ANDROID_HOME || process.env.ANDROID_SDK_ROOT;
    try {
        const props = path.join(ROOT, "local.properties");
        if (fs.existsSync(props)) {
            for (const line of fs.readFileSync(props, "utf8").split(/\r?\n/)) {
                if (line.trim().startsWith("sdk.dir=")) sdk = line.split("=")[1].trim();
            }
        }
    } catch (ignored) {
        // local.properties 读不到就用环境变量（与 tools/fixtures/file-component/build.py 同策略）
    }
    if (sdk) {
        const bt = path.join(sdk, "build-tools");
        if (fs.existsSync(bt)) {
            const versions = fs.readdirSync(bt).sort().reverse();
            for (const version of versions) {
                const exe = path.join(bt, version, process.platform === "win32" ? "aapt2.exe" : "aapt2");
                if (fs.existsSync(exe)) candidates.push(exe);
            }
        }
    }
    for (const candidate of candidates) {
        if (fs.existsSync(candidate)) return candidate;
    }
    return null;
}

/** APK 的 badging（versionName/versionCode/package）；拿不到返回 null，调用方退回 plugins.json 并发 WARN。 */
function readApkBadging(apkFile, aapt2) {
    if (!aapt2) return null;
    try {
        const output = execFileSync(aapt2, ["dump", "badging", apkFile], { encoding: "utf8", maxBuffer: 8 * 1024 * 1024 });
        const line = output.split(/\r?\n/).find((x) => x.startsWith("package:"));
        if (!line) return null;
        const pick = (key) => {
            const match = new RegExp(key + "='([^']*)'").exec(line);
            return match ? match[1] : "";
        };
        return { packageName: pick("name"), versionCode: Number(pick("versionCode")) || 0, versionName: pick("versionName") };
    } catch (error) {
        return null;
    }
}

/** 入口类里有没有无参 static String <name>()（只做日志提示：不用改产物，见 README「ping/nativePing」）。 */
function detectProbeMethods(dexBuffer, entryClass, methodNames, dexdump) {
    if (!dexdump) return null;
    const temp = fs.mkdtempSync(path.join(os.tmpdir(), "comp-pack-dex-"));
    const dexFile = path.join(temp, "classes.dex");
    try {
        fs.writeFileSync(dexFile, dexBuffer);
        const dump = execFileSync(dexdump, ["-f", dexFile], { encoding: "utf8", maxBuffer: 64 * 1024 * 1024 });
        return methodNames.map((name) => ({ name, present: new RegExp("name\\s*:\\s*'" + name + "'").test(dump) }));
    } catch (error) {
        return null;
    } finally {
        try { fs.rmSync(temp, { recursive: true, force: true }); } catch (ignored) { /* 临时目录清理失败不影响结论 */ }
    }
}

/**
 * native.libraries 的顺序：**依赖在前**（ComponentManifest.java:26-27 / Registry.PLUGIN_LIBS:31-33 同序）。
 * 规则：libc++_shared.so 排最前（谁用到 C++ 运行时都得先有它），其余按名字排序（稳定、可复现）。
 */
function orderLibrariesDependencyFirst(names) {
    const first = names.filter((name) => name === "libc++_shared.so");
    const rest = names.filter((name) => name !== "libc++_shared.so").sort();
    return [...first, ...rest];
}

/** 收集输入文件：返回 Map<组件内相对路径, Buffer> + 来源描述。 */
function collectInputs(options) {
    const pluginJsonPath = path.join(ROOT, PLUGIN_DIR, "plugin.json");
    if (!fs.existsSync(pluginJsonPath)) fail("找不到 " + PLUGIN_DIR + "/plugin.json（请从仓库根运行）");
    const pluginJson = readJson(pluginJsonPath);
    const abi = (pluginJson.abis && pluginJson.abis[0]) || DEFAULT_ABI;

    const defaultApk = path.join(ROOT, PLUGIN_DIR, "build/outputs/apk/release/ocr-plugin-release.apk");
    const debugApk = path.join(ROOT, PLUGIN_DIR, "build/outputs/apk/debug/ocr-plugin-debug.apk");
    let source = options.source;
    if (source === "auto") source = fs.existsSync(defaultApk) ? "apk" : "intermediates";

    const files = new Map();
    const report = { source, abi, pluginJson, notes: [] };

    if (source === "apk") {
        const apkFile = options.apk ? path.resolve(ROOT, options.apk) : (fs.existsSync(defaultApk) ? defaultApk : debugApk);
        if (!fs.existsSync(apkFile)) {
            fail("找不到插件 APK：" + apkFile + "（先构建插件，或 --source intermediates / --apk <path>）");
        }
        const apkBuffer = fs.readFileSync(apkFile);
        const apkZip = readBinaryZip(apkFile);
        const dexEntries = apkZip.entries.filter((e) => /^classes\d*\.dex$/.test(e.name));
        if (dexEntries.length === 0) fail("APK 里没有 classes*.dex：" + apkFile);
        if (dexEntries.length > 1) {
            fail("APK 里有 " + dexEntries.length + " 个 dex（" + dexEntries.map((e) => e.name).join(",")
                + "）；v1 契约的 entry.dex 只指一个文件 ⇒ 多 dex 未支持，请用 release 单 dex 产物");
        }
        files.set("dex/classes.dex", dexEntries[0].data);
        const libPrefix = "lib/";
        const abis = new Set();
        for (const entry of apkZip.entries) {
            if (!entry.name.startsWith(libPrefix)) continue;
            const parts = entry.name.split("/");
            if (parts.length < 3 || !parts[2].endsWith(".so")) continue;
            abis.add(parts[1]);
        }
        if (abis.size === 0) fail("APK 里没有 lib/<abi>/*.so：" + apkFile);
        if (abis.size > 1) {
            fail("APK 里有多套 ABI（" + [...abis].join(",") + "）；组件包按契约只收单 ABI（plugin.json abis="
                + JSON.stringify(pluginJson.abis) + "）");
        }
        const foundAbi = [...abis][0];
        if (foundAbi !== abi) {
            fail("APK 的 lib ABI=" + foundAbi + " 与 plugin.json abis[0]=" + abi + " 不一致");
        }
        for (const entry of apkZip.entries) {
            if (entry.name.startsWith("lib/") && entry.name.endsWith(".so")) {
                const name = entry.name.split("/").pop();
                files.set("lib/" + abi + "/" + name, entry.data);
            }
        }
        for (const entry of apkZip.entries) {
            if (!entry.name.startsWith("assets/")) continue;
            files.set(entry.name, entry.data);
        }
        report.apk = { file: rel(apkFile), bytes: apkBuffer.length, sha256: sha256Hex(apkBuffer) };
    } else {
        const dexFile = path.join(ROOT, PLUGIN_DIR, "build/intermediates/dex/release/mergeDexRelease/classes.dex");
        const libsDir = path.join(ROOT, PLUGIN_DIR, "build/intermediates/merged_native_libs/release/mergeReleaseNativeLibs/out/lib", abi);
        const assetsDir = path.join(ROOT, PLUGIN_DIR, "build/intermediates/assets/release/mergeReleaseAssets");
        if (!fs.existsSync(dexFile)) fail("找不到 dex 中间产物：" + rel(dexFile) + "（先构建插件 release，或 --source apk）");
        if (!fs.existsSync(libsDir)) fail("找不到 native 中间产物：" + rel(libsDir));
        if (!fs.existsSync(assetsDir)) fail("找不到 assets 中间产物：" + rel(assetsDir));
        files.set("dex/classes.dex", fs.readFileSync(dexFile));
        for (const name of fs.readdirSync(libsDir).sort()) {
            if (!name.endsWith(".so")) continue;
            files.set("lib/" + abi + "/" + name, fs.readFileSync(path.join(libsDir, name)));
        }
        const walk = (dir) => {
            for (const entry of fs.readdirSync(dir, { withFileTypes: true }).sort((a, b) => (a.name < b.name ? -1 : 1))) {
                const full = path.join(dir, entry.name);
                if (entry.isDirectory()) walk(full);
                else files.set("assets/" + rel(full).slice(rel(assetsDir).length + 1), fs.readFileSync(full));
            }
        };
        walk(assetsDir);
        report.intermediates = { dex: rel(dexFile), libs: rel(libsDir), assets: rel(assetsDir) };
    }
    return { files, report, pluginJson, abi };
}

function main() {
    const options = parseArgs(process.argv.slice(2));
    const startedAt = Date.now();

    // 0) 前置：必须在仓库根（否则相对路径全错）
    if (!fs.existsSync(path.join(ROOT, "modules/engine/src/main/java/com/stardust/autojs/components/ComponentManifest.java"))) {
        fail("请在仓库根运行（当前目录=" + ROOT + "）：找不到 components/ComponentManifest.java");
    }

    // 1) 收集输入
    const { files, report, pluginJson, abi } = collectInputs(options);

    // 2) PP-OCR and MLKit are both complete component payloads; never move them back into the host APK.
    let mlkit;
    try { mlkit = addMlkitPayload(files, options, abi); }
    catch (error) { fail(error.message); }
    console.log(TAG + " INFO MLKit payload libraries=1 models=" + mlkit.modelFiles.length + " bytes=" + mlkit.modelBytes);

    // 3) 契约硬检查：dex / 库 / 脚本目录 / 模型目录
    const dexEntry = files.get("dex/classes.dex");
    if (!dexEntry) fail("输入里没有 dex/classes.dex");
    const dexProbe = dexInfo(dexEntry);
    if (!dexProbe.isDex) fail("classes.dex 不是合法 dex：" + dexProbe.detail);

    const shippedLibs = [...files.keys()].filter((name) => /^lib\/[^/]+\/[^/]+\.so$/.test(name)).sort();
    if (shippedLibs.length === 0) fail("组件包没有任何 lib/<abi>/*.so");
    const libAbis = new Set(shippedLibs.map((name) => name.split("/")[1]));
    if (libAbis.size > 1) fail("组件包含多套 ABI：" + [...libAbis].join(",") + "（契约只允许 native.abi 一套）");
    const elfProblems = [];
    for (const name of shippedLibs) {
        const info = elfInfo(files.get(name));
        if (!info.isElf) elfProblems.push(name + "：" + info.detail);
        else if (!info.is64 || info.machine !== 0xb7 || info.minLoadAlign < 16384) elfProblems.push(name + "：不是 16KB 对齐的 AArch64（" + info.detail + "）");
    }
    if (elfProblems.length > 0) fail("native 库不合格：\n  - " + elfProblems.join("\n  - "));

    const scriptsIndex = "assets/scripts/index.js";
    if (!files.has(scriptsIndex)) {
        fail("组件包里没有 " + scriptsIndex + "（Registry.getAssetsScriptDir() 返回 \"scripts\"，脚本入口必须随包）");
    }
    const modelsDir = "assets/ocr/models/";
    const modelFiles = [...files.keys()].filter((name) => name.startsWith(modelsDir)).sort();
    if (modelFiles.length === 0) {
        fail("组件包里没有 " + modelsDir + "**（Registry 的 modelDir() 期望这里有模型；不该静默出一个没模型的包）");
    }

    // 4) 与载荷锁文件对账（同源证据：模型/库的 sha256 必须与 payload-sources.json 一致）
    const lockPath = path.join(ROOT, PLUGIN_DIR, "payload-sources.json");
    const lockMismatches = [];
    const lockChecked = [];
    if (fs.existsSync(lockPath)) {
        const lock = readJson(lockPath);
        for (const entry of lock.entries || []) {
            if (!entry || !entry.target || !entry.sha256) continue;
            const target = String(entry.target);
            const componentPath = target.startsWith("jniLibs/") ? "lib/" + target.slice("jniLibs/".length) : target;
            const data = files.get(componentPath);
            if (!data) {
                lockMismatches.push(componentPath + " 在锁文件里但包里没有");
                continue;
            }
            const actual = sha256Hex(data);
            lockChecked.push({ path: componentPath, sha256: actual, lockSha256: entry.sha256 });
            if (actual !== entry.sha256) lockMismatches.push(componentPath + " sha256 与锁文件不一致（实际 " + shortHex(actual) + " ≠ 锁 " + shortHex(entry.sha256) + "）");
        }
    } else {
        console.log(TAG + " WARN 没有 " + rel(lockPath) + " ⇒ 跳过载荷 sha256 对账（模型/库来源不可核）");
    }
    if (lockMismatches.length > 0) fail("载荷锁文件对账失败：\n  - " + lockMismatches.join("\n  - "));

    // 5) 版本/包名：优先 APK badging，其次 plugin-release/plugins.json，最后 --version
    const aapt2 = findAapt2();
    let badging = report.apk ? readApkBadging(path.join(ROOT, report.apk.file), aapt2) : null;
    if (report.apk && !badging) {
        console.log(TAG + " WARN aapt2 不可用或 badging 失败 ⇒ version/versionCode 退回 plugins.json / --version");
    }
    let releaseEntry = null;
    const releaseManifestPath = path.join(ROOT, "plugin-release/plugins.json");
    if (fs.existsSync(releaseManifestPath)) {
        const release = readJson(releaseManifestPath);
        releaseEntry = (release.plugins || []).find((plugin) => plugin.id === (options.id || pluginJson.id)) || null;
    }
    const version = options.version || (badging && badging.versionName) || (releaseEntry && releaseEntry.version) || null;
    if (!version) fail("拿不到版本号：请用 --version 指定（APK badging 与 plugins.json 都不可用）");
    const versionCode = options.versionCode != null ? options.versionCode : ((badging && badging.versionCode) || (releaseEntry && releaseEntry.versionCode) || 0);
    const id = options.id || pluginJson.id;
    if (!id) fail("拿不到组件 id（plugin.json 没有 id）");
    if (badging && pluginJson.package && badging.packageName !== pluginJson.package) {
        console.log(TAG + " WARN APK 包名 " + badging.packageName + " ≠ plugin.json package " + pluginJson.package);
    }
    if (releaseEntry && releaseEntry.version !== version) {
        console.log(TAG + " WARN plugin-release/plugins.json 里 " + id + " 的 version=" + releaseEntry.version
            + " ≠ 产物 version=" + version + "（发布清单可能没重生成）");
    }

    // 6) 清单：entry.class/method 取**真实**入口（Registry.java:43-45 的 loadDefault），不写死猜的名字
    const entryClass = "org.autojs.autojspro.plugin.ocr.Registry";
    const entryMethod = "loadDefault";
    // 哪个库名能写进 native.libraries，由**契约真值**（ComponentManifest.java 的 SAFE_NAME 正则）决定，不在脚本里写死。
    // 背景（2026-11-16）：该正则原为 [A-Za-z0-9._-]+（拒 libc++_shared.so 的 '+'），21:20 被他人放宽为
    // [A-Za-z0-9._+-]+。脚本读盘上的正则 ⇒ 两种状态都能出包，且不会与冻结类的行为漂移。
    const manifestRule = readManifestSafeNameRule(ROOT);
    const shippedLibNames = shippedLibs.map((name) => name.split("/").pop());
    const declaredLibs = orderLibrariesDependencyFirst(shippedLibNames.filter((name) => manifestRule.pattern.test(name)));
    const undeclaredLibs = shippedLibNames.filter((name) => !manifestRule.pattern.test(name));
    console.log(TAG + " INFO 库名规则读自 ComponentManifest（" + manifestRule.file + ":210-211）：SAFE_NAME="
        + manifestRule.source + (manifestRule.allowsPlus ? "（允许 '+' ⇒ libc++_shared.so 可声明）" : "（不允许 '+' ⇒ libc++_shared.so 不能声明）"));

    const filesMap = {};
    for (const name of [...files.keys()].sort()) filesMap[name] = sha256Hex(files.get(name));

    const manifest = {
        schema: 1,
        id,
        version,
        entry: { dex: "dex/classes.dex", class: entryClass, method: entryMethod },
        native: { load: "host", abi, libraries: declaredLibs },
        displayName: pluginJson.displayName || "",
        versionCode,
        minAppVersion: options.minAppVersion != null ? options.minAppVersion : (pluginJson.minAppVersion || 0),
        requiresRestart: pluginJson.requiresRestart !== false,
        assetsScriptDir: "scripts",
        modelsDir: modelsDir.replace(/\/$/, ""),
        mlkit: { library: mlkit.library, modelsDir: mlkit.modelsDir, modelFiles: mlkit.modelFiles.length,
            modelBytes: mlkit.modelBytes, sources: mlkit.sources },
        notes: pluginJson.notes || "",
        source: report.apk
            ? { kind: "apk", file: report.apk.file, bytes: report.apk.bytes, sha256: report.apk.sha256 }
            : { kind: "intermediates", dex: report.intermediates.dex, libs: report.intermediates.libs, assets: report.intermediates.assets },
        files: filesMap
    };
    // 清单自身的字节：先按同一个对象序列化（files 已排除 component.json 自身，避免自引用）
    const manifestText = manifestJson(manifest);
    try {
        validateManifest(JSON.parse(manifestText), { safeNamePattern: manifestRule.pattern });
    } catch (error) {
        fail("生成的清单不满足 v1 规则（这是脚本 bug，不是产物 bug）：" + (error && error.message ? error.message : error));
    }
    if (Buffer.byteLength(manifestText, "utf8") > 64 * 1024) fail("component.json 超过 64KiB 上限（ComponentManifest.MAX_MANIFEST_BYTES）");
    const zipInput = [{ name: MANIFEST_NAME, data: Buffer.from(manifestText, "utf8") }];
    for (const name of [...files.keys()].sort()) zipInput.push({ name, data: files.get(name) });

    // 7) 确定性 + 两种压缩体积（都只做内存构建；落盘的只有 --compress 指定那种）
    const storeBuild = buildZip(zipInput, { compress: "store" });
    const deflateBuild = buildZip(zipInput, { compress: "deflate", level: 9 });
    if (options.compress === "store") {
        const again = buildZip(zipInput, { compress: "store" });
        if (sha256Hex(again.buffer) !== sha256Hex(storeBuild.buffer)) fail("确定性自检失败：同样输入两次 store 构建 sha256 不同");
    } else {
        const again = buildZip(zipInput, { compress: "deflate", level: 9 });
        if (sha256Hex(again.buffer) !== sha256Hex(deflateBuild.buffer)) fail("确定性自检失败：同样输入两次 deflate 构建 sha256 不同");
    }
    const chosen = options.compress === "store" ? storeBuild : deflateBuild;
    const chosenSha = sha256Hex(chosen.buffer);

    // 8) 输出（--check 只比对不落盘）
    const outDir = options.out ? path.resolve(ROOT, options.out) : path.join(ROOT, ".artifacts/ocr-component-pack-" + today());
    const outFile = path.join(outDir, id + "-component-" + version + ".zip");
    let checkVerdict = null;
    if (options.check) {
        if (!fs.existsSync(outFile)) fail("--check 需要既有包：" + rel(outFile));
        const existing = fs.readFileSync(outFile);
        const existingSha = sha256Hex(existing);
        checkVerdict = existingSha === chosenSha;
        console.log(TAG + " CHECK existing=" + outFile + " sha256=" + existingSha);
        console.log(TAG + " CHECK recomputed          sha256=" + chosenSha);
        if (!checkVerdict) fail("--check 不一致：重算产物与磁盘上的包不同（输入变了、脚本变了，或压缩实现变了）");
    } else {
        fs.mkdirSync(outDir, { recursive: true });
        fs.writeFileSync(outFile, chosen.buffer);
    }

    // 9) 诊断（都不影响产物字节）
    const dexdump = options.dexdump ? findDexdump() : null;
    const probe = detectProbeMethods(dexEntry, entryClass, ["ping", "nativePing"], dexdump);
    if (probe) {
        console.log(TAG + " INFO 入口探活方法（dexdump 实测）：" + probe.map((p) => p.name + "=" + (p.present ? "有" : "无")).join(" "));
        if (probe.some((p) => !p.present)) {
            console.log(TAG + " INFO 清单不写 entry.ping/nativePing ⇒ 默认值就是 ping/nativePing（ComponentManifest:243-250）；"
                + "当前入口类没有它们 ⇒ PoC 的 probe() 会报 ENTRY_METHOD_NOT_FOUND（属预期，生产路径走 entry.method=loadDefault）");
        }
    } else if (options.dexdump) {
        console.log(TAG + " INFO dexdump 不可用 ⇒ 跳过入口探活方法探测（不影响产物）");
    }
    const shippedNames = new Set(shippedLibs.map((name) => name.split("/").pop()));
    const neededGaps = [];
    for (const name of shippedLibs) {
        const info = elfInfo(files.get(name));
        const missing = info.needed.filter((dep) => !SYSTEM_LIB.test(dep) && !shippedNames.has(dep));
        if (missing.length > 0) neededGaps.push(name + " 依赖未随包：" + missing.join(","));
    }
    if (neededGaps.length > 0) {
        console.log(TAG + " WARN DT_NEEDED 未随包：" + neededGaps.length + " 个库有依赖不在包里：");
        for (const gap of neededGaps) console.log(TAG + "      - " + gap);
        console.log(TAG + "      说明：本包 native.load=host ⇒ 宿主用绝对路径 System.load，落**宿主进程命名空间**"
            + "（含宿主 APK 的 lib/arm64-v8a，libopencv_* 在那儿）⇒ 这些依赖本应由宿主提供；"
            + "若改回 load=component（组件自己的 DexClassLoader 命名空间只有组件 lib 目录 + 系统目录，真机实测 design §3.3-1）"
            + "则 dlopen 会报 library not found。属**未验证边界**，见 README。");
    }
    if (undeclaredLibs.length > 0) {
        console.log(TAG + " WARN 这些库随包但**没写进** native.libraries：" + undeclaredLibs.join(",")
            + "（当前 ComponentManifest.SAFE_NAME=" + manifestRule.source + " 拒了它们 ⇒ 写进去会被真 Java 校验器报 "
            + "MANIFEST_BAD_LIBRARY_NAME；随包是冗余保险，实测 libppocr.so 的 DT_NEEDED 不含 libc++_shared；"
            + "要声明就得先放宽那条正则，见 README §已知契约缺口）");
    }

    // 10) 报告
    const totalBytes = [...files.values()].reduce((sum, data) => sum + data.length, 0) + Buffer.byteLength(manifestText);
    console.log(TAG + " source=" + report.source + (report.apk ? " apk=" + report.apk.file + " bytes=" + report.apk.bytes + " sha256=" + shortHex(report.apk.sha256) : ""));
    console.log(TAG + " manifest id=" + id + " version=" + version + " versionCode=" + versionCode + " abi=" + abi
        + " entry=" + entryClass + "#" + entryMethod + " libraries=" + JSON.stringify(declaredLibs));
    console.log(TAG + " entries (" + (files.size + 1) + " 条 / " + totalBytes + " B 未压缩):");
    const allEntries = [{ name: MANIFEST_NAME, data: Buffer.from(manifestText, "utf8") }, ...[...files.keys()].sort().map((name) => ({ name, data: files.get(name) }))];
    for (const entry of allEntries) {
        const sha = sha256Hex(entry.data);
        console.log("  " + entry.name.padEnd(52) + String(entry.data.length).padStart(10) + " B  sha256=" + shortHex(sha));
    }
    console.log(TAG + " size: store=" + storeBuild.buffer.length + " B  deflate=" + deflateBuild.buffer.length
        + " B  (Δ=" + (storeBuild.buffer.length - deflateBuild.buffer.length) + " B, " + options.compress + " 落盘)");
    console.log(TAG + " zip sha256=" + chosenSha + "  bytes=" + chosen.buffer.length);
    console.log(TAG + " OUT " + (options.check ? "(check 模式，未写盘)" : outFile));
    if (lockChecked.length > 0) {
        console.log(TAG + " payload lock OK 对账 " + lockChecked.length + " 项（" + rel(lockPath) + "）");
    }

    if (options.json) {
        console.log(JSON.stringify({
            ok: true,
            out: options.check ? null : outFile,
            zipSha256: chosenSha,
            bytes: chosen.buffer.length,
            bytesStore: storeBuild.buffer.length,
            bytesDeflate: deflateBuild.buffer.length,
            manifest: JSON.parse(manifestText),
            checkVerdict,
            elapsedMs: Date.now() - startedAt
        }));
    }
    process.exit(0);
}

if (process.argv[1] && import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href) main();
