// tools/components/lib/component-verify.mjs —— 文件形态组件包的**离线校验引擎**（无设备、无 gradle、无 Java）。
//
// 校验口径全部来自两条真值，不另造：
//   · ComponentManifest.java（299 行）/ ComponentArchive.java（235 行）：规则与限额（见 component-format.mjs 头注释）
//   · tools/fixtures/file-component/README.md §5 的失败码表：本脚本的每条 fail 都写清楚「真机上会报哪个 code」
//
// 三层证据：
//  1. 结构层：zip 能不能读（长度/CRC）、条目名安全、限额、清单规则（镜像 Java 校验器）
//  2. 内容层：entry.dex 存在且是 dex、入口类**真的在 dex 里**（dexdump 权威；没 dexdump 就退化成字符串池字节扫描）、
//              native 库齐全且是 AArch64 ELF、清单 files 逐文件 sha256 与包内实际一致（双向：不漏不多）
//  3. 装载风险层（只告警不失败）：DT_NEEDED 里未随包的库、4KB 页对齐、随包但未声明的 .so
//
//  4. 模板通道层（task-151 新增，见下面 ---- 10.5 节）：清单可选扩展字段 manifest.template 的两种合法形态
//     （模板随包 present=true / 模板走外部渠道 present=false + 期望指纹）都要判准，模板本体还要过 zip 与字节下限。
//
// 注意：**这里不验证「能不能真的装载」** —— DexClassLoader/System.load 只有真机能答
// （见 design §7.3 与 tools/fixtures/file-component/README.md §7）。本脚本只保证「包本身自洽且符合契约」。
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { execFileSync } from "node:child_process";
import { sha256Hex, shortHex } from "../../lib/sha256.mjs";
import {
    MANIFEST_NAME, MAX_ENTRIES, MAX_ENTRY_BYTES, MAX_TOTAL_BYTES, MAX_MANIFEST_BYTES,
    readZip, validateManifest, libraryRelativePath, dexInfo, dexContainsDescriptor, elfInfo, SYSTEM_LIB,
    readTemplateMinBytes, probeZipMagic, ComponentFormatError
} from "./component-format.mjs";

/** 组件包文件名约定：<id>-component-<version>.zip（build-ocr-component.mjs 的产物名）。 */
const FILE_NAME_PATTERN = /^([A-Za-z0-9._-]+)-component-([A-Za-z0-9._-]+)\.zip$/;


/** 找 dexdump（$DEXDUMP 优先，其次 local.properties 的 sdk.dir/build-tools/<版本>/dexdump）。找不到返回 null。 */
export function findDexdump(root = process.cwd()) {
    const candidates = [];
    if (process.env.DEXDUMP) candidates.push(process.env.DEXDUMP);
    let sdk = process.env.ANDROID_HOME || process.env.ANDROID_SDK_ROOT;
    try {
        const props = path.join(root, "local.properties");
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
            for (const version of fs.readdirSync(bt).sort().reverse()) {
                const exe = path.join(bt, version, process.platform === "win32" ? "dexdump.exe" : "dexdump");
                if (fs.existsSync(exe)) candidates.push(exe);
            }
        }
    }
    for (const candidate of candidates) {
        if (fs.existsSync(candidate)) return candidate;
    }
    return null;
}

/**
 * 从 dexdump -d 输出里解析「类描述符 → 方法名集合」。
 * dexdump 的块形状（本机 build-tools 34.0.0 实测）：
 *   Class #2 -
 *     Class descriptor  : 'Lorg/autojs/autojspro/plugin/ocr/Registry;'
 *     ...
 *       #0              : (in Lorg/autojs/autojspro/plugin/ocr/Registry;)
 *         name          : 'loadDefault'
 * 只用 'Class descriptor' 划块（避免把别类的方法算到入口类头上），并且**只收方法段里的 name**
 * —— dexdump 对字段也打 name : '...'，不区分段位的话 ABI/DEFAULT_BACKEND 这类字段会被当成方法。
 */
