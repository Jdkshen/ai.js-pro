/**
 * task-148 真机验证脚本：文件形态组件 PoC（**不装 APK**）。
 *
 * 目标：一次运行把「zip → 私有目录 → DexClassLoader + .so → 反射 ping」跑通，并把
 * 方案需要的对照实验一并测出来（librarySearchPath 有无、maps 里的映射、v1→v2 升级）。
 *
 * 前置（PC 侧，仓库根目录）：
 *   C:/Python314/python.exe -X utf8 tools/fixtures/file-component/build.py
 *   adb push output/file-comp-poc-20261116/poc-component.zip    /sdcard/Download/
 *   adb push output/file-comp-poc-20261116/poc-component-v2.zip /sdcard/Download/
 *
 * 运行：AI.js Pro 里新建脚本 → 粘贴本文件 → 运行（Rhino 即可）。
 * 输出：每行以 C-COMP-PROBE: 开头；同时会进 logcat（抓法见 README）。
 *
 * 注意：v1 装过之后再跑本脚本，installFromZip 会报 COMPONENT_VERSION_EXISTS（这是设计：
 * .so 不能卸载，同版本不覆盖）→ 脚本会自动退化成「只探测现装版本」。
 */

var LOADER_CLASS = "com.stardust.autojs.components.FileComponentLoader";
var COMPONENT_ID = "poc";
var V1_ZIP = "/sdcard/Download/poc-component.zip";
var V2_ZIP = "/sdcard/Download/poc-component-v2.zip";

function p(msg) {
    log("C-COMP-PROBE: " + msg);
}

function hostContext() {
    try {
        if (typeof context !== "undefined" && context) {
            return context;
        }
    } catch (e) { /* 某些引擎没有 context 全局 */ }
    try {
        if (typeof activity !== "undefined" && activity) {
            return activity;   // Activity 本身就是 Context
        }
    } catch (e) { }
    return null;
}

function mapsLines(needle) {
    var hits = [];
    var reader = null;
    try {
        reader = new java.io.BufferedReader(new java.io.InputStreamReader(new java.io.FileInputStream("/proc/self/maps")));
        var line;
        while ((line = reader.readLine()) !== null) {
            var text = "" + line;
            if (text.indexOf(needle) >= 0) {
                hits.push(text);
            }
        }
    } catch (error) {
        p("maps 读取失败: " + error);
    } finally {
        if (reader !== null) {
            try { reader.close(); } catch (ignored) { }
        }
    }
    return hits;
}

function main() {
    var ctx = hostContext();
    if (!ctx) {
        p("FAIL 拿不到宿主 Context（context / activity 全局都不存在）");
        return;
    }
    var L = Packages[LOADER_CLASS];
    if (!L) {
        p("FAIL 找不到 " + LOADER_CLASS + "（当前包没编进这条新分支？）");
        return;
    }
    p("host filesDir=" + ctx.getFilesDir().getAbsolutePath());
    p("components root=" + L.root(ctx).getAbsolutePath());

    // ---- 1) v1：安装 + 探测（正常路径）
    var v1 = null;
    try {
        v1 = L.installAndProbeJson(ctx, V1_ZIP, COMPONENT_ID);
        p("v1 install+probe " + v1);
    } catch (error) {
        p("v1 install+probe THREW（若是 COMPONENT_VERSION_EXISTS 属预期）: " + error);
        try {
            v1 = L.probeJson(ctx, COMPONENT_ID);
            p("v1 probe-only " + v1);
        } catch (error2) {
            p("v1 probe-only THREW: " + error2);
        }
    }

    // ---- 2) 对照实验：librarySearchPath 传 null（期望 nativePing 失败并点名 dlopen not found）
    try {
        p("control(no librarySearchPath) " + L.probeControlJson(ctx, COMPONENT_ID));
    } catch (error) {
        p("control THREW: " + error);
    }

    // ---- 3) 证据：已加载的 .so 是否出现在 /proc/self/maps
    var v1Maps = mapsLines("/components/" + COMPONENT_ID + "/");
    p("maps hits after v1 = " + v1Maps.length);
    for (var i = 0; i < v1Maps.length && i < 6; i++) {
        p("  maps[" + i + "] " + v1Maps[i]);
    }

    // ---- 4) v2：同名库的新版本（验证「升级 = 换目录」以及同名 SONAME 谁生效）
    try {
        p("v2 install+probe " + L.installAndProbeJson(ctx, V2_ZIP, COMPONENT_ID));
    } catch (error) {
        p("v2 install+probe THREW: " + error);
    }
    var v2Maps = mapsLines("/components/" + COMPONENT_ID + "/");
    p("maps hits after v2 = " + v2Maps.length + "（>0 且含两个版本目录 ⇒ 旧版本 .so 仍在进程里）");
    for (var j = 0; j < v2Maps.length && j < 8; j++) {
        p("  maps2[" + j + "] " + v2Maps[j]);
    }

    // ---- 5) 结论提示（给人看，不做任何自动判定）
    p("说明：v1 与 v2 的 .so 只有一个文件路径不同、SONAME 相同；若上面看到两个版本目录同时 in maps，");
    p("说明同一进程内确实无法「卸载旧版本」，升级后必须重启进程才能只保留一个。");
    p("DONE");
}

main();
