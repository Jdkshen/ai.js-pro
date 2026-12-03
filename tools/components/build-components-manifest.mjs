#!/usr/bin/env node
// task-155：**组件清单** components.json 的生成 / 校验 / 发布（与插件 APK 清单 plugins.json 是两套东西）。
//
// 为什么另建一套（不改 tools/plugins-manifest.mjs）：
//   plugins.json 描述的是「APK 插件」——有包名、minAppVersion、按 ABI 的 APK 资产、安装走 PackageManager；
//   components.json 描述的是「文件形态组件包」——zip 里的 component.json 说了算（id/version/entry/native），
//   安装走 ComponentInstaller（解压到 files/components/<id>/<version>/）。两者字段、发布节奏、失败面都不同，
//   混成一个清单只会让两边口径互相污染。
//
// 数据来源（sha256/大小**一律实测**，绝不手写）：
//   .artifacts/*-component-pack-*/*.zip（tools/components/build-ocr-component.mjs / build-apkbuild-component.mjs 的产物）
//     └─ zip 内的 component.json（ComponentManifest v1 + ComponentMetadata 扩展字段）
//   ⇒ {schema:1, generatedAt, components:[{id,name,version,versionCode,minAppVersion,abi,url,sha256,sizeBytes,notes}]}
//   客户端（ComponentDownloader.Catalog）只认这一份；字段口径与 Java 侧逐条对齐。
//
// 用法：
//   node tools/components/build-components-manifest.mjs                       # 生成到 .artifacts/components-manifest-<日期>/
//   node tools/components/build-components-manifest.mjs --publish             # 再拷到 .artifacts/updates/components/（LAN 发布）
//   node tools/components/build-components-manifest.mjs --check               # 与既有清单对账（漂移即 exit 1）
//   node tools/components/build-components-manifest.mjs --verify <清单路径>    # 校验清单里每个包在盘上存在且 sha/大小对
//   node tools/components/build-components-manifest.mjs --json                # 额外打印机器可读摘要
//
// 选项：--out <path> / --base-url <url> / --relative-urls / --artifacts <dir> / --id <id[,id]> /
//       --pin <id>=<sha256>[,...] / --all-versions / --generated-at <iso> /
//       --publish [--updates-dir <dir>] / --check / --verify <path> / --json
//
// 退出码：0 = ok；1 = 有问题（找不到产物 / 清单漂移 / 包校验不过）。
//
// 选择策略（同一 (id,version) 多个候选时）：默认取**体积最小**的，并把全部候选与各自 sha 打印出来；
// 要指定就用 --pin <id>=<sha256>（发布侧应 pin，别让「谁最小」决定线上跑哪个包）。

import fs from "node:fs";
import path from "node:path";
import process from "node:process";
import { readZip, validateManifest, readManifestSafeNameRule, MANIFEST_NAME } from "./lib/component-format.mjs";
import { sha256Hex, shortHex } from "../lib/sha256.mjs";
import { rel } from "../lib/paths.mjs";

const TAG = "[components-manifest]";
const ROOT = process.cwd();
const SCHEMA = 1;
/** LAN 静态服务默认地址（与 Java 侧 ComponentDownloader.DEFAULT_CATALOG_URL 同一口径；依据见那里的注释）。 */
const DEFAULT_BASE_URL = "http://192.168.10.7:8080/components/";
const PACK_DIR_PATTERN = /-component-pack-/i;

function fail(message) {
    console.error(TAG + " FAIL " + message);
    process.exit(1);
}

function warn(message) {
    console.warn(TAG + " WARN " + message);
}

function info(message) {
    console.log(TAG + " " + message);
}

function argValue(name, fallback) {
    const index = process.argv.indexOf(name);
    if (index < 0 || index + 1 >= process.argv.length) return fallback;
    const value = process.argv[index + 1];
    if (value.startsWith("--")) return fallback;
    return value;
}

function hasFlag(name) {
    return process.argv.includes(name);
}

function pad2(value) {
    return String(value).padStart(2, "0");
}

function today() {
    const d = new Date();
    return String(d.getFullYear()) + pad2(d.getMonth() + 1) + pad2(d.getDate());
}