export function parseDexDumpClasses(dumpText) {
    const classes = new Map();
    let current = null;
    let section = "";
    for (const line of dumpText.split(/\r?\n/)) {
        const descriptor = /Class descriptor\s*:\s*'([^']+)'/.exec(line);
        if (descriptor) {
            current = descriptor[1];
            section = "";
            if (!classes.has(current)) classes.set(current, new Set());
            continue;
        }
        const sectionHeader = /^\s+(Static fields|Instance fields|Direct methods|Virtual methods)\b/.exec(line);
        if (sectionHeader) {
            section = sectionHeader[1].indexOf("fields") >= 0 ? "fields" : "methods";
            continue;
        }
        if (section !== "methods" || !current) continue;
        const name = /^\s+name\s+:\s*'([^']+)'/.exec(line);
        if (name) classes.get(current).add(name[1]);
    }
    return classes;
}

/** 跑 dexdump（写临时 dex 文件；用完删）。失败返回 {ok:false, error}，由调用方决定是否降级。 */
export function runDexDump(dexdumpPath, dexBuffer, args = ["-d"]) {
    const temp = fs.mkdtempSync(path.join(os.tmpdir(), "comp-verify-dex-"));
    const dexFile = path.join(temp, "classes.dex");
    try {
        fs.writeFileSync(dexFile, dexBuffer);
        const output = execFileSync(dexdumpPath, [...args, dexFile], { encoding: "utf8", maxBuffer: 128 * 1024 * 1024 });
        return { ok: true, text: output, dexFile };
    } catch (error) {
        return { ok: false, error: String(error && error.message ? error.message : error) };
    } finally {
        try { fs.rmSync(temp, { recursive: true, force: true }); } catch (ignored) { /* 清理失败不影响结论 */ }
    }
}

/**
 * 校验一个组件 zip。
 *
 * @param {Buffer} buffer 组件包字节
 * @param {{expectedId?: string, expectedVersion?: string, expectedSha256?: string,
 *          dexdumpPath?: string|null, skipDexDump?: boolean, archiveName?: string,
 *          safeNamePattern?: RegExp}} [options]
 * @returns {{ok: boolean, checks: {id: string, name: string, level: "pass"|"warn"|"fail", detail: string}[],
 *            stats: {entries: number, compressedBytes: number, uncompressedBytes: number},
 *            manifest: object|null, normalized: object|null}}
 */
