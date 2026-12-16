#!/usr/bin/env node
// tools/components/verify-component.mjs —— 文件形态组件包的**离线校验 CLI**（task-149）。
//
// 直接回答三个问题（不依赖设备、不依赖 gradle、不依赖 Java）：
//   1) 这个 zip 能不能按契约装进去？（清单规则镜像 ComponentManifest + 限额/条目名镜像 ComponentArchive）
//   2) 包里内容与清单说的是一回事吗？（entry.dex 存在且是 dex、入口类真在 dex 里、
//      native 库齐全、清单 files 的逐文件 sha256 不漏不多；纯资源组件仅接受指定单文件及其摘要）
//   3) 有没有「装得上但跑不起来」的已知坑？（DT_NEEDED 未随包、4KB 页对齐、随包但未声明的 .so —— 只告警）
//
// 用法：
//   node tools/components/verify-component.mjs                       # 校验 .artifacts/*-component-pack-*/ 里最新的包（ocr/apkbuilder 都认）
//   node tools/components/verify-component.mjs <zip>                 # 校验指定包
//   node tools/components/verify-component.mjs <zip> --expect-sha256 <hex>
//   node tools/components/verify-component.mjs <zip> --selftest      # 反向自检：逐条篡改，验证校验器真的能抓到
//   node tools/components/verify-component.mjs --help
//
// 退出码：0 = 全部 pass（warn 不影响）；1 = 有 fail 或自检失败。
import fs from "node:fs";
import path from "node:path";
import process from "node:process";
import { sha256Hex } from "../lib/sha256.mjs";
import { buildZip, readZip, MANIFEST_NAME, readManifestSafeNameRule } from "./lib/component-format.mjs";
import { verifyComponentZip, findDexdump } from "./lib/component-verify.mjs";

const ROOT = process.cwd();
const TAG = "[component-verify]";

const USAGE = [
    "用法：node tools/components/verify-component.mjs [zip] [选项]",
    "",
    "  <zip>                    组件包路径（省略 = 取 .artifacts/*-component-pack-*/ 里最新的 .zip）",
    "  --expect-sha256 <hex>    要求整包 sha256 等于该值（发布/复跑对账用）",
    "  --id <id>                要求清单 id 等于该值",
    "  --version <v>            要求清单 version 等于该值",
    "  --dexdump <path>         指定 dexdump（默认从 local.properties 的 sdk.dir/build-tools 里找）",
    "  --no-dexdump             不调 dexdump（入口类退化成 dex 字符串池字节扫描，弱验证）",
    "  --selftest               反向自检：对给定包做一串篡改（8 类通用 + 模板通道 1~3 类，视清单有无 template 段而定），",
    "                           逐条断言「校验器必须抓到」",
    "  --json                   机器可读输出（最后一行 JSON）",
    "  --help"
].join("\n");

function fail(message) {
    console.error(TAG + " FAIL " + message);
    process.exit(1);
}

function parseArgs(argv) {
    const options = { zip: null, expectSha256: null, id: null, version: null, dexdump: null, noDexdump: false, selftest: false, json: false };
    for (let i = 0; i < argv.length; i++) {
        const arg = argv[i];
        const next = () => {
            const value = argv[++i];
            if (value === undefined) fail(arg + " 缺少取值");
            return value;
        };
        if (arg === "--expect-sha256") options.expectSha256 = next();
        else if (arg === "--id") options.id = next();
        else if (arg === "--version") options.version = next();
        else if (arg === "--dexdump") options.dexdump = next();
        else if (arg === "--no-dexdump") options.noDexdump = true;
        else if (arg === "--selftest") options.selftest = true;
        else if (arg === "--json") options.json = true;
        else if (arg === "--help" || arg === "-h") { console.log(USAGE); process.exit(0); }
        else if (arg.startsWith("--")) fail("未知参数：" + arg + "（--help 看用法）");
        else if (options.zip === null) options.zip = arg;
        else fail("多余的参数：" + arg);
    }
    return options;
}

/**
 * 默认包：.artifacts/<id>-component-pack-xxxx/ 里最新的 .zip（按 mtime）。
 * task-151：原来只认 ocr 的前缀，apkbuilder 的包会被漏掉 ⇒ 改成认任意「*-component-pack-*」目录，
 * 打包脚本只要遵循同一命名约定，校验 CLI 就自动能找到它（不再为每个组件加一个分支）。
 */