/** 带时区的 ISO 时间（清单给人看；客户端只把它当字符串）。SOURCE_DATE_EPOCH 可让输出可复现。 */
function nowIso() {
    const sourceDateEpoch = process.env.SOURCE_DATE_EPOCH;
    if (sourceDateEpoch && /^\d+$/.test(sourceDateEpoch)) {
        return new Date(Number(sourceDateEpoch) * 1000).toISOString();
    }
    const d = new Date();
    const offset = -d.getTimezoneOffset();
    const sign = offset >= 0 ? "+" : "-";
    const abs = Math.abs(offset);
    return String(d.getFullYear()) + "-" + pad2(d.getMonth() + 1) + "-" + pad2(d.getDate())
        + "T" + pad2(d.getHours()) + ":" + pad2(d.getMinutes()) + ":" + pad2(d.getSeconds())
        + sign + pad2(Math.floor(abs / 60)) + ":" + pad2(abs % 60);
}

/** 扫 .artifacts/<pack-dir>/ 下的所有 zip（pack 目录名含 "-component-pack-"；产物就是这样一包一目录）。 */
function scanPackZips(artifactsDir) {
    if (!fs.existsSync(artifactsDir)) {
        fail("找不到产物根目录：" + artifactsDir + "（先跑 tools/components/build-ocr-component.mjs 打一个包）");
    }
    const packs = fs.readdirSync(artifactsDir, { withFileTypes: true })
        .filter((entry) => entry.isDirectory() && PACK_DIR_PATTERN.test(entry.name))
        .map((entry) => entry.name)
        .sort();
    const zips = [];
    for (const pack of packs) {
        const dir = path.join(artifactsDir, pack);
        const files = fs.readdirSync(dir, { withFileTypes: true })
            .filter((entry) => entry.isFile() && /\.zip$/i.test(entry.name))
            .map((entry) => entry.name)
            .sort();
        for (const file of files) {
            zips.push({ pack, file: path.join(dir, file) });
        }
    }
    return zips;
}

/** 读一个组件包 ⇒ 候选条目（清单字段 + 实测 sha/大小）。坏包返回 {error}，由调用方决定 warn 还是 fail。 */
function probePack(packName, file, safeNamePattern) {
    const display = rel(ROOT, file);
    let buffer;
    try {
        buffer = fs.readFileSync(file);
    } catch (error) {
        return { error: "读不到文件：" + error.message, display };
    }
    let zip;
    try {
        zip = readZip(buffer);
    } catch (error) {
        return { error: "不是合法 zip：" + error.message, display };
    }
    const entry = zip.entries.find((item) => item.name === MANIFEST_NAME);
    if (!entry) {
        return { error: "zip 里没有 " + MANIFEST_NAME + "（不是文件形态组件包）", display };
    }
    let manifest;
    try {
        manifest = JSON.parse(entry.data.toString("utf8"));
    } catch (error) {
        return { error: MANIFEST_NAME + " 不是合法 JSON：" + error.message, display };
    }
    let normalized;
    try {
        normalized = validateManifest(manifest, { safeNamePattern });
    } catch (error) {
        return { error: MANIFEST_NAME + " 不满足 v1 规则：" + (error.code || "") + " " + error.message, display };
    }
    return {
        pack: packName,
        file,
        display,
        bytes: buffer.length,
        sha256: sha256Hex(buffer),
        id: normalized.id,
        version: normalized.version,
        abi: normalized.nativeAbi || "",
        name: String(manifest.displayName || normalized.id),
        versionCode: Number(manifest.versionCode || 0),
        minAppVersion: Number(manifest.minAppVersion || 0),
        notes: String(manifest.notes || "")
    };
}

function parsePins(text) {
    const pins = new Map();
    if (!text) return pins;
    for (const chunk of text.split(",")) {
        const item = chunk.trim();
        if (!item) continue;
        const eq = item.indexOf("=");
        if (eq <= 0) fail("--pin 格式应为 id=sha256，实际=" + item);
        const id = item.slice(0, eq).trim();
        const sha = item.slice(eq + 1).trim().toLowerCase();
        if (!/^[0-9a-f]{64}$/.test(sha)) fail("--pin 的 sha256 不是 64 位 hex：" + item);
        pins.set(id, sha);
    }
    return pins;
}

function groupKey(candidate) {
    return candidate.id + "@" + candidate.version;
}

/** 语义化版本比较（与 ComponentStore.compareVersions 同规则：按非字母数字切段，数字段按数值比）。 */
function compareVersion(left, right) {
    const as = String(left).split(/[^0-9A-Za-z]+/);
    const bs = String(right).split(/[^0-9A-Za-z]+/);
    const count = Math.max(as.length, bs.length);
    for (let i = 0; i < count; i += 1) {
        const a = i < as.length ? as[i] : "0";
        const b = i < bs.length ? bs[i] : "0";
        const aNum = /^\d+$/.test(a);
        const bNum = /^\d+$/.test(b);
        if (aNum && bNum) {
            const an = Number(a);
            const bn = Number(b);
            if (an !== bn) return an < bn ? -1 : 1;
        } else if (a !== b) {
            return a < b ? -1 : 1;
        }
    }
    return 0;
}

