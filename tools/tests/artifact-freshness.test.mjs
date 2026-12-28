// tools/tests/artifact-freshness.test.mjs —— 构件新鲜度自检的三态测试（task-88 ③）
//
// 用临时目录 + 假 mtime 覆盖 FRESH / STALE(template) / STALE(aot)，不依赖真实大文件、不跑 gradle。
import assert from "node:assert/strict";
import { execFileSync } from "node:child_process";
import { mkdtempSync, mkdirSync, utimesSync, writeFileSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const HERE = dirname(fileURLToPath(import.meta.url));
const ROOT = resolve(HERE, "..", "..");
const CHECKER = join(ROOT, "tools", "check-artifact-freshness.ps1");

const OLD = new Date("2026-01-01T00:00:00Z");
const NEW = new Date("2026-06-01T00:00:00Z");

function makeRepo(options) {
    const root = mkdtempSync(join(tmpdir(), "freshness-"));
    const write = (relative, time, body) => {
        const full = join(root, relative);
        mkdirSync(dirname(full), { recursive: true });
        writeFileSync(full, body === undefined ? "x" : body);
        utimesSync(full, time, time);
    };
    write("modules/engine/src/main/java/com/demo/Engine.kt", options.sourceTime, "class SjbcApi\n");
    write("apps/inrt/src/main/java/com/demo/Inrt.java", OLD, "class Inrt {}\n");
    write("apps/inrt/build.gradle", OLD, "// gradle\n");
    write("flutter-ui/lib/project_page.dart", options.sourceTime, "const t = 'zhongwen wengan';\n");
    write("flutter-ui/pubspec.yaml", OLD, "name: flutter_ui\n");
    write("apps/app/src/main/assets/template.apk", options.templateTime, "PK fake template");
    write("plugins/apkbuilder-plugin/src/main/assets/template.apk", NEW, "PK fake plugin template");
    // Isolate the fixture's registry from unrelated production markers added later.
    write("tools/artifact-markers.json", OLD, JSON.stringify({
        sourceGlobs: ["modules/*/src/main/**", "apps/inrt/src/main/**"],
        derived: { enabled: true, maxMarkers: 5 },
        groups: [{ id: "fixture", markers: [{ name: "SjbcApi" }] }]
    }));
    write("output/flutter-poc/payload/jniLibs/arm64-v8a/libapp.so", options.payloadTime, "fake aot");
    return root;
}

// 本机可能只有 Windows PowerShell 5.1（没有 pwsh 7）⇒ 自动挑一个可用的解释器。
function resolveShell() {
    for (const candidate of ["pwsh", "powershell"]) {
        try {
            execFileSync(candidate, ["-NoProfile", "-Command", "exit 0"], { stdio: "ignore" });
            return candidate;
        } catch (error) {
            if (error && error.status === 0) { return candidate; }
        }
    }
    throw new Error("找不到 pwsh/powershell");
}
const SHELL = resolveShell();

function runChecker(root, extraArgs) {
    const args = ["-NoProfile", "-File", CHECKER, "-Root", root, "-SkipDeep"].concat(extraArgs || []);
    try {
        return { stdout: execFileSync(SHELL, args, { encoding: "utf8" }), code: 0 };
    } catch (error) {
        if (error && error.stdout !== undefined && error.stdout !== null) {
            return { stdout: String(error.stdout), code: error.status === undefined || error.status === null ? 1 : error.status };
        }
        throw error;
    }
}

let checks = 0;
function check(name, run) { run(); checks++; console.log("PASS " + name); }

check("FRESH：模板与 AOT 都不旧于源码 → exit 0 且两行 FRESH", () => {
    const root = makeRepo({ templateTime: NEW, payloadTime: NEW, sourceTime: OLD });
    const result = runChecker(root);
    assert.equal(result.code, 0, result.stdout);
    assert.match(result.stdout, /FRESH\(kind=template/);
    assert.match(result.stdout, /FRESH\(kind=aot/);
    assert.doesNotMatch(result.stdout, /STALE/);
    rmSync(root, { recursive: true, force: true });
});

check("STALE(template)：模板比引擎源码旧 → exit 1，且给出先跑 build-slim-template.ps1 的指引", () => {
    const root = makeRepo({ templateTime: OLD, payloadTime: NEW, sourceTime: NEW });
    const result = runChecker(root);
    assert.equal(result.code, 1, result.stdout);
    assert.match(result.stdout, /STALE\(kind=template/);
    assert.match(result.stdout, /build-slim-template\.ps1/);
    assert.doesNotMatch(result.stdout, /STALE\(kind=aot/);
    rmSync(root, { recursive: true, force: true });
});

check("STALE(aot)：payload 比 flutter-ui 源码旧 → exit 1，且给出加 -RebuildAot 的指引", () => {
    const root = makeRepo({ templateTime: NEW, payloadTime: OLD, sourceTime: NEW });
    const result = runChecker(root);
    assert.equal(result.code, 1, result.stdout);
    assert.match(result.stdout, /STALE\(kind=aot/);
    assert.match(result.stdout, /-RebuildAot/);
    assert.doesNotMatch(result.stdout, /STALE\(kind=template/);
    rmSync(root, { recursive: true, force: true });
});

check("STALE(plugin-template)：插件回退模板独立过期也必须拦截", () => {
    const root = makeRepo({ templateTime: NEW, payloadTime: NEW, sourceTime: NEW });
    utimesSync(join(root, "plugins/apkbuilder-plugin/src/main/assets/template.apk"), OLD, OLD);
    const result = runChecker(root, ["-Json"]);
    const parsed = JSON.parse(result.stdout);
    assert.equal(result.code, 1, result.stdout);
    assert.equal(parsed.stale, true);
    assert.ok(parsed.checks.some(c => c.kind === "plugin-template" && c.state === "STALE"), result.stdout);
    rmSync(root, { recursive: true, force: true });
});

check("JSON 形态：stale=true 且 checks 能定位到 aot", () => {
    const root = makeRepo({ templateTime: NEW, payloadTime: OLD, sourceTime: NEW });
    const result = runChecker(root, ["-Json"]);
    const parsed = JSON.parse(result.stdout);
    assert.equal(parsed.stale, true);
    assert.ok(parsed.checks.some((c) => c.kind === "aot" && c.state === "STALE"), result.stdout);
    rmSync(root, { recursive: true, force: true });
});

// task-91 ③：新符号未进模板 ⇒ STALE(marker-missing:…) 且 exit 1
// （伪造一份「真 zip + classes.dex」的模板：dex 里只有旧标记 SjbcApi，没有 forCurrentEngine）
check("新符号未进模板 ⇒ STALE(marker-missing:forCurrentEngine) 且 exit 1", () => {
    const root = makeRepo({ templateTime: OLD, payloadTime: NEW, sourceTime: NEW });
    // 源文件里声明新公共方法（会被「推导标记」抓到）
    const source = join(root, "modules/engine/src/main/java/com/demo/Engine.kt");
    writeFileSync(source, "class SjbcApi {\n    companion object {\n        @JvmStatic public fun forCurrentEngine(id: Int): Any? = null\n    }\n}\n");
    utimesSync(source, NEW, NEW);
    // 伪造模板：真 zip，classes.dex 里只有 SjbcApi（缺 forCurrentEngine）
    const stage = join(root, "apkstage");
    mkdirSync(stage, { recursive: true });
    writeFileSync(join(stage, "classes.dex"), "dex fake payload SjbcApi only");
    const apk = join(root, "apps/app/src/main/assets/template.apk");
    try { rmSync(apk, { force: true }); } catch { /* ignore */ }
    execFileSync(SHELL, ["-NoProfile", "-Command",
        "Add-Type -AssemblyName System.IO.Compression.FileSystem; [System.IO.Compression.ZipFile]::CreateFromDirectory('" + stage + "','" + apk + "')"]);
    utimesSync(apk, OLD, OLD);
    const result = runChecker(root, ["-Deep"]);
    assert.equal(result.code, 1, result.stdout);
    assert.match(result.stdout, /STALE\(kind=template, marker-missing:forCurrentEngine/);
    // 反向对照：dex 里补上该标记后应当 FRESH（证明 STALE 是「标记缺失」而不是别的）
    writeFileSync(join(stage, "classes.dex"), "dex fake payload SjbcApi forCurrentEngine");
    rmSync(apk, { force: true });
    execFileSync(SHELL, ["-NoProfile", "-Command",
        "Add-Type -AssemblyName System.IO.Compression.FileSystem; [System.IO.Compression.ZipFile]::CreateFromDirectory('" + stage + "','" + apk + "')"]);
    utimesSync(apk, OLD, OLD);
    const fixed = runChecker(root, ["-Deep"]);
    assert.equal(fixed.code, 0, fixed.stdout);
    assert.doesNotMatch(fixed.stdout, /marker-missing/);
    rmSync(root, { recursive: true, force: true });
});

// task-98：derived 标记只能看「会进模板的源」（modules/*/src/main、apps/inrt/src/main）。
// 测试源（src/test、src/androidTest）里的新方法名**永远不可能进模板**，不得导致 STALE。
const MID = new Date("2026-03-01T00:00:00Z");

function writeFakeTemplateApk(root, dexText) {
    const stage = join(root, "apkstage-main");
    mkdirSync(stage, { recursive: true });
    writeFileSync(join(stage, "classes.dex"), dexText);
    const apk = join(root, "apps/app/src/main/assets/template.apk");
    try { rmSync(apk, { force: true }); } catch (error) { /* ignore */ }
    execFileSync(SHELL, ["-NoProfile", "-Command",
        "Add-Type -AssemblyName System.IO.Compression.FileSystem; [System.IO.Compression.ZipFile]::CreateFromDirectory('" + stage + "','" + apk + "')"]);
    utimesSync(apk, MID, MID);
    return apk;
}

check("测试源里的新方法名不得导致 STALE（derived 只看 src/main）", () => {
    const root = makeRepo({ templateTime: MID, payloadTime: NEW, sourceTime: OLD });
    const testFile = join(root, "modules/engine/src/test/java/com/demo/EngineTest.kt");
    mkdirSync(dirname(testFile), { recursive: true });
    writeFileSync(testFile, "class EngineTest {\n    @Test fun classifiesMissingAbility() {}\n}\n");
    utimesSync(testFile, NEW, NEW);   // 比模板新，但它在 src/test 里
    writeFakeTemplateApk(root, "dex fake payload SjbcApi");
    const result = runChecker(root, ["-Deep"]);
    assert.equal(result.code, 0, result.stdout);
    assert.doesNotMatch(result.stdout, /marker-missing/);
    rmSync(root, { recursive: true, force: true });
});

check("对照组：同一个方法名出现在 src/main 里就必须 STALE（排除不能过宽）", () => {
    const root = makeRepo({ templateTime: MID, payloadTime: NEW, sourceTime: OLD });
    const mainFile = join(root, "modules/engine/src/main/java/com/demo/NewFeature.kt");
    writeFileSync(mainFile, "class NewFeature {\n    @JvmStatic public fun classifiesMissingAbility(): Boolean = true\n}\n");
    utimesSync(mainFile, NEW, NEW);   // 比模板新，且在 src/main 里
    writeFakeTemplateApk(root, "dex fake payload SjbcApi");
    const result = runChecker(root, ["-Deep"]);
    assert.equal(result.code, 1, result.stdout);
    assert.match(result.stdout, /STALE\(kind=template, marker-missing:classifiesMissingAbility/);
    rmSync(root, { recursive: true, force: true });
});

check("AOT 的中文可以按 UTF-16LE 保存", () => {
    const root = makeRepo({ templateTime: NEW, payloadTime: NEW, sourceTime: MID });
    try {
        const dart = join(root, "flutter-ui/lib/project_page.dart");
        const payload = join(root, "output/flutter-poc/payload/jniLibs/arm64-v8a/libapp.so");
        writeFileSync(dart, "const msg = '页面已关闭';");
        utimesSync(dart, MID, MID);
        writeFileSync(payload, Buffer.from("页面已关闭", "utf16le"));
        utimesSync(payload, NEW, NEW);
        const result = runChecker(root, ["-SkipTemplate", "-Deep", "-Json"]);
        assert.equal(result.code, 0, result.stdout);
        assert.match(result.stdout, /aot markers .*missing=\[\]/);
        assert.doesNotMatch(result.stdout, /aot-deep/);
    } finally {
        rmSync(root, { recursive: true, force: true });
    }
});

console.log("RESULT " + checks + " artifact-freshness checks passed");
