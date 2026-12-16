#!/usr/bin/env node
// tools/components/lib/component-format.mjs —— 文件形态组件（component.json v1）的格式层。
//
// 这是 task-149 新增的离线实现：只做「不跑 gradle、不跑 Android、不碰设备」就能核对的那部分，
// 产物给两个 CLI 共用：
//   tools/components/build-ocr-component.mjs   把插件 APK（或构建中间产物）打成符合契约的 zip 组件包
//   tools/components/verify-component.mjs      解包前的离线校验（清单 vs 实际文件 + dex 入口 + native）
//
// 契约真值（本文件不另造契约，逐条对齐）：
//   · modules/engine/src/main/java/com/stardust/autojs/components/ComponentManifest.java（299 行，task-148 冻结）
//       字段：schema/id/version/entry{dex,class,ping,nativePing,method}/native{load,abi,libraries}
//       规则：id/version 只许 [A-Za-z0-9._-] 且不含 ".."（:217-228）；entry.dex 必须是组件目录内相对路径（:264-276）；
//             native.libraries 只收纯文件名且以 .so 结尾（:278-298）；schema 只认 1（:116-125）
//   · modules/engine/src/main/java/com/stardust/autojs/components/ComponentArchive.java（235 行）
//       限额：MAX_ENTRIES=4096（:29）、MAX_ENTRY_BYTES=128MiB（:30）、MAX_TOTAL_BYTES=512MiB（:31）；
//       条目名安全：含 ".." / 绝对路径 / 反斜杠一律拒（:130-139）
//   · docs/plans/2026-11-16_文件形态组件_格式与加载器设计方案（task-147）.md §2.2（字段口径表）/§2.3（zip 形状）
//
// 为什么 zip 要自己写（不借 npm）：本仓库 tools/ 是零依赖 Node 脚本（见 tools/plugins/*.mjs），
// 且「确定性构建」要求同一输入两次 sha256 相同 ⇒ 自己写最小 ZIP 写入器，固定 DOS 时间戳、条目名排序、
// 不给 extra/comment 字段（ZIP 的随机性全部来自这三处，压掉就没有随机源了）。
import fs from "node:fs";
import path from "node:path";
import zlib from "node:zlib";
import { sha256Hex } from "../../lib/sha256.mjs";

/** 唯一的清单文件名（ComponentManifest.FILE_NAME，:35）。 */
export const MANIFEST_NAME = "component.json";
/** 解压限额（ComponentArchive.java:29-31）。 */
export const MAX_ENTRIES = 4096;
export const MAX_ENTRY_BYTES = 128 * 1024 * 1024;
export const MAX_TOTAL_BYTES = 512 * 1024 * 1024;
/** 清单大小上限（ComponentManifest.java:209 的 MAX_MANIFEST_BYTES）。 */
export const MAX_MANIFEST_BYTES = 64 * 1024;
/** 支持的 schema（ComponentManifest.SUPPORTED_SCHEMA，:36）。 */
export const SUPPORTED_SCHEMA = 1;
/** native.load 三取值（ComponentManifest.java:39-43）。 */
export const LOAD_COMPONENT = "component";
export const LOAD_HOST = "host";
export const LOAD_NONE = "none";
// ComponentManifest reserves the resource field and these IDs for data-only packages.
const RESOURCE_PATHS = new Map([
    ["apk-template", "assets/template.apk"],
    ["yolo-sample", "models/yolo26_160.onnx"]
]);

/**
 * 目录名/库名的字符集规则（ComponentManifest.SAFE_NAME，:210-211）。
 *
 * 这条规则**在 2026-11-16 被放宽过**：原 `[A-Za-z0-9._-]+` 拒 `libc++_shared.so` 的 '+'（真 Java 校验器实测
 * MANIFEST_BAD_LIBRARY_NAME），当日 21:20 盘上改成 `[A-Za-z0-9._+-]+`。所以这里不再写死一份：
 * 以 {@link readManifestSafeNameRule} 读盘上的 Java 正则为准，读不到才退回 {@link DEFAULT_SAFE_NAME}。
 */
export const DEFAULT_SAFE_NAME = "[A-Za-z0-9._+-]+";
const SAFE_NAME_SOURCE = "ComponentManifest.java";