/** 同一 (id,version) 的候选里选一个（默认体积最小；给了 pin 就认 pin）。 */
function chooseCandidate(id, version, candidates, pins) {
    const pin = pins.get(id);
    if (pin) {
        const hit = candidates.find((candidate) => candidate.sha256 === pin);
        if (!hit) {
            fail("--pin " + id + "=" + shortHex(pin) + " 在 " + id + "@" + version + " 的候选里找不到（候选 sha="
                + candidates.map((candidate) => shortHex(candidate.sha256)).join(",") + "）");
        }
        return hit;
    }
    const sorted = [...candidates].sort((a, b) => (a.bytes - b.bytes) || a.display.localeCompare(b.display));
    return sorted[0];
}

function buildManifest(options) {
    const artifactsDir = path.resolve(ROOT, options.artifacts);
    const safeNameRule = readManifestSafeNameRule(ROOT);
    if (!safeNameRule.ok) {
        warn("读不到盘上 ComponentManifest.SAFE_NAME，退回内置正则 " + safeNameRule.source);
    }
    const zips = scanPackZips(artifactsDir);
    if (zips.length === 0) {
        fail("在 " + rel(ROOT, artifactsDir) + "/*-component-pack-*/ 下没找到任何 .zip 组件包");
    }
    const candidates = [];
    const skipped = [];
    for (const zip of zips) {
        const probed = probePack(zip.pack, zip.file, safeNameRule.pattern);
        if (probed.error) {
            skipped.push({ display: probed.display, reason: probed.error });
            continue;
        }
        candidates.push(probed);
    }
    for (const skip of skipped) {
        warn("跳过 " + skip.display + "：" + skip.reason);
    }
    if (candidates.length === 0) {
        fail("所有组件包都不可用（见上面的 WARN）");
    }
    const wanted = options.ids.length > 0
        ? candidates.filter((candidate) => options.ids.includes(candidate.id))
        : candidates;
    if (wanted.length === 0) {
        fail("按 --id=" + options.ids.join(",") + " 过滤后没有候选（盘上有："
            + [...new Set(candidates.map((candidate) => candidate.id))].join(",") + "）");
    }

    // 同一 (id,version) 的候选先各选一个；再按 id 取「最高的 versionCode/version」作为清单条目
    const groups = new Map();
    for (const candidate of wanted) {
        const key = groupKey(candidate);
        if (!groups.has(key)) groups.set(key, []);
        groups.get(key).push(candidate);
    }
    const chosenByGroup = [];
    for (const [key, list] of [...groups.entries()].sort()) {
        const chosen = chooseCandidate(list[0].id, list[0].version, list, options.pins);
        if (list.length > 1) {
            warn("同一 (id,version)=" + key + " 有 " + list.length + " 个候选，选中体积最小 "
                + chosen.bytes + " B（" + chosen.display + "）；其余："
                + list.filter((candidate) => candidate !== chosen)
                    .map((candidate) => candidate.display + "=" + candidate.bytes + "B/" + shortHex(candidate.sha256))
                    .join(" , ")
                + " ⇒ 发布侧应用 --pin 固定，别让体积决定线上包");
        }
        chosenByGroup.push(chosen);
    }

    const byId = new Map();
    for (const candidate of chosenByGroup) {
        if (!byId.has(candidate.id)) byId.set(candidate.id, []);
        byId.get(candidate.id).push(candidate);
    }
    const selected = [];
    for (const [id, list] of [...byId.entries()].sort()) {
        const sorted = [...list].sort((a, b) => {
            if (a.versionCode !== b.versionCode) return a.versionCode - b.versionCode;
            return compareVersion(a.version, b.version);
        });
        const best = sorted[sorted.length - 1];
        if (options.allVersions) {
            selected.push(...sorted);
        } else {
            selected.push(best);
            if (sorted.length > 1) {
                info("同 id 多版本 " + id + "：清单只写最高版本 " + best.version + "（其余 "
                    + sorted.slice(0, -1).map((candidate) => candidate.version).join(",")
                    + " 未写；要全写加 --all-versions）");
            }
        }
    }

    const baseUrl = options.relativeUrls
        ? ""
        : (options.baseUrl.endsWith("/") ? options.baseUrl : options.baseUrl + "/");
    const components = selected.map((candidate) => ({
        id: candidate.id,
        name: candidate.name,
        version: candidate.version,
        versionCode: candidate.versionCode,
        minAppVersion: candidate.minAppVersion,
        abi: candidate.abi,
        url: options.relativeUrls ? "./" + path.basename(candidate.file) : baseUrl + path.basename(candidate.file),
        sha256: candidate.sha256,
        sizeBytes: candidate.bytes,
        notes: candidate.notes
    }));
    const manifest = {
        schema: SCHEMA,
        generatedAt: options.generatedAt || nowIso(),
        components
    };
    return { manifest, selected, skipped, baseUrl };
}

