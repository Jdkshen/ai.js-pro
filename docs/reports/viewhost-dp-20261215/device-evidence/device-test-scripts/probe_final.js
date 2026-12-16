var BASE = "/storage/emulated/0/脚本/viewhost-dp-final/";
var out = {};
var inst = function () { try { return engines.all().filter(function (e) { return String(e.getSource()).indexOf("viewhost-dp-final/service.js") >= 0; }).length; } catch (e) { return -1; } };
try {
  function sha(p) { var md = java.security.MessageDigest.getInstance("SHA-256"); var b = files.readBytes(p); var d = md.digest(b); var h = ""; for (var i = 0; i < d.length; i++) { var x = (d[i] & 0xff).toString(16); h += (x.length === 1 ? "0" : "") + x; } return { size: b.length, sha: h.slice(0, 16) }; }
  out.files = { service: sha(BASE + "service.js"), api: sha(BASE + "api.js") };
  var cx = Packages.org.mozilla.javascript.Context.enter(); cx.setLanguageVersion(200); out.compile = {};
  ["service.js", "api.js"].forEach(function (f) { var s = files.read(BASE + f); cx.compileString(s, BASE + f, 1, null); out.compile[f] = { compiled: true, chars: s.length }; });
  Packages.org.mozilla.javascript.Context.exit();
} catch (e) { out.compileErr = String(e); try { Packages.org.mozilla.javascript.Context.exit(); } catch (e2) { } }
var api = null;
try {
  api = require("./api.js");
  out.unknownOp = api.handle("dev_vh", { op: "no_such_op" });
  var t0 = Date.now(); out.ensure = { ok: api.ensure(), ms: Date.now() - t0, instances: inst() };
  var lr = api.ask("launch", { file: BASE + "ui_app.js", host: true, wait: 20 }, 30000); out.launch = lr;
  var q = api.ask("query", { max: 80 }); out.query = q && { count: q.nodes && q.nodes.length, hasTitle: (q.nodes || []).some(function (n) { return n.text === "ViewHost DP 测试页"; }) };
  out.tap = api.ask("tap", { text: "点我开始" }); sleep(350);
  var q2 = api.ask("query", { max: 80 }); out.readback = (q2.nodes || []).some(function (n) { return n.text === "状态: 已点击"; });
  var sn = api.ask("snap", { format: "jpeg" }, 15000); out.snap = sn && { w: sn.w, h: sn.h, bytes: sn.bytes, format: sn.format, tempPublished: sn.tempPublished };
  out.unhost = api.ask("unhost", { file: BASE + "ui_app.js" });
  out.finish = api.ask("finish", { file: BASE + "ui_app.js" }); sleep(800);
  out.st = (function () { var s = api.ask("state"); return s && { hosted: s.hosted, items: s.items && s.items.length, busy: s.busy }; })();
  out.exit = api.ask("exit", null, 8000); sleep(2200); out.final = { instances: inst(), lease: String(java.lang.System.getProperty("viewhost.lease.owner") || "").slice(0, 40) };
} catch (e) { out.err = String(e); try { if (api) api.ask("exit", null, 4000); } catch (e2) { } }
files.write(BASE + "result.json", JSON.stringify(out, null, 2));
console.log("FINAL=" + JSON.stringify(out).slice(0, 1600));