/**
 * 从盘上的 ComponentManifest.java 读出 SAFE_NAME 正则。
 * @param {string} root 仓库根
 * @returns {{ok: boolean, source: string, pattern: RegExp, allowsPlus: boolean, file: string}}
 */
export function readManifestSafeNameRule(root = process.cwd()) {
    const file = "modules/engine/src/main/java/com/stardust/autojs/components/" + SAFE_NAME_SOURCE;
    const fallback = { ok: false, source: DEFAULT_SAFE_NAME, pattern: new RegExp("^" + DEFAULT_SAFE_NAME + "$"), allowsPlus: true, file };
    try {
        const text = fs.readFileSync(path.join(root, file), "utf8");
        const match = /SAFE_NAME\s*=\s*[\s\S]{0,200}?Pattern\.compile\("([^"]+)"\)/.exec(text);
        if (!match) return fallback;
        const source = match[1];
        return { ok: true, source, pattern: new RegExp("^" + source + "$"), allowsPlus: source.indexOf("+") >= 0, file };
    } catch (ignored) {
        return fallback;
    }
}
/**
 * 从盘上的 ApkBuilderPlugin.java 读出 **模板最小字节数**（TEMPLATE_MIN_BYTES）。
 *
 * 这是「模板小于它一律当截断/坏文件」的真值（ApkBuilderPlugin.java:35，task-151）。
 * 打包/校验脚本不写死这个数：Java 侧调阈值时打包侧不会静默沿用旧值（读不到才退回 20MiB 并由调用方告警）。
 * 只接受「数字 * 数字 * 数字」这种常量式，**不 eval Java 表达式**。
 *
 * @param {string} root 仓库根
 * @returns {{ok: boolean, bytes: number, source: string, file: string}}
 */
export function readTemplateMinBytes(root = process.cwd()) {
    const file = "plugins/apkbuilder-plugin/src/main/java/com/jdkshen/apkbuilder/plugin/ApkBuilderPlugin.java";
    const fallback = { ok: false, bytes: 20 * 1024 * 1024, source: "20L * 1024 * 1024（内置兜底）", file };
    try {
        const text = fs.readFileSync(path.join(root, file), "utf8");
        const match = /TEMPLATE_MIN_BYTES\s*=\s*([^;]+);/.exec(text);
        if (!match) return fallback;
        const source = match[1].trim();
        let bytes = 1;
        for (const factor of source.replace(/\s+/g, "").replace(/L/g, "").split("*")) {
            if (!/^\d+$/.test(factor)) return fallback;
            bytes *= Number(factor);
        }
        if (!Number.isFinite(bytes) || bytes <= 0) return fallback;
        return { ok: true, bytes, source, file };
    } catch (ignored) {
        return fallback;
    }
}

const JAVA_IDENTIFIER = /^[A-Za-z_$][A-Za-z0-9_$]*$/;
const JAVA_CLASS_NAME = /^[A-Za-z_$][A-Za-z0-9_$]*(\.[A-Za-z_$][A-Za-z0-9_$]*)*$/;

/** 清单/归档规则失败：code + field 与 Java 侧同名（便于拿两边日志对账）。 */
export class ComponentFormatError extends Error {
    constructor(code, field, message) {
        super(code + " [" + field + "] " + message);
        this.name = "ComponentFormatError";
        this.code = code;
        this.field = field;
    }
}

// ---------------------------------------------------------------- CRC32

const CRC_TABLE = (() => {
    const table = new Uint32Array(256);
    for (let n = 0; n < 256; n++) {
        let c = n;
        for (let k = 0; k < 8; k++) {
            c = (c & 1) ? (0xedb88320 ^ (c >>> 1)) : (c >>> 1);
        }
        table[n] = c >>> 0;
    }
    return table;
})();

/** ZIP 用的 CRC-32（IEEE 802.3）；自己实现是为了不吃 Node 版本差异（zlib.crc32 自 v22.2 才有）。 */
export function crc32(buffer) {
    let crc = 0xffffffff;
    for (let i = 0; i < buffer.length; i++) {
        crc = CRC_TABLE[(crc ^ buffer[i]) & 0xff] ^ (crc >>> 8);
    }
    return (crc ^ 0xffffffff) >>> 0;
}

// ---------------------------------------------------------------- 确定性 zip 写入

