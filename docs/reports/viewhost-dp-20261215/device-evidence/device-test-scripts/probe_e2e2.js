var BASE = "/storage/emulated/0/脚本/viewhost-dp-test/";
var out = { ts: new Date().toString() };
function rec(k, v) { out[k] = v; console.log("E2E " + k + "=" + (typeof v === "string" ? v.slice(0, 260) : JSON.stringify(v).slice(0, 500))); }
function vhInstances() { try { return engines.all().filter(function (e) { return String(e.getSource()).indexOf("viewhost-dp-test/service.js") >= 0; }).length; } catch (e) { return -1; } }
function q() { var r = api.ask("query", { max: 160 }); if (!r || r.__err) return { err: r && r.__err, nodes: [], texts: [] }; return { nodes: r.nodes || [], texts: (r.nodes || []).map(function (n) { return n.text || ""; }).filter(Boolean) }; }
function hasText(t) { var r = q(); return r.texts && r.texts.indexOf(t) >= 0; }
function rowsMap() { var r = q(); var m = {}; (r.nodes || []).forEach(function (n) { var mm = /^列表项 (\d+)$/.exec(String(n.text || "")); if (mm) m[mm[1]] = { y: Math.round(n.y), vis: n.vis, h: Math.round(n.h) }; }); return m; }
function waitFor(pred, ms) { var end = Date.now() + ms; var last = null; while (Date.now() < end) { try { last = api.ask("state"); if (last && !last.__err && pred(last)) return last; } catch (e) { } sleep(150); } return last; }
function brief(st) { if (!st || st.__err) return { err: st && st.__err }; return { hosted: st.hosted, live: st.liveCount, transparent: st.transparent, folded: st.folded, current: st.current, currentTargetId: st.currentTargetId, busy: st.busy ? st.busy.op : null, items: (st.items || []).map(function (x) { return { name: x.name, kind: x.kind, targetId: x.targetId, hostState: x.hostState, live: x.live, hosted: x.hosted, translucent: x.translucent, hidden: x.hidden, vw: x.vw, vh: x.vh, file: x.file ? x.file.slice(-10) : null, hostError: x.hostError }; }) }; }
var api = null;
try {
  try {
    var ks = java.lang.System.getProperties().stringPropertyNames().toArray();
    for (var i = 0; i < ks.length; i++) { var k = String(ks[i]); if (k.indexOf("viewhost.cancel.") === 0 || k.indexOf("viewhost.res.") === 0 || k.indexOf("viewhost.req.") === 0 || k === "viewhost.wake") { try { java.lang.System.clearProperty(k); } catch (eC) { } } }
  } catch (eCl) { }
  api = require("./api.js");
  var t0 = Date.now(); var ok = api.ensure();
  rec("1_ensure", { ok: ok, ms: Date.now() - t0, instances: vhInstances() });
  rec("2_state0", brief(api.ask("state")));
  var t1 = Date.now(); var lr = api.ask("launch", { file: BASE + "ui_app.js", host: true, wait: 25 }, 40000);
  rec("3_launch", { ms: Date.now() - t1, res: lr });
  rec("4_state1", brief(api.ask("state")));
  if (!lr || lr.__err || lr.hosted !== true) throw new Error("launch failed: " + JSON.stringify(lr));
  rec("5_query0", (function () { var r = q(); return { count: r.nodes.length, texts: r.texts, rows: rowsMap() }; })());
  rec("6_tap_btn", api.ask("tap", { text: "点我开始" })); sleep(350); rec("7_readback_click", hasText("状态: 已点击"));
  rec("8_tap_btn3", api.ask("tap", { text: "切换标题" })); sleep(350); rec("9_readback_title", hasText("ViewHost DP 已切换"));
  rec("10_setText", api.ask("setText", { hint: "输入内容", value: "你好DP-123" })); sleep(250); rec("11_readback_input", hasText("你好DP-123"));
  /* 滚动：真实 swipe 后回读行坐标变化 */
  var rB = rowsMap();
  var sw = api.ask("swipe", { x1: 540, y1: 1500, x2: 540, y2: 700 }, 15000); sleep(500); var rA = rowsMap();
  rec("12_swipe", { res: sw, row8Before: rB["8"], row8After: rA["8"], row13Before: rB["13"], row13After: rA["13"] });
  var scBefore = rowsMap();
  rec("13_tap_scroll_bottom", api.ask("tap", { text: "滚到底部" })); sleep(600); var scAfter = rowsMap();
  rec("14_scroll_bottom", { row13Before: scBefore["13"], row13After: scAfter["13"], row0After: scAfter["0"] });
  /* 截图（服务端原图 + MCP 回图） */
  var sn1 = api.ask("snap", { format: "jpeg", path: BASE + "shot_page.jpg" }, 15000); rec("15_snap_jpeg", sn1);
  var sn2 = api.ask("snap", { format: "png", path: BASE + "shot_page.png" }, 15000); rec("16_snap_png", sn2);
  try { var mr = api.handle("dev_snap", { maxWidth: 540 }); rec("17_mcp_snap", { isError: mr.isError, mime: mr.mime, imageLen: mr.image && mr.image.length, text: mr.text }); } catch (eM) { rec("17_mcp_snap", { err: String(eM) }); }
  /* 普通弹窗（搬移） */
  rec("18_tap_open_dialog", api.ask("tap", { text: "打开弹窗" }));
  var stD = waitFor(function (s) { return (s.items || []).some(function (x) { return x.kind === "win" && x.hosted; }); }, 6000);
  rec("19_state_dialog", brief(stD));
  var qd = q(); rec("20_query_dialog", { count: qd.nodes.length, texts: qd.texts });
  try { var sd = api.ask("snap", { format: "jpeg" }, 15000); rec("21_snap_dialog", sd); } catch (eSD) { rec("21_snap_dialog", { err: String(eSD) }); }
  /* 弹窗打开时：文本 tap 背景页按钮必须被拦截，不得穿透 */
  var bgTap = api.ask("tap", { text: "点我开始" }); rec("22_modal_guard_tap", bgTap);
  /* 弹窗按钮：确定 */
  rec("23_tap_positive", api.ask("tap", { text: "确定" })); sleep(1200);
  var stD2 = waitFor(function (s) { return !(s.items || []).some(function (x) { return x.kind === "win"; }); }, 5000);
  rec("24_state_after_dialog", brief(stD2));
  var qd2 = q(); rec("25_readback_dialog_ok", { texts: qd2.texts, hasPositive: qd2.texts.indexOf("状态: 弹窗确定") >= 0 });
  /* 透明 live 弹窗 */
  rec("26_banwake_translucent", api.ask("banwake", { on: true, mode: "translucent" })); sleep(800);
  rec("27_state_translucent", brief(api.ask("state")));
  rec("28_tap_open_dialog2", api.ask("tap", { text: "打开弹窗" }));
  var stL = waitFor(function (s) { return (s.liveCount || s.live || 0) >= 1; }, 7000);
  rec("29_state_live", brief(stL));
  var ql = q(); rec("30_query_live", { texts: ql.texts, count: ql.nodes.length });
  var bgTap2 = api.ask("tap", { text: "点我开始" }); rec("31_modal_guard_live", bgTap2);
  rec("32_tap_negative", api.ask("tap", { text: "取消" })); sleep(1500);
  var stL3 = waitFor(function (s) { return (s.liveCount || s.live || 0) === 0 && s.folded === false; }, 6000);
  rec("33_state_after_live", brief(stL3));
  var ql2 = q(); rec("34_readback_live_cancel", { texts: ql2.texts, hasNegative: ql2.texts.indexOf("状态: 弹窗取消") >= 0 });
  rec("35_banwake_opaque", api.ask("banwake", { on: true, mode: "opaque" })); sleep(700);
  rec("36_state_opaque", brief(api.ask("state")));
  /* unhost / host / finish */
  rec("37_unhost", api.ask("unhost", { file: BASE + "ui_app.js" })); sleep(500);
  rec("38_state_unhost", brief(api.ask("state")));
  var qu = api.ask("query"); rec("39_query_unhosted", qu && { err: qu.__err, name: qu.name });
  rec("40_host_again", api.ask("host", { file: BASE + "ui_app.js" })); sleep(500);
  rec("41_state_host_again", brief(api.ask("state")));
  rec("42_finish", api.ask("finish", { file: BASE + "ui_app.js" })); sleep(1200);
  rec("43_state_finish", brief(api.ask("state")));
  var ex1 = api.ask("exit", null, 8000); rec("44_exit1", ex1); sleep(2500);
  rec("45_after_exit1", { instances: vhInstances(), lease: String(java.lang.System.getProperty("viewhost.lease.owner") || "").slice(0, 60) });
  var t2 = Date.now(); var ok2 = api.ensure(); rec("46_restart_ensure", { ok: ok2, ms: Date.now() - t2, instances: vhInstances() });
  rec("47_state_restart", brief(api.ask("state")));
  var ex2 = api.ask("exit", null, 8000); rec("48_exit2", ex2); sleep(2500);
  rec("49_final", { instances: vhInstances(), lease: String(java.lang.System.getProperty("viewhost.lease.owner") || "").slice(0, 60) });
} catch (e) {
  rec("FATAL", String(e) + " @ " + (e && e.stack ? String(e.stack).split("\n").slice(0, 5).join(" | ") : ""));
  try { if (api) api.ask("exit", null, 5000); } catch (e2) { }
}
try { files.write(BASE + "e2e2-result.json", JSON.stringify(out, null, 2)); } catch (eW) { }
console.log("E2E2_DONE");
