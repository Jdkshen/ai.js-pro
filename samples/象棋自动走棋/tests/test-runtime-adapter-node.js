"use strict";
// The production Node24 prelude and images facade run against a protocol fixture.
// These tests check synchronous forwarding and ownership, never claim to classify a real board.
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const sample = path.resolve(__dirname, "..");
const repo = path.resolve(sample, "../..");
const adapterFile = path.join(sample, "src/runtime/aijs-adapter.js");

// QuickJS uses existing native globals; resolving an adapter must not import Node modules.
{
    const nativeImages = { read() { return { width: 30, height: 40 }; } };
    const context = vm.createContext({ images: nativeImages, module: { exports: {} },
        require() { throw new Error("QuickJS globals must not require a Node module"); } });
    vm.runInContext(fs.readFileSync(adapterFile, "utf8"), context, { filename: adapterFile });
    const adapter = context.module.exports;
    assert.equal(adapter.imageApi(), nativeImages);
    assert.equal(adapter.readImage("test.png").width, 30);
    assert.equal(adapter.typeOf("images.read"), "function");
}

const calls = [], frames = new Map(), features = new Set();
let nextId = 1, failMatch = false, noMatch = false;
function allocate(width, height) {
    const frame = { id: nextId++, width, height };
    frames.set(frame.id, frame);
    return frame;
}
function response(value) { return JSON.stringify({ ok: true, value }); }
globalThis.__autojsHost = raw => {
    const request = JSON.parse(raw);
    calls.push(request);
    if (request.kind === "poll") return response({ events: [] });
    if (request.kind === "keepalive") return response(true);
    if (request.kind === "lifecycle" && request.action === "prepareExit") return response(true);
    if (request.kind === "files" && request.action === "read") return response(fs.readFileSync(request.args.path, "utf8"));
    if (request.kind === "image") {
        const source = frames.get(request.id);
        switch (request.action) {
            case "read": return response(request.path.includes("glyph-tpl") ? allocate(68, 68) : allocate(1056, 1176));
            case "sizeOf": return response({ width: source.width, height: source.height });
            case "pixel": return response(0xff123456 | 0);
            case "grayscale": case "threshold": return response(allocate(source.width, source.height));
            case "clip": return response(allocate(request.region[2], request.region[3]));
            case "resize": return response(allocate(34, 34));
            case "countColor": return response(7);
            case "matchTemplate": return response({ matches: [{ x: 6, y: 7, similarity: 0.92 }] });
            case "analyzeXiangqiBoard": return response({ ok: false, reason: "native protocol fixture, no classifier" });
            case "detectXiangqiCircles": return response([]);
            case "recycle": frames.delete(request.id); return response(true);
            case "detectAndComputeFeatures": {
                const feature = { id: nextId++, width: source.width, height: source.height,
                    scale: request.scale || 1, count: 12, method: "SIFT" };
                features.add(feature.id); return response(feature);
            }
            case "recycleFeatures": features.delete(request.id); return response(true);
            case "matchFeatures":
                if (failMatch) return JSON.stringify({ ok: false, error: "injected native SIFT failure" });
                if (noMatch) return response(null);
                return response({ topLeft: { x: 0, y: 0 }, topRight: { x: 1056, y: 0 },
                    bottomLeft: { x: 0, y: 1176 }, bottomRight: { x: 1056, y: 1176 },
                    center: { x: 528, y: 588 }, matches: 12 });
        }
    }
    return JSON.stringify({ ok: false, error: "unexpected test host request: " + JSON.stringify(request) });
};
const assets = path.join(repo, "modules/engine/src/main/assets/node24");
new Function("require", fs.readFileSync(path.join(assets, "prelude.js"), "utf8"))(require);
new Function("require", fs.readFileSync(path.join(assets, "modules/images.js"), "utf8"))(require);
const basic = globalThis.images;
assert.equal(typeof basic.grayscale, "undefined", "fixture must retain the real incomplete global facade");
assert.equal(typeof basic.analyzeXiangqiBoard, "undefined");
const adapter = require(adapterFile);
const api = adapter.imageApi();
assert.notEqual(api, basic);
assert.equal(globalThis.images, basic, "adapter must not replace host globals");
delete globalThis.images;
assert.equal(adapter.typeOf("images.read"), "function", "Node image modules remain usable without a global alias");
assert.equal(adapter.capabilities().analyzeXiangqiBoard, true);
const frame = adapter.readImage(path.join(sample, "assets/board-sift/board.png"));
assert.equal(typeof frame.then, "undefined");
assert.deepEqual(adapter.rgbAt(frame, 1, 2), [18, 52, 86]);
assert.equal(adapter.countColor(frame, "#fff", { region: { x: 1, y: 2, width: 3, height: 4 } }), 7);
assert.deepEqual(calls.filter(c => c.action === "countColor").at(-1).region, [1, 2, 3, 4]);
assert.deepEqual(adapter.analyzeXiangqiBoard(frame), { ok: false, reason: "native protocol fixture, no classifier" });
assert.deepEqual(adapter.detectXiangqiCircles(frame, { originX: 1, originY: 2, stepX: 3, stepY: 4 }), []);
const matchOptions = { threshold: 0.7, max: 1 };
const matched = api.matchTemplate(frame, frame, matchOptions);
assert.equal(matched.matches[0].similarity, 0.92);
assert.deepEqual(matched.matches[0].point, { x: 6, y: 7 });
assert.equal(calls.filter(c => c.action === "matchTemplate").at(-1).limit, 1);
assert.deepEqual(matchOptions, { threshold: 0.7, max: 1 }, "mapping must not mutate caller options");
const gray = api.grayscale(frame), binary = api.threshold(gray, 140, 255);
assert.equal(typeof gray.then, "undefined"); assert.equal(typeof binary.then, "undefined");
gray.recycle(); binary.recycle();