/** 固定 DOS 时间戳 (1980-01-01 00:00:00)：ZIP 里唯一的时间随机源，压掉才能两次同 sha256。 */
const DOS_TIME = 0;
const DOS_DATE = 0x0021; // (1980-1980)<<9 | 1<<5 | 1
/** 条目名全 ASCII，仍置 UTF-8 标志位（通用位 11）：对 java.util.zip 无影响，对将来多变名字更安全。 */
const FLAG_UTF8 = 0x0800;
const METHOD_STORE = 0;
const METHOD_DEFLATE = 8;

/**
 * 生成确定性 zip。
 *
 * 确定性来源只有三处，全部固定：① 条目顺序（按名字排序）② DOS 时间戳（常量）③ 不给 extra/comment。
 * deflate 用的是同一个 zlib 的同一等级 ⇒ 同机同 Node 版本下字节稳定（README 写清了这个边界；
 * --compress store 可彻底去掉 zlib 依赖，任何工具链都字节一致）。
 *
 * @param {{name: string, data: Buffer}[]} entries
 * @param {{compress?: "deflate"|"store", level?: number}} [options]
 * @returns {{buffer: Buffer, entries: {name: string, size: number, compressedSize: number, method: number, crc: number, sha256: string}[]}}
 */
export function buildZip(entries, options = {}) {
    const compress = options.compress === "store" ? "store" : "deflate";
    const level = Number.isInteger(options.level) ? options.level : 9;
    const method = compress === "store" ? METHOD_STORE : METHOD_DEFLATE;
    const sorted = [...entries].sort((a, b) => (a.name < b.name ? -1 : a.name > b.name ? 1 : 0));
    const seen = new Set();
    const locals = [];
    const centrals = [];
    const report = [];
    let offset = 0;
    for (const entry of sorted) {
        if (seen.has(entry.name)) {
            throw new ComponentFormatError("ZIP_DUPLICATE_ENTRY", entry.name, "同一 zip 出现重复条目名：" + entry.name);
        }
        seen.add(entry.name);
        const data = Buffer.isBuffer(entry.data) ? entry.data : Buffer.from(entry.data);
        const nameBytes = Buffer.from(entry.name, "utf8");
        const entryCrc = crc32(data);
        const payload = compress === "store" ? data : zlib.deflateRawSync(data, { level });
        const local = Buffer.alloc(30);
        local.writeUInt32LE(0x04034b50, 0);
        local.writeUInt16LE(20, 4); // version needed 2.0
        local.writeUInt16LE(FLAG_UTF8, 6);
        local.writeUInt16LE(method, 8);
        local.writeUInt16LE(DOS_TIME, 10);
        local.writeUInt16LE(DOS_DATE, 12);
        local.writeUInt32LE(entryCrc, 14);
        local.writeUInt32LE(payload.length, 18);
        local.writeUInt32LE(data.length, 22);
        local.writeUInt16LE(nameBytes.length, 26);
        local.writeUInt16LE(0, 28); // extra len = 0（不留随机源）
        const localOffset = offset;
        locals.push(local, nameBytes, payload);
        offset += local.length + nameBytes.length + payload.length;
        const central = Buffer.alloc(46);
        central.writeUInt32LE(0x02014b50, 0);
        central.writeUInt16LE(20, 4); // version made by（与 version needed 同口径，不写 unix 权限位）
        central.writeUInt16LE(20, 6);
        central.writeUInt16LE(FLAG_UTF8, 8);
        central.writeUInt16LE(method, 10);
        central.writeUInt16LE(DOS_TIME, 12);
        central.writeUInt16LE(DOS_DATE, 14);
        central.writeUInt32LE(entryCrc, 16);
        central.writeUInt32LE(payload.length, 20);
        central.writeUInt32LE(data.length, 24);
        central.writeUInt16LE(nameBytes.length, 28);
        central.writeUInt16LE(0, 30); // extra
        central.writeUInt16LE(0, 32); // comment
        central.writeUInt16LE(0, 34); // disk start
        central.writeUInt16LE(0, 36); // internal attrs
        central.writeUInt32LE(0, 38); // external attrs（固定 0）
        central.writeUInt32LE(localOffset, 42);
        centrals.push(central, nameBytes);
        report.push({
            name: entry.name,
            size: data.length,
            compressedSize: payload.length,
            method,
            crc: entryCrc,
            sha256: sha256Hex(data)
        });
    }
    const centralBuffer = Buffer.concat(centrals);
    const eocd = Buffer.alloc(22);
    eocd.writeUInt32LE(0x06054b50, 0);
    eocd.writeUInt16LE(0, 4);
    eocd.writeUInt16LE(0, 6);
    eocd.writeUInt16LE(centrals.length / 2, 8);
    eocd.writeUInt16LE(centrals.length / 2, 10);
    eocd.writeUInt32LE(centralBuffer.length, 12);
    eocd.writeUInt32LE(offset, 16);
    eocd.writeUInt16LE(0, 20);
    return { buffer: Buffer.concat([...locals, centralBuffer, eocd]), entries: report };
}