/** 清单文本：2 空格缩进 + 末尾换行 + 无 BOM（与 tools/components 其它产物同口径）。 */
function manifestText(manifest) {
    return JSON.stringify(manifest, null, 2) + "\n";
}

function writeText(file, text) {
    fs.mkdirSync(path.dirname(path.resolve(file)), { recursive: true });
    fs.writeFileSync(file, text, "utf8");
}

function readManifestFile(file) {
    const text = fs.readFileSync(file, "utf8").replace(/^\uFEFF/, "");
    let manifest;
    try {
        manifest = JSON.parse(text);
    } catch (error) {
        fail("既有清单不是合法 JSON：" + file + " : " + error.message);
    }
    return manifest;
}

/** --check：与既有清单逐条对账（忽略 generatedAt，它是时间戳不是事实）。 */
function checkAgainst(outFile, fresh) {
    if (!fs.existsSync(outFile)) {
        fail("--check 需要既有清单，但文件不存在：" + outFile);
    }
    const existing = readManifestFile(outFile);
    const problems = [];
    if (Number(existing.schema) !== SCHEMA) {
        problems.push("schema 不同：existing=" + existing.schema + " fresh=" + SCHEMA);
    }
    const existingByKey = new Map();
    for (const component of existing.components || []) {
        existingByKey.set(component.id + "@" + component.version, component);
    }
    const freshByKey = new Map();
    for (const component of fresh.components) {
        freshByKey.set(component.id + "@" + component.version, component);
    }
    for (const [key, freshEntry] of freshByKey) {
        const old = existingByKey.get(key);
        if (!old) {
            problems.push("清单里缺 " + key + "（本次产物有）");
            continue;
        }
        for (const field of ["sha256", "sizeBytes", "versionCode", "minAppVersion", "abi", "url", "name", "notes"]) {
            if (String(old[field]) !== String(freshEntry[field])) {
                problems.push(key + "." + field + "：existing=" + old[field] + " fresh=" + freshEntry[field]);
            }
        }
    }
    for (const key of existingByKey.keys()) {
        if (!freshByKey.has(key)) problems.push("清单里多出 " + key + "（本次产物没有）");
    }
    if (problems.length > 0) {
        for (const problem of problems) {
            console.error(TAG + " DRIFT " + problem);
        }
        fail("--check 不一致（共 " + problems.length + " 条）；若刚重建了包，重新生成清单再 --check");
    }
    info("CHECK OK " + rel(ROOT, outFile) + "（" + freshByKey.size + " 条，sha/大小/版本逐条一致）");
}

/** --verify：清单里每个包在盘上存在、大小与 sha256 都对（发布后自查 / 真机前预检）。 */
function verifyManifestFile(manifestPath, searchDirs) {
    const manifest = readManifestFile(manifestPath);
    if (Number(manifest.schema) !== SCHEMA) {
        fail("清单 schema=" + manifest.schema + " 不受支持（只认 " + SCHEMA + "）");
    }
    const problems = [];
    for (const component of manifest.components || []) {
        const baseName = path.basename(String(component.url || "").split("?")[0]);
        let found = null;
        for (const dir of searchDirs) {
            const candidate = path.join(dir, baseName);
            if (fs.existsSync(candidate)) {
                found = candidate;
                break;
            }
        }
        if (!found) {
            problems.push(component.id + "@" + component.version + "：找不到包 " + baseName
                + "（找了 " + searchDirs.map((dir) => rel(ROOT, dir)).join(" , ") + "）");
            continue;
        }
        const buffer = fs.readFileSync(found);
        const sha = sha256Hex(buffer);
        if (buffer.length !== Number(component.sizeBytes)) {
            problems.push(component.id + "@" + component.version + "：大小不符 盘上=" + buffer.length
                + " 清单=" + component.sizeBytes + "（" + rel(ROOT, found) + "）");
        }
        if (sha !== String(component.sha256).toLowerCase()) {
            problems.push(component.id + "@" + component.version + "：sha256 不符 盘上=" + sha
                + " 清单=" + component.sha256 + "（" + rel(ROOT, found) + "）");
        }
        if (!/^https?:\/\//i.test(String(component.url)) && !String(component.url).startsWith("./")) {
            problems.push(component.id + "@" + component.version + "：url 既不是绝对 http(s) 也不是相对 ./（"
                + component.url + "）");
        }
        info("VERIFY " + component.id + "@" + component.version + " bytes=" + buffer.length
            + " sha256=" + shortHex(sha) + " url=" + component.url);
    }
    if (problems.length > 0) {
        for (const problem of problems) {
            console.error(TAG + " VERIFY_FAIL " + problem);
        }
        fail("清单校验失败（共 " + problems.length + " 条）");
    }
    info("VERIFY OK " + rel(ROOT, manifestPath) + "（" + (manifest.components || []).length + " 条）");
}