function findDefaultZip() {
    const base = path.join(ROOT, ".artifacts");
    if (!fs.existsSync(base)) return null;
    const candidates = [];
    for (const dir of fs.readdirSync(base)) {
        if (!dir.includes("-component-pack-")) continue;
        const full = path.join(base, dir);
        if (!fs.statSync(full).isDirectory()) continue;
        for (const name of fs.readdirSync(full)) {
            if (!name.endsWith(".zip")) continue;
            const file = path.join(full, name);
            candidates.push({ file, mtime: fs.statSync(file).mtimeMs });
        }
    }
    candidates.sort((a, b) => b.mtime - a.mtime);
    return candidates.length > 0 ? candidates[0].file : null;
}

function printResult(result) {
    for (const check of result.checks) {
        const label = check.level === "pass" ? "PASS" : check.level === "warn" ? "WARN" : "FAIL";
        console.log("  " + label.padEnd(5) + check.id.padEnd(18) + check.detail);
    }
    const pass = result.checks.filter((check) => check.level === "pass").length;
    const warn = result.checks.filter((check) => check.level === "warn").length;
    const failed = result.checks.filter((check) => check.level === "fail").length;
    console.log(TAG + " checks=" + result.checks.length + " pass=" + pass + " warn=" + warn + " fail=" + failed
        + " entries=" + result.stats.entries + " compressed=" + result.stats.compressedBytes
        + " B uncompressed=" + result.stats.uncompressedBytes + " B");
    console.log(TAG + " RESULT: " + (result.ok ? "OK" : "FAILED"));
}

// ---------------------------------------------------------------- 反向自检（篡改）

/** 用同一份条目重建 zip（改了条目内容/名字之后；压缩方式固定 deflate，校验器不关心）。 */
function rebuild(entries, mutate) {
    const copy = entries.map((entry) => ({ name: entry.name, data: Buffer.from(entry.data) }));
    const changed = mutate(copy) || copy;
    return buildZip(changed, { compress: "deflate" }).buffer;
}

function withManifest(entries, mutateManifest) {
    const manifestEntry = entries.find((entry) => entry.name === MANIFEST_NAME);
    const manifest = JSON.parse(manifestEntry.data.toString("utf8"));
    mutateManifest(manifest);
    manifestEntry.data = Buffer.from(JSON.stringify(manifest, null, 2) + "\n", "utf8");
}