// ---------------------------------------------------------------- zip 探针（只看头尾，不 inflate）

/**
 * 只看 zip 的魔数与尾部 EOCD 签名（**不 inflate 任何条目**）：快速判「这段字节是不是 zip、有没有被截断」。
 *
 * 为什么单列：apkbuilder 的模板有 78 MB，每次构建都 {@link readZip} 一遍要把两个 .so 全 inflate（多花 ~1s 与 90 MB 内存），
 * 而这里只想回答「:inrt 产物是不是个完整 zip」——头尾探针够了。条目级校验仍走 readZip。
 *
 * @returns {{ok: boolean, detail: string}}
 */
export function probeZipMagic(buffer) {
    if (!Buffer.isBuffer(buffer) || buffer.length < 30) {
        return { ok: false, detail: "太小（" + (buffer ? buffer.length : 0) + " B）" };
    }
    if (buffer.readUInt32LE(0) !== 0x04034b50) {
        return { ok: false, detail: "头 4 字节不是 PK\\x03\\x04（实际 " + buffer.subarray(0, 4).toString("hex") + "）" };
    }
    const tailStart = Math.max(0, buffer.length - 65557);
    for (let i = buffer.length - 22; i >= tailStart; i--) {
        if (buffer.readUInt32LE(i) === 0x06054b50) {
            return { ok: true, detail: "zip 有效（EOCD@" + i + "）" };
        }
    }
    return { ok: false, detail: "找不到 EOCD 签名（包可能被截断）" };
}

// ---------------------------------------------------------------- zip 读取（离线校验用）

/** 找签名的最后出现位置（EOCD 允许尾部注释；本仓库的包都没有）。 */
function findSignatureEnd(buffer, signature) {
    for (let i = buffer.length - 4; i >= 0; i--) {
        if (buffer.readUInt32LE(i) === signature) return i;
    }
    return -1;
}

/**
 * 读 zip（只支持单盘、非 zip64 —— 组件包按契约就该是这种；超过 4GB 的组件包本仓库不会出现）。
 * 支持 store(0) 与 deflate(8) 两种压缩方法（ComponentArchive 用 java.util.zip，两种都吃）。
 * 读的时候顺手校验长度与 CRC32：校验不过一律点名条目（与 ComponentArchive 的失败口径同风格）。
 * @returns {{entries: {name: string, data: Buffer, method: number, size: number, compressedSize: number, crc: number}[], commentLength: number}}
 */
