// Run with Rhino shell VERSION_ES6; this loads the actual component recognition modules.
// It checks script compatibility and host forwarding, not native image classification.
var root = String(arguments[0] || "samples/象棋自动走棋");
var libraryFile = String(arguments[1] || "plugins/xiangqi-plugin/src/main/assets/scripts/library.js");
var modules = {};
var nativeRequire = typeof require === "function" ? require : null;
function check(value, message) { if (!value) throw new Error(message); }
function loadModule(file) {
    if (nativeRequire) {
        var loaded = nativeRequire(String(file));
        modules[String(file)] = { exports: loaded };
        return loaded;
    }
    var canonical = String(new java.io.File(file).getCanonicalPath()).replace(/\\/g, "/");
    if (modules[canonical]) return modules[canonical].exports;
    var module = { exports: {} };
    modules[canonical] = module;
    var dir = canonical.substring(0, canonical.lastIndexOf("/"));
    var localRequire = function (name) {
        var target = String(name);
        if (target.charAt(0) === ".") target = dir + "/" + target;
        return loadModule(target);
    };
    try {
        new Function("require", "module", "exports", "__dirname", readFile(canonical, "UTF-8"))(
            localRequire, module, module.exports, dir);
    } catch (error) {
        print("RHINO_MODULE_FAIL=" + canonical + " : " + error + " line=" + error.lineNumber);
        throw error;
    }
    return module.exports;
}
var reads = 0, readPaths = [];
function image() { return { width: 1056, height: 1176, recycle: function () { return true; } }; }
var colors = { red: function () { return 18; }, green: function () { return 52; }, blue: function () { return 86; } };
var images = {
    read: function (path) { reads++; readPaths.push(String(path)); return image(); },
    grayscale: function () { return image(); },
    pixel: function () { return 0xff123456; },
    countColor: function () { return 7; }
};
var files = { read: function (file) { return readFile(String(file), "UTF-8"); } };
var hostScope = Function("return this")();
hostScope.images = images; hostScope.colors = colors; hostScope.files = files;
var library = loadModule(libraryFile);
var board = library.board(nativeRequire ? root : String(new java.io.File(root).getCanonicalPath()).replace(/\\/g, "/"));
var adapter = board.adapter();
// VERSION_ES6 Rhino's const inside a loop is function-scoped and keeps its first
// initializer. The real FEN/glyph loops must observe every iteration instead.
var iterationValues = [], iterationClosures = [];
for (let iteration = 0; iteration < 3; iteration++) {
    let current = iteration;
    iterationValues.push(current);
    iterationClosures.push(function () { return current; });
}
check(iterationValues.join(",") === "0,1,2", "per-iteration local values are stale");
check(iterationClosures.map(function (read) { return read(); }).join(",") === "0,1,2", "loop closures lost their local values");
var fen = loadModule(root + "/src/chess/fen.js");
var parsed = fen.parseFen(fen.START_FEN);
check(parsed.ok && fen.pieceCount(parsed.board) === 32, "FEN loop must read all rows and pieces: " + JSON.stringify(parsed.errors));
check(fen.layoutOf(parsed.board) === fen.START_FEN.split(" ")[0], "FEN layout round-trip changed");
loadModule(root + "/src/vision/sift-board-locator.js");
check(adapter.imageApi() === images, "Rhino image global must remain intact");
var frame = adapter.readImage("fixture.png");
check(reads === 1 && adapter.sizeOf(frame).width === 1056, "Rhino read and dimensions forwarding failed");
check(adapter.countColor(frame, "#fff", {}) === 7, "Rhino countColor forwarding failed");
check(adapter.rgbAt(frame, 1, 2).join(",") === "18,52,86", "Rhino RGB forwarding failed");
var savedRead = adapter.readImage;
adapter.readImage = function () { throw new Error("INJECTED_READER_ADAPTER_IDENTITY"); };
try {
    board.readFile("/not-a-real-image.png", {});
    throw new Error("component reader used another adapter instance");
} catch (error) {
    check(String(error).indexOf("INJECTED_READER_ADAPTER_IDENTITY") >= 0, "reader must use the entrypoint's adapter: " + error);
} finally { adapter.readImage = savedRead; }
var locator = board.locator(), savedLocate = locator.locateBoardInImage, locateCalls = 0;
locator.locateBoardInImage = function () { locateCalls++; return { ok: false, reason: "identity-only fixture" }; };
try {
    var stopped = board.readFile("fixture.png", {});
    check(locateCalls === 1 && stopped.ok === false, "component reader must use the entrypoint's configured locator");
} finally { locator.locateBoardInImage = savedLocate; }
var factory = loadModule(root + "/src/vision/pipeline-factory.js");
var glyph = factory.createGlyphSource({ adapter: adapter, baseDir: root });
check(glyph.ready(), "Rhino must initialize the actual glyph template loader");
var templatePaths = {};
for (let index = 0; index < readPaths.length; index++) {
    if (readPaths[index].indexOf("glyph-tpl/") >= 0) templatePaths[readPaths[index]] = true;
}
check(Object.keys(templatePaths).length === 11, "Rhino template loop reused its first path: " + JSON.stringify(readPaths));
glyph.release();
board.release();
print("RHINO_RUNTIME_ADAPTER_OK modules=" + Object.keys(modules).length);