// The production Glyph factory must load templates through the local sync facade.
const factory = require(path.join(sample, "src/vision/pipeline-factory.js"));
const glyph = factory.createGlyphSource({ adapter, baseDir: sample });
assert.equal(glyph.ready(), true);
assert.equal(calls.filter(c => c.action === "read" && c.path.includes("glyph-tpl")).length, 11);
glyph.release();
assert.equal(frames.size, 1, "all glyph template images must be released");

const matcher = api.createSiftMatcher(path.join(sample, "assets/board-sift/board.png"), { scale: 0.5, templateScale: 0.5 });
assert.equal(matcher.match(frame).matched, true);
assert.equal(features.size, 0, "actual prelude owns and releases per-match feature handles");
noMatch = true; assert.equal(matcher.match(frame), null); noMatch = false;
failMatch = true; assert.throws(() => matcher.match(frame), /injected native SIFT failure/); failMatch = false;
assert.equal(features.size, 0);
matcher.recycle(); matcher.close();
assert.throws(() => matcher.match(frame), /已释放/);
assert.equal(frames.size, 1);

// Real library -> locator -> SIFT mapping, using only native protocol fixture corners.
const library = require(path.join(repo, "plugins/xiangqi-plugin/src/main/assets/scripts/library.js"));
const board = library.board(sample);
const located = board.locate(frame);
assert.equal(located.ok, true, JSON.stringify(located));
assert.equal(located.method, "sift");
assert.equal(located.grid.originX, 69.4);
board.release(); frame.recycle();
assert.equal(frames.size, 0, "component release must close SIFT template images");
assert.equal(features.size, 0);
assert.equal(calls.some(c => c.kind === "projection"), false, "offline reads must not request capture permission");
assert.equal(globalThis.images, undefined, "module-only mode must not publish a replacement global");
console.log("NODE_RUNTIME_ADAPTER_OK: production prelude, sync images/colors/files, glyph templates, SIFT lifecycle and native failures");
process.exit(0);