export function readZip(buffer, { checkLocalNames = false } = {}) {
    if (!Buffer.isBuffer(buffer)) throw new ComponentFormatError("ZIP_NOT_BUFFER", "", "readZip 需要 Buffer");
    const eocd = findSignatureEnd(buffer, 0x06054b50);
    if (eocd < 0) throw new ComponentFormatError("ZIP_BAD_EOCD", "", "不是有效 zip（找不到 EOCD 签名）");
    const count = buffer.readUInt16LE(eocd + 10);
    const cdSize = buffer.readUInt32LE(eocd + 12);
    const cdOffset = buffer.readUInt32LE(eocd + 16);
    if (cdOffset + cdSize > buffer.length) {
        throw new ComponentFormatError("ZIP_BAD_CD", "", "中央目录越界（zip64 或截断包）：offset=" + cdOffset
            + " size=" + cdSize + " bytes=" + buffer.length);
    }
    const entries = [];
    let off = cdOffset;
    for (let i = 0; i < count; i++) {
        if (buffer.readUInt32LE(off) !== 0x02014b50) {
            throw new ComponentFormatError("ZIP_BAD_CD_ENTRY", "", "中央目录第 " + i + " 项签名不对（offset=" + off + "）");
        }
        const method = buffer.readUInt16LE(off + 10);
        const crc = buffer.readUInt32LE(off + 16);
        const compressedSize = buffer.readUInt32LE(off + 20);
        const size = buffer.readUInt32LE(off + 24);
        const nameLen = buffer.readUInt16LE(off + 28);
        const extraLen = buffer.readUInt16LE(off + 30);
        const commentLen = buffer.readUInt16LE(off + 32);
        const localOffset = buffer.readUInt32LE(off + 42);
        const name = buffer.toString("utf8", off + 46, off + 46 + nameLen);
        off += 46 + nameLen + extraLen + commentLen;
        if (localOffset + 30 > buffer.length) {
            throw new ComponentFormatError("ZIP_BAD_LOCAL", name, "本地头越界：" + name);
        }
        const localNameLen = buffer.readUInt16LE(localOffset + 26);
        const localExtraLen = buffer.readUInt16LE(localOffset + 28);
        // The Android streaming reader sees the local header rather than the directory.
        if (checkLocalNames && (buffer.readUInt32LE(localOffset) !== 0x04034b50
                || buffer.toString("utf8", localOffset + 30, localOffset + 30 + localNameLen) !== name)) {
            throw new ComponentFormatError("ZIP_BAD_LOCAL", name, "本地头条目名与中央目录不一致：" + name);
        }
        const dataStart = localOffset + 30 + localNameLen + localExtraLen;
        if (dataStart + compressedSize > buffer.length) {
            throw new ComponentFormatError("ZIP_TRUNCATED", name, "条目数据越界（包被截断？）：" + name);
        }
        const raw = buffer.subarray(dataStart, dataStart + compressedSize);
        let data;
        if (method === METHOD_STORE) {
            data = Buffer.from(raw);
        } else if (method === METHOD_DEFLATE) {
            try {
                data = zlib.inflateRawSync(raw);
            } catch (error) {
                throw new ComponentFormatError("ZIP_INFLATE_FAILED", name, "解压条目失败：" + name + " : " + error.message);
            }
        } else {
            throw new ComponentFormatError("ZIP_UNSUPPORTED_METHOD", name, "不支持的压缩方法 " + method + "（只支持 store/deflate）：" + name);
        }
        if (data.length !== size) {
            throw new ComponentFormatError("ZIP_SIZE_MISMATCH", name,
                "条目声明长度与实际不符：" + name + " declared=" + size + " actual=" + data.length);
        }
        if (crc32(data) !== crc) {
            throw new ComponentFormatError("ZIP_CRC_MISMATCH", name, "条目 CRC32 不符（包损坏）：" + name);
        }
        entries.push({ name, data, method, size, compressedSize, crc });
    }
    return { entries, commentLength: buffer.readUInt16LE(eocd + 20) };
}

// ---------------------------------------------------------------- 清单规则（镜像 ComponentManifest）

function requireDirName(object, field, safeName) {
    const value = typeof object[field] === "string" ? object[field].trim() : "";
    if (value === "") {
        throw new ComponentFormatError("MANIFEST_MISSING_" + field.toUpperCase(), field, "component.json 缺少 " + field);
    }
    if (!safeName.test(value) || value.includes("..")) {
        throw new ComponentFormatError("MANIFEST_BAD_" + field.toUpperCase(), field,
            field + " 会被当作目录名，只允许 " + safeName.source + " 且不许含 \"..\"，实际=" + value);
    }
    return value;
}

function requireJavaClassName(entry, field) {
    const value = typeof entry[field] === "string" ? entry[field].trim() : "";
    if (value === "") {
        throw new ComponentFormatError("MANIFEST_MISSING_ENTRY_CLASS", "entry." + field,
            "缺少 entry." + field + "（组件入口类全名）");
    }
    if (!JAVA_CLASS_NAME.test(value)) {
        throw new ComponentFormatError("MANIFEST_BAD_ENTRY_CLASS", "entry." + field,
            "entry." + field + " 必须是点分 Java 类名，实际=" + value);
    }
    return value;
}

function requireJavaIdentifier(entry, field, fallback) {
    const raw = typeof entry[field] === "string" ? entry[field].trim() : "";
    const value = raw === "" ? fallback : raw;
    if (!JAVA_IDENTIFIER.test(value)) {
        throw new ComponentFormatError("MANIFEST_BAD_ENTRY_METHOD", "entry." + field,
            "entry." + field + " 必须是合法 Java 方法名，实际=" + value);
    }
    return value;
}

