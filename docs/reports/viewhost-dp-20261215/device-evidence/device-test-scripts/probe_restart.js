var BASE = "/storage/emulated/0/脚本/viewhost-dp-test/";
var out = {};
var inst = function () { try { return engines.all().filter(function (e) { return String(e.getSource()).indexOf("viewhost-dp-test/service.js") >= 0; }).length; } catch (e) { return -1; } };
var api = require("./api.js");
try {
  var t0 = Date.now(); var ok1 = api.ensure(); out.ensure1 = { ok: ok1, ms: Date.now() - t0, instances: inst() };
  out.state0 = (function () { var s = api.ask("state"); return s && { hosted: s.hosted, items: s.items && s.items.length }; })();
  var ex = api.ask("exit", null, 8000); out.exit = ex && { bye: ex.bye, accepted: ex.accepted, completed: ex.completed };
  var t1 = Date.now(); var ok2 = api.ensure(); out.immediateEnsure = { ok: ok2, ms: Date.now() - t1, instances: inst() };
  var st = api.ask("state"); out.state1 = st && { hosted: st.hosted, items: st.items && st.items.length, err: st.__err };
  out.instancesMid = inst();
  var ex2 = api.ask("exit", null, 8000); out.exit2 = ex2 && { bye: ex2.bye, accepted: ex2.accepted };
  sleep(2500); out.final = { instances: inst(), lease: String(java.lang.System.getProperty("viewhost.lease.owner") || "").slice(0, 40) };
} catch (e) { out.err = String(e); try { api.ask("exit", null, 4000); } catch (e2) { } }
files.write(BASE + "restart-result.json", JSON.stringify(out, null, 2));
console.log("RESTART=" + JSON.stringify(out).slice(0, 1200));