export function verifyComponentZip(buffer, options = {}) {
    const checks = [];
    const push = (id, name, level, detail) => checks.push({ id, name, level, detail });
    const stats = { entries: 0, compressedBytes: buffer ? buffer.length : 0, uncompressedBytes: 0 };
    const result = { ok: false, checks, stats, manifest: null, normalized: null };

    // ---- 1) zip 可读（读的时候就顺带校验长度与 CRC，见 readZip 注释）
    let zip;
    try {
        zip = readZip(buffer, { checkLocalNames: true });
    } catch (error) {
        const detail = error instanceof ComponentFormatError
            ? error.code + " " + error.message
            : String(error && error.message ? error.message : error);
        push("zip", "zip 可读（含逐条 CRC32 校验）", "fail", detail + "（真机对应 ARCHIVE_* 失败码）");
        return result;
    }
    stats.entries = zip.entries.length;
    stats.uncompressedBytes = zip.entries.reduce((sum, entry) => sum + entry.size, 0);
    push("zip", "zip 可读（含逐条 CRC32 校验）", "pass",
        "entries=" + zip.entries.length + " compressed=" + stats.compressedBytes + " B uncompressed=" + stats.uncompressedBytes + " B");

    const byName = new Map(zip.entries.map((entry) => [entry.name, entry]));

    // ---- 2) 限额（ComponentArchive.java:29-31，超了真机会在解压时点名拒绝）
    const limitProblems = [];
    if (zip.entries.length > MAX_ENTRIES) limitProblems.push("条目数 " + zip.entries.length + " > " + MAX_ENTRIES);
    for (const entry of zip.entries) {
        if (entry.size > MAX_ENTRY_BYTES) limitProblems.push(entry.name + " 单条 " + entry.size + " > " + MAX_ENTRY_BYTES);
    }
    if (stats.uncompressedBytes > MAX_TOTAL_BYTES) limitProblems.push("总量 " + stats.uncompressedBytes + " > " + MAX_TOTAL_BYTES);
    push("limits", "解压限额（4096 条 / 单条 128MiB / 总量 512MiB）",
        limitProblems.length === 0 ? "pass" : "fail",
        limitProblems.length === 0 ? "全部在 ComponentArchive 限额内" : limitProblems.join("；"));

    // ---- 3) 条目名安全（ComponentArchive.java:130-139：含 .. / 绝对路径 / 反斜杠直接拒）
    const unsafe = zip.entries.filter((entry) => entry.name.includes("..") || entry.name.startsWith("/")
        || entry.name.includes("\\") || entry.name === "").map((entry) => entry.name);
    push("safe-names", "条目名安全（无 ..、绝对路径、反斜杠）",
        unsafe.length === 0 ? "pass" : "fail",
        unsafe.length === 0 ? "全部安全" : "不安全条目：" + unsafe.join(", ") + "（真机 ARCHIVE_UNSAFE_ENTRY）");

    // ---- 4) 清单存在、大小、JSON
    const manifestEntry = byName.get(MANIFEST_NAME);
    if (!manifestEntry) {
        push("manifest", "component.json 存在", "fail",
            "包里没有 " + MANIFEST_NAME + "（真机 ARCHIVE_ENTRY_MISSING / MANIFEST_NOT_FOUND）");
        return result;
    }
    if (manifestEntry.size > MAX_MANIFEST_BYTES) {
        push("manifest-size", "component.json 大小 ≤ 64KiB", "fail", manifestEntry.size + " B > " + MAX_MANIFEST_BYTES);
        return result;
    }
    let manifest;
    try {
        manifest = JSON.parse(manifestEntry.data.toString("utf8"));
    } catch (error) {
        push("manifest-json", "component.json 是合法 JSON", "fail", String(error && error.message ? error.message : error));
        return result;
    }
    result.manifest = manifest;
    push("manifest-json", "component.json 是合法 JSON", "pass", "bytes=" + manifestEntry.size);

    // ---- 5) 清单规则（镜像 ComponentManifest.parse）
    let normalized;
    try {
        normalized = validateManifest(manifest, options.safeNamePattern ? { safeNamePattern: options.safeNamePattern } : {});
        result.normalized = normalized;
        push("manifest-rules", "清单符合 v1 规则（镜像 ComponentManifest）", "pass",
            "id=" + normalized.id + " version=" + normalized.version
            + (normalized.resource ? " resource=" + normalized.resource : " entry=" + normalized.entryClass
            + "#" + (normalized.method || "<未声明 method>") + " native.load=" + normalized.nativeLoad
            + " abi=" + (normalized.nativeAbi || "<empty>") + " libraries=" + JSON.stringify(normalized.libraries)));
    } catch (error) {
        const code = error instanceof ComponentFormatError ? error.code : "MANIFEST_INVALID";
        push("manifest-rules", "清单符合 v1 规则（镜像 ComponentManifest）", "fail",
            code + " " + (error && error.message ? error.message : error));
        return result;
    }

    // ---- 6) 外部期望值
    if (options.expectedId && normalized.id !== options.expectedId) {
        push("expect-id", "清单 id 与期望一致", "fail", "清单=" + normalized.id + " 期望=" + options.expectedId);
    } else if (options.expectedId) {
        push("expect-id", "清单 id 与期望一致", "pass", normalized.id);
    }
    if (options.expectedVersion && normalized.version !== options.expectedVersion) {
        push("expect-version", "清单 version 与期望一致", "fail", "清单=" + normalized.version + " 期望=" + options.expectedVersion);
    } else if (options.expectedVersion) {
        push("expect-version", "清单 version 与期望一致", "pass", normalized.version);
    }
    if (options.expectedSha256) {
        const actual = sha256Hex(buffer);
        push("expect-sha256", "整包 sha256 与期望一致",
            actual === options.expectedSha256.toLowerCase() ? "pass" : "fail",
            "实际=" + actual + " 期望=" + options.expectedSha256.toLowerCase());
    }

    // ---- 7) 文件名 <id>-component-<version>.zip 与清单一致（发布物命名的防呆）
    if (options.archiveName) {
        const match = FILE_NAME_PATTERN.exec(options.archiveName);
        if (!match) {
            push("archive-name", "包文件名形如 <id>-component-<version>.zip", "warn",
                "文件名 " + options.archiveName + " 不匹配约定（不影响内容校验）");
        } else if (match[1] !== normalized.id || match[2] !== normalized.version) {
            push("archive-name", "包文件名形如 <id>-component-<version>.zip", "fail",
                "文件名 " + options.archiveName + " 与清单 id/version=" + normalized.id + "/" + normalized.version + " 不一致");
        } else {
            push("archive-name", "包文件名形如 <id>-component-<version>.zip", "pass", options.archiveName);
        }
    }

    // A resource archive has exactly one nonempty payload beside the manifest.
    // Check the entry count as well as the map so duplicate names cannot pass.
    if (normalized.resource) {
        const payload = byName.get(normalized.resource);
        const singleFile = zip.entries.length === 2 && payload && payload.size > 0;
        const matches = singleFile && sha256Hex(payload.data) === manifest.files[normalized.resource].toLowerCase();
        push("files-sha256", "唯一资源与清单 SHA-256 一致", matches ? "pass" : "fail",
            !singleFile ? "只允许 component.json 和非空的 " + normalized.resource
                : normalized.resource + (matches ? " 校验通过" : " SHA-256 不符"));
        if (singleFile && normalized.id === "apk-template") {
            const probe = probeZipMagic(payload.data);
            push("template-zip", "轻量模板 ZIP 格式", probe.ok ? "pass" : "fail", probe.detail);
        }
        result.ok = checks.every((check) => check.level !== "fail");
        return result;
    }

    // ---- 8) entry.dex
    const dexEntry = byName.get(normalized.dex);
    if (!dexEntry) {
        push("dex", "entry.dex 指向的文件在包里", "fail",
            "包里没有 " + normalized.dex + "（真机 DEX_MISSING）");
    } else {
        const probe = dexInfo(dexEntry.data);
        push("dex", "entry.dex 是合法 dex", probe.isDex ? "pass" : "fail",
            normalized.dex + " " + probe.detail + "（" + dexEntry.size + " B）");
        // ---- 9) 入口类/方法真的在 dex 里（dexdump 权威；没有就退化成字符串池扫描）
        const dexdump = options.skipDexDump ? null : (options.dexdumpPath || null);
        if (dexdump) {
            const dump = runDexDump(dexdump, dexEntry.data, ["-d"]);
            if (!dump.ok) {
                push("entry-class", "入口类在 dex 里（dexdump）", "warn", "dexdump 执行失败，改走字节扫描：" + dump.error);
            } else {
                const classes = parseDexDumpClasses(dump.text);
                const descriptor = "L" + normalized.entryClass.replace(/\./g, "/") + ";";
                const methods = classes.get(descriptor);
                if (!methods) {
                    push("entry-class", "入口类在 dex 里（dexdump）", "fail",
                        "dex 里没有 " + descriptor + "（真机 ENTRY_CLASS_NOT_FOUND）；dex 内类数=" + classes.size);
                } else {
                    push("entry-class", "入口类在 dex 里（dexdump）", "pass",
                        descriptor + " 方法数=" + methods.size + "：[" + [...methods].sort().join(",") + "]");
                    if (normalized.method) {
                        push("entry-method", "entry.method 在入口类里（dexdump）",
                            methods.has(normalized.method) ? "pass" : "fail",
                            "method=" + normalized.method + (methods.has(normalized.method) ? "" : " 不在 " + descriptor + " 声明的方法里"));
                    } else {
                        push("entry-method", "清单声明了 entry.method", "warn",
                            "清单没有 entry.method（生产装配需要它；PoC 不用）");
                    }
                    const missingProbes = [normalized.ping, normalized.nativePing].filter((name) => !methods.has(name));
                    if (missingProbes.length > 0) {
                        push("probe-methods", "PoC 探活方法 ping/nativePing", "warn",
                            "入口类缺 " + missingProbes.join(", ") + " ⇒ tools/fixtures/file-component 的 probe() 会报 "
                            + "ENTRY_METHOD_NOT_FOUND（生产路径反射 loadDefault，不受影响）");
                    } else {
                        push("probe-methods", "PoC 探活方法 ping/nativePing", "pass", "两个都在");
                    }
                }
            }
        } else {
            const hasClass = dexContainsDescriptor(dexEntry.data, normalized.entryClass);
            push("entry-class", "入口类在 dex 里（字节扫描，弱验证）",
                hasClass ? "pass" : "fail",
                (hasClass ? "字符串池命中 " : "字符串池没有 ") + "L" + normalized.entryClass.replace(/\./g, "/") + ";"
                + "（未用 dexdump；要权威结论请装 build-tools 或去掉 --no-dexdump）");
        }
    }

    // ---- 10) native：声明库齐全 + 未声明库 + ELF/AArch64 + 页对齐
    const declared = new Set(normalized.libraries);
    const libEntries = zip.entries.filter((entry) => /^lib\//.test(entry.name) && entry.name.endsWith(".so"));
    const missingLibs = [];
    for (const name of normalized.libraries) {
        const rel = libraryRelativePath(normalized.nativeAbi, name);
        if (!byName.has(rel)) missingLibs.push(rel);
    }
    push("native-declared", "清单声明的 native 库都在包里", missingLibs.length === 0 ? "pass" : "fail",
        missingLibs.length === 0 ? normalized.libraries.join(",") : "缺：" + missingLibs.join(", ") + "（真机 NATIVE_LIBS_DIR_MISSING 的前兆）");

    const undeclared = libEntries.filter((entry) => !declared.has(entry.name.split("/").pop())).map((entry) => entry.name);
    if (undeclared.length > 0) {
        push("native-undeclared", "lib/ 下没有未声明的 .so", "warn",
            "随包但未写进 native.libraries：" + undeclared.join(", ")
            + "（v1 的 SAFE_NAME=[A-Za-z0-9._-] **不含 '+'** ⇒ libc++_shared.so 会被 ComponentManifest 拒，"
            + "离线实测 MANIFEST_BAD_LIBRARY_NAME；随包是冗余保险，实测 libppocr.so 的 DT_NEEDED 不含它；"
            + "生产版把 '+' 放进正则后即可声明，见 README §已知契约缺口）");
    } else {
        push("native-undeclared", "lib/ 下没有未声明的 .so", "pass", "声明集合 == 包内集合");
    }

    const elfProblems = [];
    const neededGaps = [];
    const alignProblems = [];
    const shippedNames = new Set(libEntries.map((entry) => entry.name.split("/").pop()));
    for (const entry of libEntries) {
        const info = elfInfo(entry.data);
        if (!info.isElf) { elfProblems.push(entry.name + "：" + info.detail); continue; }
        if (!info.is64 || info.machine !== 0xb7) { elfProblems.push(entry.name + "：不是 AArch64（" + info.detail + "）"); continue; }
        const missing = info.needed.filter((dep) => !SYSTEM_LIB.test(dep) && !shippedNames.has(dep));
        if (missing.length > 0) neededGaps.push(entry.name + " → " + missing.join(","));
        if (info.minLoadAlign > 0 && info.minLoadAlign < 16384) alignProblems.push(entry.name + "（PT_LOAD align=" + info.minLoadAlign + "）");
    }
    push("native-elf", "native 库都是 AArch64 ELF", elfProblems.length === 0 ? "pass" : "fail",
        elfProblems.length === 0 ? libEntries.length + " 个库全部 " + "AArch64" : elfProblems.join("；"));

    if (neededGaps.length > 0) {
        push("native-needed", "DT_NEEDED 依赖都在包里或是系统库", "warn",
            "未随包：" + neededGaps.join("；") + "。组件命名空间里**没有**宿主 APK 的 lib 目录"
            + "（真机实测 design §3.3-1）⇒ 这些依赖解析不到时 dlopen 会报 library \"...\" not found；"
            + "要随包就得面对同 SONAME 已被宿主加载（design §3.3-2）的约束 —— 属未验证边界，见 README");
    } else {
        push("native-needed", "DT_NEEDED 依赖都在包里或是系统库", "pass", "没有悬空依赖");
    }
    if (alignProblems.length > 0) {
        push("native-align", "native 库 16KB 页对齐（Android 15+ 要求）", "warn",
            "PT_LOAD 对齐 < 16384 的库：" + alignProblems.join("；") + "（4KB 设备仍可用；16KB 页设备会拒载）");
    }

    // ---- 10.5) 模板通道（可选扩展字段 manifest.template；task-151 的 apkbuilder 组件用它）
    // 为什么单列一节：apkbuilder 组件的能力**本体就是一个 78 MB 的 template.apk**（design §4.3）。
    // 文件形态下有两种都合法的形态，校验器必须把两种都判准，不能只认其中一种：
    //   ① present=true  —— 模板随包（组件是唯一分发渠道）；模板本体要过 zip/字节下限/sha256。
    //   ② present=false —— 模板走外部渠道（宿主内建瘦身模板 / files/apk-builder 缓存 / /sdcard 覆盖 / 独立下载），
    //                      清单只声明**期望指纹**（bytes/sha256/templateVersion）⇒ 包里就不能再出现模板，
    //                      否则「声明不带却带了」是自相矛盾的（files 里列没列都是错的）。
    const templateAssetIcon = zip.entries.find((entry) => /^assets\/(?:.+\/)?template\.apk$/.test(entry.name)) || null;
    const templateBlock = manifest.template;
    let templateActual = null; // 实际可核对到字节的模板（present=true 时是包内条目）
    if (templateBlock === undefined || templateBlock === null) {
        if (templateAssetIcon) {
            push("template-decl", "模板通道声明（manifest.template）", "warn",
                "包里有 " + templateAssetIcon.name + "（" + templateAssetIcon.size + " B），但清单没有 template 段 ⇒ "
                + "消费方无从知道它是模板，也没有任何指纹可核（v1 会照单解压）；建议补 template{asset,present,bytes,sha256}");
        } else {
            push("template-decl", "模板通道声明（manifest.template）", "pass",
                "清单没有 template 段、包里也没有模板 ⇒ 不是「带模板」类组件（如 ocr），无此通道");
        }
    } else if (typeof templateBlock !== "object" || Array.isArray(templateBlock)) {
        push("template-decl", "模板通道声明（manifest.template）", "fail", "manifest.template 必须是对象");
    } else {
        const templateProblems = [];
        const asset = typeof templateBlock.asset === "string" ? templateBlock.asset.trim() : "";
        if (asset === "") {
            templateProblems.push("缺少 template.asset（模板在组件目录里的相对路径，如 assets/template.apk）");
        } else if (asset.startsWith("/") || asset.includes("\\") || asset.includes("..")) {
            templateProblems.push("template.asset 必须是包内相对路径（不许绝对路径/反斜杠/..），实际=" + asset);
        }
        const templatePresent = templateBlock.present === true;
        const declaredBytes = Number(templateBlock.bytes);
        const declaredSha = typeof templateBlock.sha256 === "string" ? templateBlock.sha256.trim().toLowerCase() : "";
        const inZip = asset !== "" ? byName.get(asset) : null;
        if (!Number.isFinite(declaredBytes) || declaredBytes <= 0) {
            templateProblems.push("template.bytes 必须是正数（模板字节数；宿主据此判「截断/坏文件」）");
        }
        if (!/^[0-9a-f]{64}$/.test(declaredSha)) {
            templateProblems.push("template.sha256 必须是 64 位小写十六进制（模板指纹，缺了就没法核外部渠道给的模板）");
        }
        if (templatePresent && !inZip) {
            templateProblems.push("template.present=true 但包里没有 " + (asset || "<asset>") + "（真机侧会「声明了却拿不到模板」）");
        }
        if (!templatePresent && inZip) {
            templateProblems.push("template.present=false 但包里带了 " + asset
                + "（声明与包内容矛盾：要么 present=true 并把它列进 files，要么从包里摘掉）");
        }
        const channels = Array.isArray(templateBlock.externalChannels) ? templateBlock.externalChannels.filter((x) => typeof x === "string" && x.trim() !== "") : [];
        if (!templatePresent && channels.length === 0) {
            templateProblems.push("template.present=false 却没有 template.externalChannels（外部渠道没点名 ⇒ 消费方不知道该去哪要模板）");
        }
        push("template-decl", "模板通道声明（manifest.template）", templateProblems.length === 0 ? "pass" : "fail",
            templateProblems.length === 0
                ? "asset=" + asset + " present=" + templatePresent + " bytes=" + declaredBytes + " sha256=" + shortHex(declaredSha)
                    + (templatePresent ? "（模板随包）" : "（模板走外部渠道：" + channels.length + " 条渠道已声明）")
                : templateProblems.join("；"));

        if (templatePresent && inZip) {
            templateActual = inZip;
            const sizeProblems = [];
            if (inZip.size !== declaredBytes) sizeProblems.push("实际 " + inZip.size + " B ≠ 清单 " + declaredBytes + " B");
            const minRule = readTemplateMinBytes(options.root || process.cwd());
            if (inZip.size < minRule.bytes) {
                sizeProblems.push("小于 ApkBuilderPlugin.TEMPLATE_MIN_BYTES=" + minRule.bytes + " B（Java 侧会抛「模板大小异常」）");
            }
            push("template-size", "模板字节数与清单一致且不低于 Java 侧下限",
                sizeProblems.length === 0 ? "pass" : "fail",
                sizeProblems.length === 0 ? inZip.size + " B ≥ " + minRule.bytes + " B（读自 " + minRule.file + "）" : sizeProblems.join("；"));
            const actualSha = sha256Hex(inZip.data);
            push("template-sha256", "模板 sha256 与清单一致",
                actualSha === declaredSha ? "pass" : "fail",
                actualSha === declaredSha ? "sha256=" + shortHex(actualSha) : "实际=" + actualSha + " 清单=" + declaredSha);
            const zipProbe = probeZipMagic(inZip.data);
            push("template-zip", "模板本体是有效 zip（PK 头 + EOCD）", zipProbe.ok ? "pass" : "fail", zipProbe.detail + "（" + inZip.size + " B）");
        }
    }

    // ---- 10.6) 模板指纹文件（assets/template-manifest.json；:inrt 生成，与模板同一次产物）
    const templateManifestEntry = zip.entries.find((entry) => /(^|\/)template-manifest\.json$/.test(entry.name)) || null;
    if (templateManifestEntry) {
        let templateManifest = null;
        try {
            templateManifest = JSON.parse(templateManifestEntry.data.toString("utf8"));
        } catch (error) {
            push("template-manifest", "模板指纹文件可解析且与模板对得上", "fail",
                templateManifestEntry.name + " 不是合法 JSON：" + (error && error.message ? error.message : error));
        }
        if (templateManifest && typeof templateManifest === "object") {
            const problems = [];
            const declaredTemplateBytes = templateBlock && typeof templateBlock === "object" && Number(templateBlock.bytes) > 0
                ? Number(templateBlock.bytes) : null;
            const manifestTemplateBytes = Number(templateManifest.templateBytes);
            if (!Number.isFinite(manifestTemplateBytes) || manifestTemplateBytes <= 0) {
                problems.push("template-manifest.json 没有 templateBytes");
            } else {
                if (templateActual && templateActual.size !== manifestTemplateBytes) {
                    problems.push("template-manifest.templateBytes=" + manifestTemplateBytes + " ≠ 包内模板 " + templateActual.size + " B");
                }
                if (declaredTemplateBytes !== null && declaredTemplateBytes !== manifestTemplateBytes) {
                    problems.push("template-manifest.templateBytes=" + manifestTemplateBytes + " ≠ 清单 template.bytes=" + declaredTemplateBytes);
                }
            }
            if (typeof templateManifest.templateVersion !== "string" || templateManifest.templateVersion.trim() === "") {
                problems.push("template-manifest.json 没有 templateVersion（模板指纹不完整）");
            }
            const nodeHashes = templateManifest.nodeRuntimeHashes;
            const nodeCount = nodeHashes && typeof nodeHashes === "object" && !Array.isArray(nodeHashes) ? Object.keys(nodeHashes).length : 0;
            if (nodeCount === 0) problems.push("template-manifest.json 没有 nodeRuntimeHashes（Node 运行时指纹缺失）");
            push("template-manifest", "模板指纹文件可解析且与模板对得上", problems.length === 0 ? "pass" : "fail",
                problems.length === 0
                    ? templateManifestEntry.name + " templateVersion=" + templateManifest.templateVersion
                        + " templateBytes=" + manifestTemplateBytes + " nodeRuntimeHashes=" + nodeCount + " 项"
                    : problems.join("；"));
        }
    } else if (templateBlock && typeof templateBlock === "object" && templateBlock.present === true) {
        push("template-manifest", "模板指纹文件可解析且与模板对得上", "warn",
            "组件带模板但没有 template-manifest.json（模板指纹缺失；升级排障时无从判断模板是哪一次 :inrt 产物）");
    }

    // ---- 11) 逐文件 sha256（design §2.2 的 files 字段；可选字段，缺了只告警）
    const declaredFiles = manifest.files;
    if (declaredFiles && typeof declaredFiles === "object" && !Array.isArray(declaredFiles)) {
        const problems = [];
        for (const [name, expected] of Object.entries(declaredFiles)) {
            if (name === MANIFEST_NAME) { problems.push("files 不该包含 " + MANIFEST_NAME + " 自身（自引用）"); continue; }
            const entry = byName.get(name);
            if (!entry) { problems.push("列了但包里没有：" + name); continue; }
            const actual = sha256Hex(entry.data);
            if (actual !== String(expected).toLowerCase()) {
                problems.push(name + " sha256 不符（实际 " + shortHex(actual) + " ≠ 清单 " + shortHex(String(expected).toLowerCase()) + "）");
            }
        }
        const listed = new Set(Object.keys(declaredFiles));
        for (const entry of zip.entries) {
            if (entry.name === MANIFEST_NAME) continue;
            if (!listed.has(entry.name)) problems.push("包里多出未列条目：" + entry.name);
        }
        push("files-sha256", "清单 files 逐文件 sha256（不漏不多）", problems.length === 0 ? "pass" : "fail",
            problems.length === 0 ? Object.keys(declaredFiles).length + " 项全部一致" : problems.join("；"));
    } else {
        push("files-sha256", "清单 files 逐文件 sha256（不漏不多）", "warn",
            "清单没有 files 字段（设计里是可选字段）⇒ 只做了整包 CRC 与结构校验，没做逐文件 sha256");
    }

    // ---- 12) 扩展字段指向的目录真的有东西
    if (typeof manifest.assetsScriptDir === "string" && manifest.assetsScriptDir) {
        const prefix = "assets/" + manifest.assetsScriptDir.replace(/^\/+|\/+$/g, "") + "/";
        const hits = zip.entries.filter((entry) => entry.name.startsWith(prefix));
        push("assets-script-dir", "assetsScriptDir 指向的目录非空", hits.length > 0 ? "pass" : "fail",
            prefix + "** 命中 " + hits.length + " 条");
    }
    if (typeof manifest.modelsDir === "string" && manifest.modelsDir) {
        const prefix = manifest.modelsDir.replace(/^\/+|\/+$/g, "") + "/";
        const hits = zip.entries.filter((entry) => entry.name.startsWith(prefix));
        push("models-dir", "modelsDir 指向的目录非空", hits.length > 0 ? "pass" : "fail",
            prefix + "** 命中 " + hits.length + " 条（" + hits.reduce((sum, entry) => sum + entry.size, 0) + " B）");
    }

    result.ok = checks.every((check) => check.level !== "fail");
    return result;
}