function optionalJavaIdentifier(entry, field) {
    const value = typeof entry[field] === "string" ? entry[field].trim() : "";
    if (value === "") return "";
    if (!JAVA_IDENTIFIER.test(value)) {
        throw new ComponentFormatError("MANIFEST_BAD_ENTRY_METHOD", "entry." + field,
            "entry." + field + " 必须是合法 Java 方法名，实际=" + value);
    }
    return value;
}

function requireRelativeFileName(entry, field, fallback) {
    const value = (typeof entry[field] === "string" ? entry[field].trim() : "") || fallback;
    if (value === "") {
        throw new ComponentFormatError("MANIFEST_MISSING_ENTRY_DEX", "entry." + field, "entry." + field + " 为空");
    }
    if (value.startsWith("/") || value.includes("\\") || value.includes("..") || value.startsWith("./")
        || value.endsWith("/") || value.includes("//")) {
        throw new ComponentFormatError("MANIFEST_BAD_ENTRY_DEX", "entry." + field,
            "entry." + field + " 必须是组件目录内的相对路径（不含 .. / 绝对路径 / 反斜杠），实际=" + value);
    }
    return value;
}

function requireLibraryNames(nativeObject, safeName) {
    const libraries = [];
    const array = nativeObject.libraries;
    if (array === undefined || array === null) return libraries;
    if (!Array.isArray(array)) {
        throw new ComponentFormatError("MANIFEST_BAD_LIBRARY_NAME", "native.libraries", "native.libraries 必须是数组");
    }
    for (let i = 0; i < array.length; i++) {
        const name = typeof array[i] === "string" ? array[i].trim() : "";
        if (name === "") {
            throw new ComponentFormatError("MANIFEST_BAD_LIBRARY_NAME", "native.libraries", "native.libraries[" + i + "] 为空");
        }
        if (!name.endsWith(".so") || name.includes("/") || name.includes("..") || !safeName.test(name)) {
            throw new ComponentFormatError("MANIFEST_BAD_LIBRARY_NAME", "native.libraries",
                "native.libraries[" + i + "] 必须是纯文件名且以 .so 结尾（不含目录/..），实际=" + name);
        }
        libraries.push(name);
    }
    return libraries;
}

/**
 * 清单规则校验（ComponentManifest.parse 的离线镜像）。
 * 注意：多出来的字段一律忽略（design §2.2 下半段的扩展字段：displayName/versionCode/minAppVersion/
 * requiresRestart/assetsScriptDir/modelsDir/files/notes）。纯资源组件必须声明唯一资源及其摘要。
 * @returns {{id: string, version: string, resource?: string, dex: string, entryClass: string, method: string, ping: string, nativePing: string, nativeLoad: string, nativeAbi: string, libraries: string[]}}
 */