function publish(manifest, selected, updatesDir) {
    const componentsDir = path.join(updatesDir, "components");
    fs.mkdirSync(componentsDir, { recursive: true });
    for (const candidate of selected) {
        const target = path.join(componentsDir, path.basename(candidate.file));
        if (path.resolve(target) !== path.resolve(candidate.file)) {
            fs.copyFileSync(candidate.file, target);
        }
        const sha = sha256Hex(fs.readFileSync(target));
        if (sha !== candidate.sha256) {
            fail("发布后校验失败：" + rel(ROOT, target) + " sha256=" + sha + " ≠ " + candidate.sha256);
        }
        info("PUBLISH " + rel(ROOT, target) + " bytes=" + candidate.bytes + " sha256=" + shortHex(sha));
    }
    const targetManifest = path.join(componentsDir, "components.json");
    writeText(targetManifest, manifestText(manifest));
    info("PUBLISH " + rel(ROOT, targetManifest));
    return targetManifest;
}

function main() {
    if (hasFlag("--help") || hasFlag("-h")) {
        console.log("用法见文件头注释：node tools/components/build-components-manifest.mjs [选项]");
        return;
    }
    const artifacts = argValue("--artifacts", ".artifacts");
    const updatesDir = path.resolve(ROOT, argValue("--updates-dir", ".artifacts/updates"));
    const outPath = path.resolve(ROOT,
        argValue("--out", path.join(".artifacts", "components-manifest-" + today(), "components.json")));
    const verifyPath = argValue("--verify", "");
    const options = {
        artifacts,
        ids: (argValue("--id", "") || "").split(",").map((id) => id.trim()).filter(Boolean),
        pins: parsePins(argValue("--pin", "")),
        baseUrl: argValue("--base-url", DEFAULT_BASE_URL),
        relativeUrls: hasFlag("--relative-urls"),
        generatedAt: argValue("--generated-at", ""),
        allVersions: hasFlag("--all-versions")
    };

    if (verifyPath) {
        const searchDirs = [path.join(updatesDir, "components")];
        const artifactsDir = path.resolve(ROOT, artifacts);
        const packDirs = new Set();
        for (const zip of scanPackZips(artifactsDir)) {
            packDirs.add(path.dirname(zip.file));
        }
        for (const dir of [...packDirs].sort()) {
            searchDirs.push(dir);
        }
        verifyManifestFile(path.resolve(ROOT, verifyPath), searchDirs);
        return;
    }

    const built = buildManifest(options);
    if (hasFlag("--check")) {
        checkAgainst(outPath, built.manifest);
        return;
    }
    writeText(outPath, manifestText(built.manifest));
    info("OUT " + rel(ROOT, outPath) + "（" + built.manifest.components.length + " 条）");
    for (const component of built.manifest.components) {
        info("  " + component.id + "@" + component.version + " versionCode=" + component.versionCode
            + " minAppVersion=" + component.minAppVersion + " abi=" + (component.abi || "<any>")
            + " bytes=" + component.sizeBytes + " sha256=" + shortHex(component.sha256)
            + " url=" + component.url);
    }
    if (built.skipped.length > 0) {
        warn("跳过了 " + built.skipped.length + " 个不可用包（见上面 WARN）");
    }
    let publishedPath = "";
    if (hasFlag("--publish")) {
        publishedPath = publish(built.manifest, built.selected, updatesDir);
    }
    if (hasFlag("--json")) {
        console.log(JSON.stringify({
            ok: true,
            out: outPath,
            published: publishedPath || null,
            schema: built.manifest.schema,
            generatedAt: built.manifest.generatedAt,
            components: built.manifest.components,
            skipped: built.skipped
        }));
    }
}

main();