function selftest(baseBuffer, options) {
    const baseEntries = readZip(baseBuffer).entries;
    const cases = [];
    const expectFail = (name, buffer, expectCheckId, extra = {}) => cases.push({ name, buffer, expectOk: false, expectCheckId, extra });
    const expectOk = (name, buffer, extra = {}) => cases.push({ name, buffer, expectOk: true, expectCheckId: null, extra });

    const baseManifest = JSON.parse((baseEntries.find((entry) => entry.name === MANIFEST_NAME) || { data: Buffer.from("{}") }).data.toString("utf8"));
    const baseId = typeof baseManifest.id === "string" && baseManifest.id !== "" ? baseManifest.id : "component";

    expectOk("原始包（未篡改）", baseBuffer);
    expectFail("把某个条目的内容改一个字节（清单 files.sha256 必须对不上）", (() => {
        // task-151：原来写死挑 assets/ocr/models/**（只有 OCR 包有）；改成「最大的非清单条目」，
        // 对 OCR（最大是模型）与 apkbuilder（最大是模板或 dex）都成立 —— 自检不再绑定某个组件的目录布局。
        const target = [...baseEntries].filter((entry) => entry.name !== MANIFEST_NAME)
            .sort((a, b) => b.size - a.size)[0] || baseEntries[0];
        return rebuild(baseEntries, (entries) => {
            const entry = entries.find((candidate) => candidate.name === target.name);
            entry.data = Buffer.from(entry.data);
            entry.data[0] = entry.data[0] ^ 0xff;
            return entries;
        });
    })(), "files-sha256");
    const listedFile = baseManifest.resource || Object.keys(baseManifest.files || {})[0];
    expectFail("移除已声明文件 " + listedFile, rebuild(baseEntries, (entries) =>
        entries.filter((entry) => entry.name !== listedFile)), "files-sha256");
    expectFail("多塞一个未列入清单的文件", rebuild(baseEntries, (entries) => {
        entries.push({ name: "assets/extra-unlisted.txt", data: Buffer.from("should be caught\n") });
        return entries;
    }), "files-sha256");
    expectFail("清单 id 改成 ../evil（目录名穿越）", rebuild(baseEntries, (entries) => {
        withManifest(entries, (manifest) => { manifest.id = "../evil"; });
        return entries;
    }), "manifest-rules");
    if (baseManifest.resource) {
        const mismatched = Buffer.from(baseBuffer);
        mismatched[30] ^= 1; // Local name differs; the central directory and all payload CRCs remain intact.
        expectFail("本地文件头与中央目录文件名不一致", mismatched, "zip");
        // Keep the original ZIP for payload tests. Manifest-only rejections can
        // use a tiny placeholder instead of recompressing the entire APK.
        const tiny = baseEntries.map((entry) => entry.name === MANIFEST_NAME
            ? entry : { name: entry.name, data: Buffer.from("resource") });
        for (const [title, mutate] of [
            ["普通组件冒充资源包", (m) => { m.id = "ocr"; }],
            ["资源路径与 ID 不符", (m) => { m.resource = "assets/other.bin"; }],
            ["资源包带 entry", (m) => { m.entry = { class: "examples.Main" }; }],
            ["资源包带 native", (m) => { m.native = { load: "none" }; }],
            ["资源包缺少 SHA-256", (m) => { delete m.files; }],
            ["资源包缺少 resource", (m) => { delete m.resource; m.entry = { class: "examples.Main" }; }],
            ["资源包清单多声明文件", (m) => { m.files["extra.bin"] = "0".repeat(64); }]
        ]) {
            expectFail(title, rebuild(tiny, (entries) => withManifest(entries, mutate)), "manifest-rules");
        }
    } else {
        expectFail("entry.dex 指向包里没有的文件", rebuild(baseEntries, (entries) => {
            withManifest(entries, (manifest) => { manifest.entry.dex = "dex/nope.dex"; });
            return entries;
        }), "dex");
    }
    expectFail("塞一个条目名 ../evil.txt（zip-slip）", rebuild(baseEntries, (entries) => {
        entries.push({ name: "../evil.txt", data: Buffer.from("zip-slip\n") });
        return entries;
    }), "safe-names");
    expectFail("包文件名 version 与清单不一致", baseBuffer, "archive-name", { archiveName: baseId + "-component-9.9.9.zip" });

    // ---- 模板通道（task-151）：把 manifest.template 的两种合法形态都做反向自检
    const templateBlock = baseManifest.template;
    if (templateBlock && typeof templateBlock === "object" && !Array.isArray(templateBlock)) {
        if (templateBlock.present !== true) {
            // 「声明 present=true 但包里没有模板」只在 present=false 的包上才是有效篡改
            // （present=true 的包里模板本来就在，翻这个标志位等于没改 ⇒ 当成反向用例会假阳性）
            expectFail("声明 present=true 但包里没有模板（" + (templateBlock.asset || "assets/template.apk") + "）", rebuild(baseEntries, (entries) => {
                withManifest(entries, (manifest) => { manifest.template.present = true; });
                return entries;
            }), "template-decl");
        }
        if (templateBlock.present === true) {
            const templateName = String(templateBlock.asset || "assets/template.apk");
            expectFail("模板本体改一个字节（清单 template.sha256 必须对不上）", rebuild(baseEntries, (entries) => {
                const entry = entries.find((candidate) => candidate.name === templateName);
                if (entry) {
                    entry.data = Buffer.from(entry.data);
                    entry.data[entry.data.length - 1] = entry.data[entry.data.length - 1] ^ 0xff;
                }
                return entries;
            }), "template-sha256");
            expectFail("清单 template.bytes 改 +1（模板字节数必须与本体一致）", rebuild(baseEntries, (entries) => {
                withManifest(entries, (manifest) => { manifest.template.bytes = Number(manifest.template.bytes) + 1; });
                return entries;
            }), "template-size");
        } else {
            expectFail("声明 present=false 却把模板塞进包里", (() => {
                const manifest = JSON.parse(JSON.stringify(baseManifest));
                const asset = String(manifest.template.asset || "assets/template.apk");
                return rebuild(baseEntries, (entries) => {
                    if (!entries.some((entry) => entry.name === asset)) {
                        entries.push({ name: asset, data: Buffer.from("PK\\x03\\x04 not a real zip\\n") });
                    }
                    return entries;
                });
            })(), "template-decl");
            expectFail("声明 present=false 却把 externalChannels 清空", rebuild(baseEntries, (entries) => {
                withManifest(entries, (manifest) => { manifest.template.externalChannels = []; });
                return entries;
            }), "template-decl");
        }
    }

    let failures = 0;
    for (const testCase of cases) {
        const options2 = {
            root: ROOT,
            dexdumpPath: options.dexdumpPath,
            skipDexDump: options.noDexdump,
            expectedId: options.id,
            expectedVersion: options.version,
            archiveName: testCase.extra.archiveName || null,
            safeNamePattern: options.safeNameRule ? options.safeNameRule.pattern : undefined
        };
        const result = verifyComponentZip(testCase.buffer, options2);
        const okAsExpected = result.ok === testCase.expectOk;
        let checkMatched = true;
        if (!testCase.expectOk && testCase.expectCheckId) {
            checkMatched = result.checks.some((check) => check.id === testCase.expectCheckId && check.level === "fail");
        }
        const verdict = okAsExpected && checkMatched;
        if (!verdict) failures++;
        console.log("  SELFTEST " + (verdict ? "PASS" : "FAIL") + " " + testCase.name
            + " ⇒ ok=" + result.ok + (testCase.expectCheckId ? " 期望失败点=" + testCase.expectCheckId : "")
            + (verdict ? "" : "（实际 checks: " + result.checks.filter((check) => check.level !== "pass").map((check) => check.id + ":" + check.level).join(",") + "）"));
    }
    console.log(TAG + " SELFTEST cases=" + cases.length + " failures=" + failures);
    console.log(TAG + " SELFTEST RESULT: " + (failures === 0 ? "OK" : "FAILED"));
    return failures === 0;
}

