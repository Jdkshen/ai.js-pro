import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { fileURLToPath } from "node:url";
import test from "node:test";
import { parseArgs, nativeDeclaration, resolveMinAppVersion } from "./build-apkbuild-component.mjs";
import { validateManifest, buildZip, readZip } from "./lib/component-format.mjs";

test("omitting ABI preserves the historical native declaration exactly", () => {
    const options = parseArgs([]);
    assert.equal(options.abi, null);
    assert.equal(JSON.stringify(nativeDeclaration(options.abi)), '{"load":"none","libraries":[]}');
});

test("all four explicit ABIs remain valid with native.load=none", () => {
    for (const abi of ["arm64-v8a", "armeabi-v7a", "x86", "x86_64"]) {
        const options = parseArgs(["--abi", abi]);
        const native = nativeDeclaration(options.abi);
        const normalized = validateManifest({
            schema: 1, id: "apkbuilder", version: "1.0.2",
            entry: { dex: "dex/classes.dex", class: "com.jdkshen.apkbuilder.plugin.PluginRegistry", method: "loadDefault" },
            native,
        });
        assert.equal(normalized.nativeAbi, abi);
        assert.equal(normalized.nativeLoad, "none");
        assert.deepEqual(normalized.libraries, []);
    }
});

test("help describes the accepted ABIs without collecting or packing inputs", () => {
    const result = spawnSync(process.execPath, [fileURLToPath(new URL("./build-apkbuild-component.mjs", import.meta.url)), "--help"], { encoding: "utf8" });
    assert.equal(result.status, 0);
    assert.match(result.stdout, /--abi <abi>/);
    assert.match(result.stdout, /arm64-v8a\|armeabi-v7a\|x86\|x86_64/);
    assert.match(result.stdout, /--min-app-version <n>/);
});

test("minimum host version keeps plugin metadata by default and accepts explicit zero or safe integers", () => {
    const defaults = parseArgs([]);
    assert.equal(defaults.minAppVersion, null);
    assert.equal(resolveMinAppVersion(defaults.minAppVersion, 465), 465);
    for (const value of [0, 1620, Number.MAX_SAFE_INTEGER]) {
        const options = parseArgs(["--min-app-version", String(value)]);
        assert.equal(options.minAppVersion, value);
        assert.equal(resolveMinAppVersion(options.minAppVersion, 465), value);
    }
});

test("selected host compatibility metadata survives manifest serialization", () => {
    for (const expected of [0, 1620]) {
        const options = parseArgs(["--min-app-version", String(expected)]);
        const manifest = {
            schema: 1, id: "apkbuilder", version: "1.1.0", versionCode: 4,
            entry: { dex: "dex/classes.dex", class: "com.jdkshen.apkbuilder.plugin.PluginRegistry", method: "loadDefault" },
            native: nativeDeclaration(null),
            minAppVersion: resolveMinAppVersion(options.minAppVersion, 465),
        };
        validateManifest(manifest);
        const zip = buildZip([{name: "component.json", data: Buffer.from(JSON.stringify(manifest))}]);
        const restored = JSON.parse(readZip(zip.buffer).entries[0].data);
        assert.equal(restored.minAppVersion, expected);
        assert.equal(restored.versionCode, 4);
    }
});

test("invalid or missing host versions fail before looking for APK or DEX inputs", () => {
    const script = fileURLToPath(new URL("./build-apkbuild-component.mjs", import.meta.url));
    for (const args of [
        ...["", "-1", "1.5", "NaN", "Infinity", "9007199254740992", "0x10", "1e3", " "]
            .map(value => ["--min-app-version", value]),
        ["--min-app-version"], ["--min-app-version", "--out", "unused"],
    ]) {
        const result = spawnSync(process.execPath, [script, ...args], { encoding: "utf8" });
        assert.equal(result.status, 1, JSON.stringify(args));
        assert.match(result.stderr, /--min-app-version/);
        assert.doesNotMatch(result.stderr, /找不到插件 APK|找不到 dex 中间产物/);
    }
});

test("unknown or missing ABI is rejected before input lookup", () => {
    const script = fileURLToPath(new URL("./build-apkbuild-component.mjs", import.meta.url));
    for (const args of [["--abi", "mips"], ["--abi", ""], ["--abi"]]) {
        const result = spawnSync(process.execPath, [script, ...args], { encoding: "utf8" });
        assert.equal(result.status, 1);
        assert.match(result.stderr, /--abi/);
        assert.doesNotMatch(result.stderr, /找不到插件 APK|找不到 dex 中间产物/);
    }
    assert.throws(() => nativeDeclaration("mips"), /--abi/);
});