export function validateManifest(manifest, options = {}) {
    // 字符集规则：默认用当前 v1 口径（DEFAULT_SAFE_NAME），CLI 会把盘上 ComponentManifest 的真值传进来
    const safeName = options.safeNamePattern
        || (options.safeNameSource ? new RegExp("^" + options.safeNameSource + "$") : new RegExp("^" + DEFAULT_SAFE_NAME + "$"));
    if (manifest === null || typeof manifest !== "object" || Array.isArray(manifest)) {
        throw new ComponentFormatError("MANIFEST_NOT_OBJECT", MANIFEST_NAME, "component.json 顶层必须是对象");
    }
    if (!Object.prototype.hasOwnProperty.call(manifest, "schema")) {
        throw new ComponentFormatError("MANIFEST_MISSING_SCHEMA", "schema", "缺少 schema（当前支持 " + SUPPORTED_SCHEMA + "）");
    }
    const schema = Number(manifest.schema);
    if (schema !== SUPPORTED_SCHEMA) {
        throw new ComponentFormatError("MANIFEST_UNSUPPORTED_SCHEMA", "schema",
            "不支持的 schema=" + manifest.schema + "（本宿主只认 " + SUPPORTED_SCHEMA + "）");
    }
    const id = requireDirName(manifest, "id", safeName);
    const version = requireDirName(manifest, "version", safeName);
    const resource = RESOURCE_PATHS.get(id);
    if (resource || Object.hasOwn(manifest, "resource")) {
        if (!resource || manifest.resource !== resource || Object.hasOwn(manifest, "entry")
                || Object.hasOwn(manifest, "native")) {
            throw new ComponentFormatError("MANIFEST_BAD_RESOURCE", "resource",
                "资源组件 ID 与路径不匹配，或声明了代码入口");
        }
        const files = manifest.files;
        if (!files || typeof files !== "object" || Array.isArray(files) || Object.keys(files).length !== 1
                || typeof files[resource] !== "string" || !/^[0-9a-f]{64}$/i.test(files[resource])) {
            throw new ComponentFormatError("MANIFEST_BAD_RESOURCE", "files",
                "资源组件 files 必须且只能声明 " + resource + " 的 SHA-256");
        }
        return { id, version, resource, dex: "", entryClass: "", method: "", ping: "", nativePing: "",
            nativeLoad: LOAD_NONE, nativeAbi: "", libraries: [] };
    }
    const entry = manifest.entry;
    if (entry === null || typeof entry !== "object" || Array.isArray(entry)) {
        throw new ComponentFormatError("MANIFEST_MISSING_ENTRY", "entry", "缺少 entry 段（至少要 entry.class）");
    }
    const entryClass = requireJavaClassName(entry, "class");
    const dex = requireRelativeFileName(entry, "dex", "dex/classes.dex");
    const ping = requireJavaIdentifier(entry, "ping", "ping");
    const nativePing = requireJavaIdentifier(entry, "nativePing", "nativePing");
    const method = optionalJavaIdentifier(entry, "method");
    let nativeLoad = LOAD_NONE;
    let nativeAbi = "";
    let libraries = [];
    const nativeObject = manifest.native;
    if (nativeObject !== undefined && nativeObject !== null) {
        if (typeof nativeObject !== "object" || Array.isArray(nativeObject)) {
            throw new ComponentFormatError("MANIFEST_BAD_NATIVE", "native", "native 必须是对象");
        }
        libraries = requireLibraryNames(nativeObject, safeName);
        const declaredLoad = typeof nativeObject.load === "string" && nativeObject.load.trim() !== ""
            ? nativeObject.load.trim()
            : (libraries.length === 0 ? LOAD_NONE : LOAD_COMPONENT);
        if (declaredLoad !== LOAD_COMPONENT && declaredLoad !== LOAD_HOST && declaredLoad !== LOAD_NONE) {
            throw new ComponentFormatError("MANIFEST_BAD_NATIVE_LOAD", "native.load",
                "native.load 只能是 component/host/none，实际=" + declaredLoad);
        }
        nativeLoad = declaredLoad;
        if (nativeLoad === LOAD_NONE && libraries.length > 0) {
            throw new ComponentFormatError("MANIFEST_NATIVE_LOAD_MISMATCH", "native.load",
                "native.load=none 却声明了 libraries=" + libraries.join(","));
        }
        nativeAbi = typeof nativeObject.abi === "string" ? nativeObject.abi.trim() : "";
        if (nativeAbi !== "" && !safeName.test(nativeAbi)) {
            throw new ComponentFormatError("MANIFEST_BAD_NATIVE_ABI", "native.abi",
                "native.abi 只允许 " + safeName.source + "，实际=" + nativeAbi);
        }
    }
    return { id, version, dex, entryClass, method, ping, nativePing, nativeLoad, nativeAbi, libraries };
}

/** 目录内库的相对路径（ComponentManifest.libraryRelativePath，:98-103）。 */
export function libraryRelativePath(nativeAbi, libraryName) {
    return (nativeAbi === "" || nativeAbi === undefined || nativeAbi === null)
        ? "lib/" + libraryName
        : "lib/" + nativeAbi + "/" + libraryName;
}

/** 清单 JSON 文本（键顺序固定 + 2 空格缩进 + 末尾换行 ⇒ 同样对象永远同样字节）。 */
export function manifestJson(manifest) {
    return JSON.stringify(manifest, null, 2) + "\n";
}

// ---------------------------------------------------------------- dex / ELF 探针

