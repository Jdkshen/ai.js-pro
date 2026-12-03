#!/usr/bin/env node
// tools/components/build-apkbuild-component.mjs —— 把 plugins/apkbuilder-plugin 打**文件形态组件包**（task-151 任务 A）。
// 2026-11-17 生产自动下载用 --include-template，并按模板实际架构传 --abi；
// 默认无模板小包保留供指纹/体积实验，不能据 installed=true 宣称已接管打包。见 README 顶部更新。
//
// 一句话：同一个插件源码，既编得出 APK（gradle 既有路径，装 APK 拿 PackageManager 里的 assets），
// 也打得出契约 zip（本脚本）。本脚本**不重编译任何 Java**，只把「插件构建产物」按契约重新装箱。
//
// 输入（按 --source 选）：
//   apk            plugins/apkbuilder-plugin/build/outputs/apk/release/apkbuilder-plugin-release.apk（默认）
//                  取的条目：classes*.dex / assets/**（模板、模板指纹、脚本）
//                  扔掉：AndroidManifest.xml、resources.arsc、META-INF/**（文件形态没有安装态，design §0.1 ①）
//   intermediates  build/intermediates/{dex/release/mergeDexRelease, assets/release/mergeReleaseAssets}
//
// 输出（默认目录 .artifacts/apkbuilder-component-pack-<YYYYMMDD>/）：
//   apkbuilder-component-<version>.zip   根目录 = 组件版本目录的形状（契约 §2.1/§2.3）：
//       component.json  dex/classes.dex  assets/scripts/index.js  assets/template-manifest.json
//       （--include-template 时再加 assets/template.apk）
//
// ===== 体积决策（task-151 的硬要求：拿实测体积说话，别默认选大的）=====
// 实测（本机 2026-11-16，Node v24，同一份 77,977,852 B 的 template.apk）：
//   · 组件**不带**模板：store 9,149 B / deflate 5,373 B
//   · 组件**带**模板：  store 77,987,297 B / deflate 75,869,387 B
//   · 模板本身 deflate 只省 2,114,031 B（77,977,852 → 75,863,821，97.29% 仍要传）
//   ⇒ **默认不带模板**（--include-template 才带）。理由见 README-apkbuilder.md §3：
//     ① 模板不是「组件私货」，它是 :inrt 的构建产物，宿主**已经**有一份瘦身模板（apps/app/src/main/assets/template.apk
//        15,935,039 B）并且默认路径就在用它（ApkBuilderPluginHelper.openTemplateSelection:96-113）；
//     ② 78 MB 进 zip 只省 2.1 MB 压缩率，但真机上要付「下载 78 MB + 解压再占 78 MB」双份磁盘；
//     ③ 模板与组件版本**无关**（template-manifest.json 的 templateVersion=1.0.2-265 才是它的指纹），
//        打进组件 ⇒ 每次组件升级都要重下 78 MB，而模板可以跨版本复用；
//     ④ 档案形态下宿主本来就要「原地读文件」而不是复制（design §4.3 风险①）⇒ 模板该由「文件渠道」给，
//        组件清单只声明**期望指纹**（bytes/sha256/templateVersion），两边对不上就点名报错。
//
// 契约对齐（不另造）：
//   · ComponentManifest.java（299 行，task-148 冻结）：字段与正则逐条对齐，见 tools/components/lib/component-format.mjs
//   · ComponentArchive.java：限额 4096 条 / 单 128MiB / 总 512MiB（:29-31），条目名安全（:130-139）
//   · 设计方案 §2.2 字段口径表 / §2.3 发布包形状 / §4.3 APK 打包组件结论（task-147）
//   · 入口是**读源码定的**：plugins/apkbuilder-plugin/.../PluginRegistry.java 的
//     public static Object loadDefault(Context hostContext, Context pluginContext, Object runtime, Object scope)
//     （AndroidManifest.xml 的 org.autojs.plugin.sdk.registry 也指向这个类）
//   · 模板最小字节数读盘上的 ApkBuilderPlugin.java 的 TEMPLATE_MIN_BYTES（:35），不写死
//
// 用法：
//   node tools/components/build-apkbuild-component.mjs                    # 默认：不带模板（推荐）
//   node tools/components/build-apkbuild-component.mjs --check            # 只重算并与既有包逐字节比对
//   node tools/components/build-apkbuild-component.mjs --include-template # 另一种形态：模板随包（大 78 MB）
//   node tools/components/build-apkbuild-component.mjs --compress store --out output/x
//   node tools/components/build-apkbuild-component.mjs --help
//
// 退出码：0 = 成功/校验一致；1 = 失败（点名哪一条）。
import fs from "node:fs";
import path from "node:path";
import { execFileSync } from "node:child_process";
import process from "node:process";
import { pathToFileURL } from "node:url";
import { sha256Hex, shortHex } from "../lib/sha256.mjs";
import { readJson } from "../lib/paths.mjs";
import {
    MANIFEST_NAME, buildZip, readZip, validateManifest, manifestJson, dexInfo,
    readManifestSafeNameRule, readTemplateMinBytes, probeZipMagic
} from "./lib/component-format.mjs";
import { findDexdump, runDexDump, parseDexDumpClasses } from "./lib/component-verify.mjs";

