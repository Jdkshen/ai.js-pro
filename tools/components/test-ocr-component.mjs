import test from "node:test";
import assert from "node:assert/strict";
import fs from "node:fs";
import { spawnSync } from "node:child_process";
import { fileURLToPath } from "node:url";
import { parseArgs, addMlkitPayload } from "./build-ocr-component.mjs";
import { readZip, elfInfo } from "./lib/component-format.mjs";
import { sha256Hex } from "../lib/sha256.mjs";

const script = fileURLToPath(new URL("./build-ocr-component.mjs", import.meta.url));
const common = process.env.MLKIT_COMMON_AAR;
const chinese = process.env.MLKIT_CHINESE_AAR;
const realInputs = { mlkitCommonAar: common, mlkitChineseAar: chinese };
const realOptions = { skip: !common || !chinese };

test("default component requires both OCR backends without changing the source version defaults", () => {
    const options = parseArgs([]);
    assert.equal(options.includeMlkitModels, true);
    assert.equal(options.versionCode, null);
    assert.equal(options.minAppVersion, null);
    assert.equal(options.mlkitCommonAar, null);
    assert.equal(options.mlkitChineseAar, null);
});

test("explicit component and host versions accept zero and nonnegative safe integers", () => {
    for (const value of [0, 3, 1620, Number.MAX_SAFE_INTEGER]) {
        const options = parseArgs(["--version-code", String(value), "--min-app-version", String(value)]);
        assert.equal(options.versionCode, value);
        assert.equal(options.minAppVersion, value);
    }
});

test("invalid component or host versions fail before collecting plugin inputs", () => {
    for (const flag of ["--version-code", "--min-app-version"]) {
        for (const args of [[flag], ...["", "-1", "1.5", "NaN", "Infinity", "9007199254740992", "1e3", " "].map(value => [flag, value])]) {
            const result = spawnSync(process.execPath, [script, ...args], { encoding: "utf8" });
            assert.equal(result.status, 1, JSON.stringify(args));
            assert.match(result.stderr, new RegExp(flag));
            assert.doesNotMatch(result.stderr, /找不到插件 APK|找不到 dex 中间产物/);
        }
    }
});

test("old PP-only payload fails explicitly instead of producing an incomplete MLKit component", () => {
    const files = new Map([["assets/ocr/models/fixture.bin", Buffer.from("pp-model")]]);
    assert.throws(() => addMlkitPayload(files, {}, "arm64-v8a"), /mlkit-common-aar/);
    assert.equal(files.get("assets/ocr/models/fixture.bin").toString(), "pp-model");
});

test("help documents actual AAR inputs and minimum host version without packing", () => {
    const result = spawnSync(process.execPath, [script, "--help"], { encoding: "utf8" });
    assert.equal(result.status, 0);
    assert.match(result.stdout, /--mlkit-common-aar/);
    assert.match(result.stdout, /--mlkit-chinese-aar/);
    assert.match(result.stdout, /--min-app-version/);
});

test("real cached AAR bytes merge all Chinese assets and the 16KB arm64 pipeline while preserving PP", realOptions, () => {
    const pp = Buffer.from("existing-pp-asset");
    const files = new Map([["assets/ocr/models/fixture.bin", pp]]);
    const result = addMlkitPayload(files, realInputs, "arm64-v8a");
    const expected = readZip(fs.readFileSync(chinese)).entries.filter(e => e.name.startsWith("assets/mlkit-google-ocr-models/") && !e.name.endsWith("/"));
    assert.equal(expected.length, 25);
    assert.equal(result.modelFiles.length, expected.length);
    assert.equal(result.modelBytes, 2_490_310);
    for (const entry of expected) assert.deepEqual(files.get(entry.name), entry.data, entry.name);
    assert.equal(files.get("assets/ocr/models/fixture.bin"), pp);
    const library = files.get("lib/arm64-v8a/libmlkit_google_ocr_pipeline.so");
    assert.equal(library.length, 11_064_544);
    assert.equal(sha256Hex(library), "fa41d509a661e8aa8b3e3ac1a28541f8823f308414fcad733fe26d61feea2646");
    const elf = elfInfo(library);
    assert.equal(elf.machine, 0xb7);
    assert.equal(elf.is64, true);
    assert.ok(elf.minLoadAlign >= 16384);
    assert.equal(result.sources.length, 2);
    assert.equal(result.sources[0].sha256, sha256Hex(fs.readFileSync(common)));
    assert.equal(result.sources[1].sha256, sha256Hex(fs.readFileSync(chinese)));
});

test("every required Chinese model must remain present even when pipeline loading can succeed", realOptions, () => {
    const complete = new Map();
    const result = addMlkitPayload(complete, realInputs, "arm64-v8a");
    for (const name of result.modelFiles) {
        const incomplete = new Map(complete);
        incomplete.delete(name);
        assert.throws(() => addMlkitPayload(incomplete, {}, "arm64-v8a"), /缺少完整 MLKit 模型/);
    }
    assert.equal(addMlkitPayload(complete, {}, "arm64-v8a").modelFiles.length, 25);
});

test("an identical AAR merge is stable and a different existing pipeline is not silently replaced", realOptions, () => {
    const files = new Map();
    const first = addMlkitPayload(files, realInputs, "arm64-v8a");
    const hashes = [...files].map(([name, bytes]) => [name, sha256Hex(bytes)]);
    const second = addMlkitPayload(files, realInputs, "arm64-v8a");
    assert.deepEqual(second, first);
    assert.deepEqual([...files].map(([name, bytes]) => [name, sha256Hex(bytes)]), hashes);
    files.set(first.library, Buffer.from("different-library"));
    assert.throws(() => addMlkitPayload(files, realInputs, "arm64-v8a"), /载荷冲突/);
    assert.equal(files.get(first.library).toString(), "different-library");
});

test("pipeline alone cannot be mistaken for complete Chinese OCR assets", realOptions, () => {
    assert.throws(() => addMlkitPayload(new Map(), { mlkitCommonAar: common }, "arm64-v8a"), /mlkit-chinese-aar/);
});