function main() {
    const options = parseArgs(process.argv.slice(2));
    let zipFile = options.zip ? path.resolve(ROOT, options.zip) : findDefaultZip();
    if (!zipFile) fail("没有指定包，也没在 .artifacts/*-component-pack-*/ 下找到 .zip（先跑 build-ocr-component.mjs / build-apkbuild-component.mjs）");
    if (!fs.existsSync(zipFile)) fail("包不存在：" + zipFile);
    const buffer = fs.readFileSync(zipFile);
    const archiveName = path.basename(zipFile);
    const dexdumpPath = options.noDexdump ? null : (options.dexdump || findDexdump());
    console.log(TAG + " zip=" + path.relative(ROOT, zipFile) + " bytes=" + buffer.length + " sha256=" + sha256Hex(buffer));

    const safeNameRule = readManifestSafeNameRule(ROOT);
    console.log(TAG + " 库名规则（读自 " + safeNameRule.file + "）：SAFE_NAME=" + safeNameRule.source
        + (safeNameRule.allowsPlus ? "（允许 '+'）" : "（不允许 '+'）"));
    const result = verifyComponentZip(buffer, {
        root: ROOT,
        expectedId: options.id,
        expectedVersion: options.version,
        expectedSha256: options.expectSha256,
        dexdumpPath,
        skipDexDump: options.noDexdump,
        archiveName,
        safeNamePattern: safeNameRule.pattern
    });
    if (result.normalized?.dex && !options.noDexdump && !dexdumpPath) {
        console.log(TAG + " WARN 没找到 dexdump ⇒ 入口类检查退化成 dex 字符串池字节扫描（弱验证）");
    }
    printResult(result);

    let selftestOk = true;
    if (options.selftest) {
        selftestOk = selftest(buffer, {
            dexdumpPath, noDexdump: options.noDexdump, id: options.id, version: options.version, safeNameRule
        });
    }
    if (options.json) {
        console.log(JSON.stringify({
            ok: result.ok && selftestOk,
            zip: path.relative(ROOT, zipFile),
            sha256: sha256Hex(buffer),
            bytes: buffer.length,
            checks: result.checks,
            stats: result.stats,
            selftest: options.selftest ? selftestOk : null
        }));
    }
    process.exit(result.ok && selftestOk ? 0 : 1);
}

main();