const ROOT = process.cwd();
const PLUGIN_DIR = "plugins/apkbuilder-plugin";
const TAG = "[apkbuilder-pack]";

/** 入口类/方法：源码真值（PluginRegistry.java:23），见文件头。 */
const ENTRY_CLASS = "com.jdkshen.apkbuilder.plugin.PluginRegistry";
const ENTRY_METHOD = "loadDefault";
/** 资产约定：template.apk 是模板本体（ApkBuilderPlugin.java:33），template-manifest.json 是模板指纹（:inrt 生成）。 */
const TEMPLATE_ASSET = "assets/template.apk";
const TEMPLATE_MANIFEST_ASSET = "assets/template-manifest.json";
const SUPPORTED_ABIS = ["arm64-v8a", "armeabi-v7a", "x86", "x86_64"];
/** 脚本目录（ApkBuilderPlugin.ASSETS_SCRIPT_DIR="scripts" → assets/scripts/index.js）。 */
const SCRIPTS_INDEX = "assets/scripts/index.js";

const USAGE = [
    "用法：node tools/components/build-apkbuild-component.mjs [选项]",
    "",
    "  --apk <path>             指定插件 APK（默认 plugins/apkbuilder-plugin/build/outputs/apk/release/apkbuilder-plugin-release.apk）",
    "  --source apk|intermediates|auto   输入来源（默认 auto：有 APK 用 APK，否则用构建中间产物）",
    "  --template <path>        覆盖模板来源（默认取输入里的 assets/template.apk）",
    "  --include-template       模板随包（默认**不带**，理由见文件头「体积决策」/ README-apkbuilder.md §3）",
    "  --out <dir>              输出目录（默认 .artifacts/apkbuilder-component-pack-<YYYYMMDD>）",
    "  --version <v>            覆盖清单 version（默认取 APK badging → plugin-release/plugins.json）",
    "  --version-code <n>       覆盖清单 versionCode（同上优先级）",
    "  --min-app-version <n>    覆盖 component.json.minAppVersion（非负安全整数；默认 plugin.json.minAppVersion）",
    "  --id <id>                覆盖清单 id（默认取 plugin.json 的 id）",
    "  --abi <abi>              显式标注组件适用 ABI（arm64-v8a|armeabi-v7a|x86|x86_64）；省略不写 native.abi",
    "  --compress deflate|store zip 压缩方式（默认 deflate）",
    "  --check                  只重算不落盘：与 --out 里既有 zip 逐字节比对（确定性证明）",
    "  --no-volume-report       不构建「另一种形态」的对照包（省 ~2s；默认会做，用来给体积决策出数）",
    "  --no-dexdump             不调 dexdump 做入口类/方法探测（只影响日志，不影响产物字节）",
    "  --json                   机器可读输出（最后一行 JSON）",
    "  --help                   本说明"
].join("\n");

function fail(message) {
    console.error(TAG + " FAIL " + message);
    process.exit(1);
}

