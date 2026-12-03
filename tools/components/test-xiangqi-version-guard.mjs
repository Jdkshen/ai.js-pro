#!/usr/bin/env node
// Lead 2026-11-21：组件版本防降级守卫的回归测试。
//
// 背景：project-versions.json 曾长期落后于已发布组件（象棋 1.1.4/VC7，而目录里是 1.2.2/VC10），
// 构建脚本默认读该文件 ⇒ 不带 --version 重建会悄悄产出「更低版本号」的组件包。
// 本测试钉住：① 低于已发布 versionCode 必须抛错；② 等于/高于必须放行；③ 清单缺失时不可误伤。
import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import test from "node:test";
import { assertNotDowngrade, publishedVersionCode } from "./build-xiangqi-component.mjs";

function fixture(components) {
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), "xq-guard-"));
    const rel = ".artifacts/updates/components/components.json";
    fs.mkdirSync(path.dirname(path.join(dir, rel)), { recursive: true });
    if (components) {
        fs.writeFileSync(path.join(dir, rel), JSON.stringify({ schema: 1, generatedAt: "x", components }), "utf8");
    }
    return dir;
}

test("低于已发布 versionCode 时拒绝构建", () => {
    const dir = fixture([{ id: "xiangqi", version: "1.2.2", versionCode: 10 }]);
    assert.throws(() => assertNotDowngrade(dir, "xiangqi", "1.1.4", 7), /拒绝降级构建/);
});

test("等于或高于已发布 versionCode 时放行", () => {
    const dir = fixture([{ id: "xiangqi", version: "1.2.2", versionCode: 10 }]);
    assert.doesNotThrow(() => assertNotDowngrade(dir, "xiangqi", "1.2.2", 10));
    assert.doesNotThrow(() => assertNotDowngrade(dir, "xiangqi", "1.3.1", 16));
});

test("目录里没有该组件或清单缺失时放行（不可误伤首次构建）", () => {
    assert.doesNotThrow(() => assertNotDowngrade(fixture(null), "xiangqi", "0.0.1", 1));
    assert.doesNotThrow(() => assertNotDowngrade(fixture([{ id: "ocr", version: "1.0.2", versionCode: 3 }]), "xiangqi", "0.0.1", 1));
});

test("取同一组件在册的最高 versionCode（兼容目录里保留旧版）", () => {
    const dir = fixture([
        { id: "xiangqi", version: "1.2.0", versionCode: 8 },
        { id: "xiangqi", version: "1.2.2", versionCode: 10 },
        { id: "xiangqi", version: "1.2.1", versionCode: 9 }
    ]);
    assert.deepEqual(publishedVersionCode(dir, "xiangqi"), { version: "1.2.2", versionCode: 10 });
});