/** dex 魔数 + 版本（"035"/"037"/"039"…）。 */
export function dexInfo(buffer) {
    if (buffer.length < 8) return { isDex: false, version: "", detail: "太小（" + buffer.length + " B）" };
    const magic = buffer.subarray(0, 8);
    if (magic[0] !== 0x64 || magic[1] !== 0x65 || magic[2] !== 0x78 || magic[3] !== 0x0a || magic[7] !== 0x00) {
        return { isDex: false, version: "", detail: "魔数不是 dex 换行（前 8 字节=" + magic.toString("hex") + "）" };
    }
    return { isDex: true, version: magic.subarray(4, 7).toString("ascii"), detail: "dex " + magic.subarray(4, 7).toString("ascii") };
}

/** dex 字符串池里有没有这个 Java 类描述符（Lpkg/Cls;）—— dexdump 不可用时的弱验证兜底。 */
export function dexContainsDescriptor(buffer, className) {
    const descriptor = "L" + className.replace(/\./g, "/") + ";";
    return buffer.includes(Buffer.from(descriptor, "utf8"));
}

/** ELF 头/程序头关键字段：isElf、is64、machine（0xB7=AArch64）、DT_NEEDED、PT_LOAD 最小对齐。 */
export function elfInfo(buffer) {
    const info = { isElf: false, is64: false, machine: 0, needed: [], minLoadAlign: 0, detail: "" };
    if (buffer.length < 64) { info.detail = "太小"; return info; }
    if (buffer.readUInt32LE(0) !== 0x464c457f) { info.detail = "魔数不是 ELF（0x7fELF）"; return info; }
    info.isElf = true;
    info.is64 = buffer[4] === 2;
    if (!info.is64) { info.detail = "不是 ELF64"; return info; }
    info.machine = buffer.readUInt16LE(18);
    const phoff = Number(buffer.readBigUInt64LE(32));
    const phentsize = buffer.readUInt16LE(54);
    const phnum = buffer.readUInt16LE(56);
    const loads = [];
    let dynOff = -1;
    let dynSize = 0;
    for (let i = 0; i < phnum; i++) {
        const off = phoff + i * phentsize;
        if (off + 56 > buffer.length) break;
        const type = buffer.readUInt32LE(off);
        const offset = Number(buffer.readBigUInt64LE(off + 8));
        const vaddr = Number(buffer.readBigUInt64LE(off + 16));
        const filesz = Number(buffer.readBigUInt64LE(off + 32));
        const align = Number(buffer.readBigUInt64LE(off + 48));
        if (type === 1) {
            loads.push({ vaddr, offset, filesz });
            if (info.minLoadAlign === 0 || align < info.minLoadAlign) info.minLoadAlign = align;
        }
        if (type === 2) { dynOff = offset; dynSize = filesz; }
    }
    const vaddrToOffset = (v) => {
        for (const load of loads) {
            if (v >= load.vaddr && v < load.vaddr + load.filesz) return load.offset + (v - load.vaddr);
        }
        return -1;
    };
    if (dynOff > 0 && dynSize > 0) {
        let strtabVaddr = 0;
        const neededOffsets = [];
        for (let p = dynOff; p + 16 <= dynOff + dynSize && p + 16 <= buffer.length; p += 16) {
            const tag = Number(buffer.readBigUInt64LE(p));
            const val = Number(buffer.readBigUInt64LE(p + 8));
            if (tag === 0) break;
            if (tag === 1) neededOffsets.push(val);
            if (tag === 5) strtabVaddr = val;
        }
        const strtabOffset = vaddrToOffset(strtabVaddr);
        if (strtabOffset >= 0) {
            for (const v of neededOffsets) {
                let o = strtabOffset + v;
                if (o < 0 || o >= buffer.length) continue;
                let e = o;
                while (e < buffer.length && buffer[e] !== 0) e++;
                info.needed.push(buffer.toString("utf8", o, e));
            }
        }
    }
    info.detail = "ELF64 machine=0x" + info.machine.toString(16) + " PT_LOAD minAlign=" + info.minLoadAlign
        + " needed=" + JSON.stringify(info.needed);
    return info;
}

/** 常见系统库（口径同 tools/plugins/sync-ocr-plugin-payload.mjs:249 的 SYSTEM_LIB）。 */
export const SYSTEM_LIB = /^lib(c|m|dl|log|z|android|jnigraphics|stdc\+\+|GLESv[0-9])\.so$/;