export function parseArgs(argv) {
    const options = {
        apk: null, source: "auto", template: null, includeTemplate: false, out: null,
        version: null, versionCode: null, minAppVersion: null, id: null, abi: null, compress: "deflate",
        check: false, volumeReport: true, dexdump: true, json: false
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
        else if (arg === "--template") options.template = next();
        else if (arg === "--include-template") options.includeTemplate = true;
        else if (arg === "--out") options.out = next();
        else if (arg === "--version") options.version = next();
        else if (arg === "--version-code") options.versionCode = Number(next());
        else if (arg === "--min-app-version") {
            try { options.minAppVersion = resolveMinAppVersion(next()); }
            catch (error) { fail(error.message); }
        }
        else if (arg === "--id") options.id = next();
        else if (arg === "--abi") options.abi = next();
        else if (arg === "--compress") options.compress = next();
        else if (arg === "--check") options.check = true;
        else if (arg === "--no-volume-report") options.volumeReport = false;
        else if (arg === "--no-dexdump") options.dexdump = false;
        else if (arg === "--json") options.json = true;
        else if (arg === "--help" || arg === "-h") { console.log(USAGE); process.exit(0); }
        else fail("未知参数：" + arg + "（--help 看用法）");
    }
    if (options.compress !== "deflate" && options.compress !== "store") fail("--compress 只能是 deflate 或 store");
    if (!["auto", "apk", "intermediates"].includes(options.source)) fail("--source 只能是 auto/apk/intermediates");
    if (options.abi !== null && !SUPPORTED_ABIS.includes(options.abi)) fail("--abi 只能是 " + SUPPORTED_ABIS.join("|"));
    return options;
}

/** Preserve the source default while allowing an explicit zero override. */
export function resolveMinAppVersion(override, fallback = 0) {
    if (override == null) return fallback || 0;
    const value = typeof override === "number" ? override : (/^[0-9]+$/.test(override) ? Number(override) : NaN);
    if (!Number.isSafeInteger(value) || value < 0) throw new Error("--min-app-version 必须为非负安全整数");
    return value;
}

/** ABI also constrains an asset-only template package; native.load remains none. */
export function nativeDeclaration(abi = null) {
    if (abi !== null && !SUPPORTED_ABIS.includes(abi)) throw new Error("--abi 只能是 " + SUPPORTED_ABIS.join("|"));
    const declaration = { load: "none", libraries: [] };
    if (abi !== null) declaration.abi = abi;
    return declaration;
}

function today() {
    const now = new Date();
    const pad = (n) => String(n).padStart(2, "0");
    return "" + now.getFullYear() + pad(now.getMonth() + 1) + pad(now.getDate());
}

function rel(target) {
    return path.relative(ROOT, target).split(path.sep).join("/");
}

/** 找 aapt2（可选：只用来核对 versionName/versionCode，找不到就退回 plugin-release/plugins.json）。 */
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
        // local.properties 读不到就用环境变量（与 build-ocr-component.mjs 同策略）
    }
    if (sdk) {
        const bt = path.join(sdk, "build-tools");
        if (fs.existsSync(bt)) {
            for (const version of fs.readdirSync(bt).sort().reverse()) {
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

/** 收集输入文件：返回 Map<组件内相对路径, Buffer> + 来源描述。 */
function collectInputs(options) {
    const pluginJsonPath = path.join(ROOT, PLUGIN_DIR, "plugin.json");
    if (!fs.existsSync(pluginJsonPath)) fail("找不到 " + PLUGIN_DIR + "/plugin.json（请从仓库根运行）");
    const pluginJson = readJson(pluginJsonPath);

    const defaultApk = path.join(ROOT, PLUGIN_DIR, "build/outputs/apk/release/apkbuilder-plugin-release.apk");
    let source = options.source;
    if (source === "auto") source = fs.existsSync(defaultApk) ? "apk" : "intermediates";

    const files = new Map();
    const report = { source, pluginJson, notes: [] };

    if (source === "apk") {
        const apkFile = options.apk ? path.resolve(ROOT, options.apk) : defaultApk;
        if (!fs.existsSync(apkFile)) {
            fail("找不到插件 APK：" + apkFile + "（先构建插件，或 --source intermediates / --apk <path>）");
        }
        const apkBuffer = fs.readFileSync(apkFile);
        const apkProbe = probeZipMagic(apkBuffer);
        if (!apkProbe.ok) fail("输入 APK 不是有效 zip：" + apkProbe.detail);
        let apkZip;
        try {
            apkZip = readZip(apkBuffer);
        } catch (error) {
            fail("读 APK 条目失败（" + rel(apkFile) + "）：" + (error && error.message ? error.message : error));
        }
        const dexEntries = apkZip.entries.filter((entry) => /^classes\d*\.dex$/.test(entry.name));
        if (dexEntries.length === 0) fail("APK 里没有 classes*.dex：" + rel(apkFile));
        if (dexEntries.length > 1) {
            fail("APK 里有 " + dexEntries.length + " 个 dex（" + dexEntries.map((entry) => entry.name).join(",")
                + "）；v1 契约的 entry.dex 只指一个文件 ⇒ 多 dex 未支持，请用 release 单 dex 产物");
        }
        files.set("dex/classes.dex", dexEntries[0].data);
        for (const entry of apkZip.entries) {
            if (entry.name.startsWith("assets/")) files.set(entry.name, entry.data);
        }
        // 零 native 是**这个插件的既成事实**（AndroidManifest 无 Service/Provider，build.gradle 只有 abiFilters、
        // 没有 jniLibs）。万一将来加了 .so，别静默丢掉：契约里那条 native 段必须由人决定（load/abi/libraries）。
        const natives = apkZip.entries.filter((entry) => /^lib\/.*\.so$/.test(entry.name));
        if (natives.length > 0) {
            fail("APK 里有 " + natives.length + " 个 native 库（" + natives.map((entry) => entry.name).join(",")
                + "）；本脚本按「零 native」构图（native.load=none）⇒ 要么补 native 段，要么先确认它们不该随包");
        }
        report.apk = { file: rel(apkFile), bytes: apkBuffer.length, sha256: sha256Hex(apkBuffer) };
    } else {
        const dexFile = path.join(ROOT, PLUGIN_DIR, "build/intermediates/dex/release/mergeDexRelease/classes.dex");
        const assetsDir = path.join(ROOT, PLUGIN_DIR, "build/intermediates/assets/release/mergeReleaseAssets");
        if (!fs.existsSync(dexFile)) fail("找不到 dex 中间产物：" + rel(dexFile) + "（先构建插件 release，或 --source apk）");
        if (!fs.existsSync(assetsDir)) fail("找不到 assets 中间产物：" + rel(assetsDir));
        files.set("dex/classes.dex", fs.readFileSync(dexFile));
        const walk = (dir) => {
            for (const entry of fs.readdirSync(dir, { withFileTypes: true }).sort((a, b) => (a.name < b.name ? -1 : 1))) {
                const full = path.join(dir, entry.name);
                if (entry.isDirectory()) walk(full);
                else files.set("assets/" + rel(full).slice(rel(assetsDir).length + 1), fs.readFileSync(full));
            }
        };
        walk(assetsDir);
        report.intermediates = { dex: rel(dexFile), assets: rel(assetsDir) };
    }
    return { files, report, pluginJson };
}

/**
 * 入口类/方法真的在 dex 里（dexdump 权威）。只做日志诊断——产物字节与它无关
 * （verify-component.mjs 里也会在离线校验时再查一遍，这里是为了打包当场就能看到）。
 */
function probeEntry(dexData, dexdump) {
    if (!dexdump) return { skipped: true, detail: "dexdump 不可用 ⇒ 跳过入口类探测（不影响产物）" };
    const dump = runDexDump(dexdump, dexData, ["-d"]);
    if (!dump.ok) return { skipped: true, detail: "dexdump 执行失败 ⇒ 跳过入口类探测：" + dump.error };
    const classes = parseDexDumpClasses(dump.text);
    const descriptor = "L" + ENTRY_CLASS.replace(/\./g, "/") + ";";
    const methods = classes.get(descriptor);
    if (!methods) return { ok: false, detail: "dex 里没有 " + descriptor + "（dex 内类数=" + classes.size + "）" };
    const missingProbes = ["ping", "nativePing"].filter((name) => !methods.has(name));
    return {
        ok: true,
        declared: methods.has(ENTRY_METHOD),
        methods: [...methods].sort(),
        missingProbes,
        detail: descriptor + " 方法=[" + [...methods].sort().join(",") + "]"
            + "；entry.method=" + ENTRY_METHOD + (methods.has(ENTRY_METHOD) ? " 在" : " **不在**")
    };
}

function main() {
    const options = parseArgs(process.argv.slice(2));
    const startedAt = Date.now();

    // 0) 前置：必须在仓库根（否则相对路径全错）
    if (!fs.existsSync(path.join(ROOT, "modules/engine/src/main/java/com/stardust/autojs/components/ComponentManifest.java"))) {
        fail("请在仓库根运行（当前目录=" + ROOT + "）：找不到 components/ComponentManifest.java");
    }
    const safeNameRule = readManifestSafeNameRule(ROOT);
    const templateMinBytes = readTemplateMinBytes(ROOT);
    if (!templateMinBytes.ok) {
        console.log(TAG + " WARN 读不到 " + templateMinBytes.file + " 的 TEMPLATE_MIN_BYTES ⇒ 退回内置 " + templateMinBytes.bytes + " B");
    }

    // 1) 收集输入
    const { files, report, pluginJson } = collectInputs(options);

    // 2) 模板：来源 = 输入里的 assets/template.apk（或 --template 覆盖）
    let templateData = files.get(TEMPLATE_ASSET) || null;
    if (options.template) {
        const templatePath = path.resolve(ROOT, options.template);
        if (!fs.existsSync(templatePath)) fail("--template 指向的文件不存在：" + templatePath);
        templateData = fs.readFileSync(templatePath);
        report.templateOverride = rel(templatePath);
    }
    if (!templateData) {
        fail("输入里没有 " + TEMPLATE_ASSET + "（模板是这组件的本体，必须能拿到：用 --template 指定，或先构建插件 release）");
    }
    const templateProbe = probeZipMagic(templateData);
    if (!templateProbe.ok) fail("模板不是有效 zip（" + templateProbe.detail + "）；:inrt 产物损坏？");
    if (templateData.length < templateMinBytes.bytes) {
        fail("模板只有 " + templateData.length + " B < ApkBuilderPlugin.TEMPLATE_MIN_BYTES=" + templateMinBytes.bytes
            + "（Java 侧会直接抛「模板大小异常」）");
    }

    // 3) 模板指纹（assets/template-manifest.json，由 :inrt 的 buildApkPlugin 生成）
    let templateManifestText = null;
    let templateManifest = null;
    const templateManifestData = files.get(TEMPLATE_MANIFEST_ASSET) || null;
    if (templateManifestData) {
        try {
            templateManifest = JSON.parse(templateManifestData.toString("utf8"));
            templateManifestText = templateManifestData.toString("utf8");
        } catch (error) {
            fail(TEMPLATE_MANIFEST_ASSET + " 不是合法 JSON：" + (error && error.message ? error.message : error));
        }
    } else {
        console.log(TAG + " WARN 输入里没有 " + TEMPLATE_MANIFEST_ASSET + " ⇒ 清单里只有模板字节数/sha256，没有 templateVersion 指纹");
    }
    if (templateManifest) {
        if (Number(templateManifest.templateBytes) !== templateData.length) {
            fail("模板字节数对不上：" + TEMPLATE_MANIFEST_ASSET + ".templateBytes=" + templateManifest.templateBytes
                + " ≠ 实际模板 " + templateData.length + " B ⇒ 模板与指纹不是同一次 :inrt 产物（重跑 "
                + "tools/build-slim-template.ps1 / :inrt:buildApkPlugin，不要手拼）");
        }
        if (!templateManifest.templateVersion) {
            console.log(TAG + " WARN " + TEMPLATE_MANIFEST_ASSET + " 没有 templateVersion（指纹不完整）");
        }
    }

    // 4) 契约硬检查：dex / 脚本目录 / 零 native
    const dexData = files.get("dex/classes.dex");
    if (!dexData) fail("输入里没有 dex/classes.dex");
    const dexProbe = dexInfo(dexData);
    if (!dexProbe.isDex) fail("classes.dex 不是合法 dex：" + dexProbe.detail);
    if (!files.has(SCRIPTS_INDEX)) {
        fail("组件包里没有 " + SCRIPTS_INDEX + "（ApkBuilderPlugin.getAssetsScriptDir() 返回 \"scripts\"，脚本入口必须随包）");
    }
    const shippedLibs = [...files.keys()].filter((name) => /^lib\//.test(name) && name.endsWith(".so"));
    if (shippedLibs.length > 0) fail("payload 里出现 native 库：" + shippedLibs.join(",") + "（本组件按零 native 构图）");

    // 4.1) 入口真实存在（源码 + dex 两处，任一处不符就点名）
    const entrySourceFile = path.join(ROOT, PLUGIN_DIR, "src/main/java/com/jdkshen/apkbuilder/plugin/PluginRegistry.java");
    if (fs.existsSync(entrySourceFile)) {
        const sourceText = fs.readFileSync(entrySourceFile, "utf8");
        if (!new RegExp("public\\s+static\\s+Object\\s+" + ENTRY_METHOD + "\\s*\\(").test(sourceText)) {
            fail("PluginRegistry.java 里找不到 public static Object " + ENTRY_METHOD + "( ⇒ 入口变了？请同步 ENTRY_METHOD/ENTRY_CLASS");
        }
    } else {
        console.log(TAG + " WARN 找不到 " + rel(entrySourceFile) + " ⇒ 跳过入口源码核对（只保留 dex 探测）");
    }
    const dexdump = options.dexdump ? findDexdump() : null;
    const entryProbe = probeEntry(dexData, dexdump);
    if (entryProbe.ok === false) fail("入口探测失败：" + entryProbe.detail);
    if (entryProbe.ok && entryProbe.declared === false) fail("dex 里入口类没有 " + ENTRY_METHOD + "（" + entryProbe.detail + "）");

    // 5) 版本/包名：优先 APK badging，其次 plugin-release/plugins.json，最后 --version
    const aapt2 = findAapt2();
    const badging = report.apk ? readApkBadging(path.join(ROOT, report.apk.file), aapt2) : null;
    if (report.apk && !badging) console.log(TAG + " WARN aapt2 不可用或 badging 失败 ⇒ version/versionCode 退回 plugins.json / 命令行");
    let releaseEntry = null;
    const releaseManifestPath = path.join(ROOT, "plugin-release/plugins.json");
    if (fs.existsSync(releaseManifestPath)) {
        const release = readJson(releaseManifestPath);
        releaseEntry = (release.plugins || []).find((plugin) => plugin.id === (options.id || pluginJson.id)) || null;
    }
    const version = options.version || (badging && badging.versionName) || (releaseEntry && releaseEntry.version) || null;
    if (!version) fail("拿不到版本号：请用 --version 指定（APK badging 与 plugins.json 都不可用）");
    const versionCode = options.versionCode != null
        ? options.versionCode
        : ((badging && badging.versionCode) || (releaseEntry && releaseEntry.versionCode) || 0);
    const id = options.id || pluginJson.id;
    if (!id) fail("拿不到组件 id（plugin.json 没有 id）");
    if (badging && pluginJson.package && badging.packageName !== pluginJson.package) {
        console.log(TAG + " WARN APK 包名 " + badging.packageName + " ≠ plugin.json package " + pluginJson.package);
    }
    if (releaseEntry && releaseEntry.version !== version) {
        console.log(TAG + " WARN plugin-release/plugins.json 里 " + id + " 的 version=" + releaseEntry.version
            + " ≠ 产物 version=" + version + "（发布清单可能没重生成）");
    }

    // 6) 组装两种形态（带/不带模板），只把选定那种写盘
    const templateSha = sha256Hex(templateData);
    const externalChannels = [
        "宿主内建瘦身模板 assets/template.apk（15.9 MB 随主程序，ApkBuilderPluginHelper.openTemplateSelection:96-113 的默认档）",
        "宿主缓存 files/apk-builder/<hostVersionCode>/template.apk（ApkBuilderPluginHelper:257-259）",
        "/sdcard/template.apk 手动放置（ApkBuilderPluginHelper:252-254，forceBundled=false 时的第一档）",
        "独立下载的 template.apk（= 本脚本 --include-template 打出的组件里的 assets/template.apk，或 :inrt:assembleRelease 产物）"
    ];

    function assemble(includeTemplate) {
        const payload = new Map(files);
        if (!includeTemplate) payload.delete(TEMPLATE_ASSET); // 默认路径：模板不进组件包，清单只声明期望指纹
        const filesMap = {};
        for (const name of [...payload.keys()].sort()) filesMap[name] = sha256Hex(payload.get(name));
        const manifest = {
            schema: 1,
            id,
            version,
            entry: { dex: "dex/classes.dex", class: ENTRY_CLASS, method: ENTRY_METHOD },
            native: nativeDeclaration(options.abi),
            displayName: pluginJson.displayName || "",
            versionCode,
            minAppVersion: resolveMinAppVersion(options.minAppVersion, pluginJson.minAppVersion),
            requiresRestart: pluginJson.requiresRestart !== false,
            assetsScriptDir: "scripts",
            template: {
                asset: TEMPLATE_ASSET,
                present: includeTemplate,
                bytes: templateData.length,
                sha256: templateSha,
                minBytes: templateMinBytes.bytes,
                minBytesSource: "ApkBuilderPlugin.java TEMPLATE_MIN_BYTES = " + templateMinBytes.source,
                templateVersion: templateManifest && templateManifest.templateVersion ? templateManifest.templateVersion : "",
                templateManifest: templateManifestData ? TEMPLATE_MANIFEST_ASSET : "",
                nodeRuntimeManifest: templateManifest && templateManifest.nodeRuntimeManifest ? templateManifest.nodeRuntimeManifest : "",
                externalChannels: includeTemplate ? [] : externalChannels,
                note: includeTemplate
                    ? "模板随包（assets/template.apk）。宿主可直接原地读，不必复制 78 MB 到 files/apk-builder/。"
                    : "模板**不随包**：文件形态只声明期望指纹（bytes/sha256/templateVersion）。模板由宿主内建/缓存/独立下载提供；"
                        + "对不上 bytes/sha256 就该点名报错，不要退回「装个 APK」。"
            },
            notes: pluginJson.notes || "",
            source: report.apk
                ? { kind: "apk", file: report.apk.file, bytes: report.apk.bytes, sha256: report.apk.sha256 }
                : { kind: "intermediates", dex: report.intermediates.dex, assets: report.intermediates.assets },
            files: filesMap
        };
        const manifestText = manifestJson(manifest);
        try {
            validateManifest(JSON.parse(manifestText), { safeNamePattern: safeNameRule.pattern });
        } catch (error) {
            fail("生成的清单不满足 v1 规则（这是脚本 bug，不是产物 bug）：" + (error && error.message ? error.message : error));
        }
        if (Buffer.byteLength(manifestText, "utf8") > 64 * 1024) fail("component.json 超过 64KiB 上限（ComponentManifest.MAX_MANIFEST_BYTES）");
        const entries = [{ name: MANIFEST_NAME, data: Buffer.from(manifestText, "utf8") }];
        for (const name of [...payload.keys()].sort()) entries.push({ name, data: payload.get(name) });
        return { manifest, manifestText, entries, payload, uncompressed: entries.reduce((sum, entry) => sum + entry.data.length, 0) };
    }

    const chosen = assemble(options.includeTemplate);
    const compressMode = options.compress === "store" ? "store" : "deflate";
    const buildOnce = () => (compressMode === "store"
        ? buildZip(chosen.entries, { compress: "store" })
        : buildZip(chosen.entries, { compress: "deflate", level: 9 }));
    const built = buildOnce();
    const again = buildOnce();
    if (sha256Hex(again.buffer) !== sha256Hex(built.buffer)) fail("确定性自检失败：同样输入两次 " + compressMode + " 构建 sha256 不同");
    const chosenSha = sha256Hex(built.buffer);

    // 7) 体积决策的实测对照（另一种形态：带↔不带模板）
    let counterfactual = null;
    if (options.volumeReport) {
        const other = assemble(!options.includeTemplate);
        const otherStore = buildZip(other.entries, { compress: "store" });
        const otherDeflate = buildZip(other.entries, { compress: "deflate", level: 9 });
        counterfactual = {
            includeTemplate: !options.includeTemplate,
            bytesStore: otherStore.buffer.length,
            bytesDeflate: otherDeflate.buffer.length,
            uncompressed: other.uncompressed
        };
    }

    // 8) 输出（--check 只比对不落盘）
    const outDir = options.out ? path.resolve(ROOT, options.out) : path.join(ROOT, ".artifacts/apkbuilder-component-pack-" + today());
    const outFile = path.join(outDir, id + "-component-" + version + ".zip");
    let checkVerdict = null;
    if (options.check) {
        if (!fs.existsSync(outFile)) fail("--check 需要既有包：" + rel(outFile));
        const existing = fs.readFileSync(outFile);
        const existingSha = sha256Hex(existing);
        checkVerdict = existingSha === chosenSha;
        console.log(TAG + " CHECK existing=" + rel(outFile) + " sha256=" + existingSha);
        console.log(TAG + " CHECK recomputed          sha256=" + chosenSha);
        if (!checkVerdict) fail("--check 不一致：重算产物与磁盘上的包不同（输入变了、参数变了（--include-template? --compress?），或压缩实现变了）");
    } else {
        fs.mkdirSync(outDir, { recursive: true });
        fs.writeFileSync(outFile, built.buffer);
    }

    // 9) 报告
    console.log(TAG + " source=" + report.source + (report.apk
        ? " apk=" + report.apk.file + " bytes=" + report.apk.bytes + " sha256=" + shortHex(report.apk.sha256)
        : " intermediates=dex:" + report.intermediates.dex + " assets:" + report.intermediates.assets)
        + (report.templateOverride ? " template=" + report.templateOverride : ""));
    console.log(TAG + " manifest id=" + id + " version=" + version + " versionCode=" + versionCode
        + " entry=" + ENTRY_CLASS + "#" + ENTRY_METHOD + " native.load=" + chosen.manifest.native.load
        + (chosen.manifest.native.abi ? " native.abi=" + chosen.manifest.native.abi : "")
        + " template.present=" + chosen.manifest.template.present);
    console.log(TAG + " 模板指纹 bytes=" + templateData.length + " sha256=" + templateSha
        + " templateVersion=" + (chosen.manifest.template.templateVersion || "<无>")
        + " minBytes=" + templateMinBytes.bytes + "（读自 " + templateMinBytes.file + "）");
    console.log(TAG + " entries (" + chosen.entries.length + " 条 / " + chosen.uncompressed + " B 未压缩):");
    for (const entry of chosen.entries) {
        console.log("  " + entry.name.padEnd(48) + String(entry.data.length).padStart(10) + " B  sha256=" + shortHex(sha256Hex(entry.data)));
    }
    const chosenStore = compressMode === "store" ? built.buffer.length : buildZip(chosen.entries, { compress: "store" }).buffer.length;
    const chosenDeflate = compressMode === "deflate" ? built.buffer.length : buildZip(chosen.entries, { compress: "deflate", level: 9 }).buffer.length;
    console.log(TAG + " size(" + (options.includeTemplate ? "带模板" : "不带模板") + "): store=" + chosenStore + " B  deflate=" + chosenDeflate
        + " B  (" + compressMode + " 落盘)");
    if (counterfactual) {
        const deltaStore = counterfactual.bytesStore - chosenStore;
        console.log(TAG + " size(" + (counterfactual.includeTemplate ? "带模板" : "不带模板") + "，对照): store="
            + counterfactual.bytesStore + " B  deflate=" + counterfactual.bytesDeflate + " B"
            + "  ⇒ 选定形态 " + (deltaStore <= 0 ? "省 " : "多 ") + Math.abs(deltaStore) + " B（store 口径）");
        console.log(TAG + " 体积决策：" + (options.includeTemplate
            ? "**本包带模板**（+78 MB）：仅当组件是模板的唯一分发渠道时才选它（离线/无更新源）；否则用默认不带模板。"
            : "**本包不带模板**（推荐）：模板由宿主内建瘦身模板/缓存/独立下载提供，清单里只有期望指纹；"
                + "78 MB 进 zip 只省 2.1 MB 压缩率，却要付下载+解压双份磁盘，且每次组件升级都要重下（模板与组件版本无关）。"));
        if (!options.includeTemplate) {
            console.log(TAG + " 外部渠道（ApkBuilderPluginHelper 现状，宿主侧不改行为）：");
            for (const channel of externalChannels) console.log(TAG + "   - " + channel);
        }
    }
    console.log(TAG + " 入口探测：" + entryProbe.detail);
    if (entryProbe.missingProbes && entryProbe.missingProbes.length > 0) {
        console.log(TAG + " INFO 入口类缺 PoC 探活方法 " + entryProbe.missingProbes.join(",")
            + " ⇒ 清单不写 entry.ping/nativePing 即默认值（ComponentManifest:243-250），PoC 的 probe() 会报 "
            + "ENTRY_METHOD_NOT_FOUND（属预期，生产路径走 entry.method=" + ENTRY_METHOD + "）");
    }
    console.log(TAG + " zip sha256=" + chosenSha + "  bytes=" + built.buffer.length);
    console.log(TAG + " OUT " + (options.check ? "(check 模式，未写盘)" : outFile));

    if (options.json) {
        console.log(JSON.stringify({
            ok: true,
            out: options.check ? null : outFile,
            zipSha256: chosenSha,
            bytes: built.buffer.length,
            bytesStore: chosenStore,
            bytesDeflate: chosenDeflate,
            templateIncluded: options.includeTemplate,
            template: {
                bytes: templateData.length,
                sha256: templateSha,
                templateVersion: chosen.manifest.template.templateVersion,
                minBytes: templateMinBytes.bytes
            },
            counterfactual,
            manifest: chosen.manifest,
            checkVerdict,
            elapsedMs: Date.now() - startedAt
        }));
    }
    process.exit(0);
}

if (process.argv[1] && import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href) main();
