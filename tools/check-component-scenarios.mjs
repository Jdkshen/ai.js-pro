#!/usr/bin/env node
// 组件升级场景测试（architecture-overview.md §3 / 代码架构总览 §9、§14 的验收项）。
//
// 场景 A（upgrade，apkbuilder）：
//   1) 设备装旧版（replaceExisting 覆盖）→ 2) file_component_download 不升级（保持旧版）
//   → 3) ui-retry 显式升级到目录最新 → 4) MCP auto_status / list / 脚本进程 ComponentRegistry 三处版本一致。
// 场景 B（checksum，ocr）：
//   1) 复制并篡改组件 ZIP 内 component.json 字节 → 2) file_component_install 被拒
//   → 3) 旧版 active 不变 → 4) 旧版仍能真实创建 OCR 会话（$ocr.create）。
//
// 用法：node tools/check-component-scenarios.mjs --device cccc62c7 [--scenario upgrade|checksum|all]
// 退出码：0 全过；1 有失败；2 参数/设备问题。

import fs from 'node:fs';
import path from 'node:path';
import http from 'node:http';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const args = process.argv.slice(2);
function flag(name, fallback) { const i = args.indexOf(name); return i >= 0 && args[i + 1] ? args[i + 1] : fallback; }
const DEVICE = flag('--device', '');
const SCENARIO = flag('--scenario', 'all');
const CATALOG = path.join(ROOT, '.artifacts', 'updates', 'components', 'components.json');
const COMP_DIR = path.dirname(CATALOG);
const TOOL_DIR = '/storage/emulated/0/脚本';

if (!DEVICE) { console.log('需要 --device <serial>'); process.exit(2); }

const results = [];
function record(name, ok, detail) { results.push({ name, ok, detail }); console.log("  " + (ok ? "✓" : "✗") + " [" + name + "] " + detail); }

function mcp(name, argsObj) {
  return new Promise(function (resolve) {
    const payload = { jsonrpc: "2.0", id: Math.floor(Math.random() * 100000), method: "tools/call", params: { name, arguments: argsObj || {} } };
    const body = Buffer.from(JSON.stringify(payload), "utf8");
    const req = http.request({ host: "127.0.0.1", port: 18768, path: "/mcp", method: "POST",
      headers: { "content-type": "application/json; charset=utf-8", accept: "application/json, text/event-stream", "content-length": body.length } },
      function (res) { let b = ""; res.on("data", function (c) { b += c; }); res.on("end", function () {
        try { const j = JSON.parse(b); const t = j.result && j.result.content && j.result.content[0] && j.result.content[0].text; const o = JSON.parse(t); resolve(o.data || o); }
        catch (e) { resolve({ error: "unparsed: " + String(b).slice(0, 200) }); }
      }); });
    req.on("error", function (e) { resolve({ error: String(e.message || e) }); });
    req.write(body); req.end();
  });
}

function adb(arr, timeoutMs) { return execFileSync("adb", ["-s", DEVICE].concat(arr), { encoding: "utf8", timeout: timeoutMs || 120000 }).trim(); }

async function waitJob(jobId) {
  for (let i = 0; i < 60; i++) {
    await new Promise(function (r) { setTimeout(r, 2500); });
    const s = await mcp("apk_job_status", { jobId });
    const state = s.state || (s.job && s.job.state);
    if (state && /SUCCEEDED|FAILED|CANCELLED/.test(state)) {
      const res = await mcp("apk_job_result", { jobId });
      return { state, content: String(res.content || ""), raw: res };
    }
  }
  return { state: "TIMEOUT", content: "" };
}

async function componentStatus(id) {
  const st = await mcp("file_component_auto_status", { id });
  return { version: st.version, state: st.state, trigger: st.trigger, code: st.code, error: st.error };
}

async function pollUntilVersion(id, version, timeoutMs) {
  const deadline = Date.now() + (timeoutMs || 180000);
  while (Date.now() < deadline) {
    const st = await componentStatus(id);
    if (st.version === version) return st;
    if (st.state === "failed" && st.code) return st;
    await new Promise(function (r) { setTimeout(r, 3000); });
  }
  return await componentStatus(id);
}

function readScenarioPayload(data) {
  const text = JSON.stringify(data);
  const idx = text.indexOf("SCEN:");
  if (idx < 0) return null;
  let rest = text.slice(idx + 5).replace(/\\"/g, '"');
  const end = rest.indexOf("}");
  if (end < 0) return null;
  try { return JSON.parse(rest.slice(0, end + 1)); } catch (e) { return null; }
}

async function activeVersionFromRegistry(id) {
  const source = [
    "var out = {};",
    "try {",
    "  var R = Java.type(\"com.stardust.autojs.components.ComponentRegistry\");",
    "  var d = R.activeOrNull(context, \"" + id + "\");",
    "  out.version = d ? String(d.version()) : \"\";",
    "  out.dir = d ? String(d.versionDir()) : \"\";",
    "} catch (e) { out.error = String(e); }",
    "console.log(\"SCEN:\" + JSON.stringify(out));",
  ].join("\n");
  const data = await mcp("run_script", { engine: "quickjs", source, wait: true, timeoutSeconds: 90 });
  return readScenarioPayload(data) || { error: "无 SCEN 载荷", raw: JSON.stringify(data).slice(0, 300) };
}

async function scenarioUpgrade(id) {
  id = id || "apkbuilder";
  console.log("\n=== 场景 A：组件升级链路（" + id + "）===");
  const cat = JSON.parse(fs.readFileSync(CATALOG, "utf8").replace(/^\uFEFF/, ""));
  const entries = (cat.components || []).filter(function (c) { return c.id === id; });
  if (entries.length < 2) { record("upgrade.precondition", false, "目录里 " + id + " 少于 2 个版本，无法模拟升级"); return; }
  entries.sort(function (x, y) { return Number(y.versionCode) - Number(x.versionCode); });
  const latest = entries[0]; const older = entries[entries.length - 1];
  const olderZipName = decodeURIComponent(String(older.url).split("/").pop());
  const olderZip = path.join(COMP_DIR, olderZipName);
  const latestVersion = String(latest.version); const olderVersion = String(older.version);
  const before = await componentStatus(id);
  record("upgrade.before", before.state === "ready", "当前 active=" + before.version + " state=" + before.state);
  if (before.version !== olderVersion) {
    adb(["push", olderZip, TOOL_DIR + "/" + olderZipName], 600000);
    const inst = await mcp("file_component_install", { path: olderZipName, id, replaceExisting: true });
    const job = inst.jobId ? await waitJob(inst.jobId) : { state: inst.state || "NOJOB", content: JSON.stringify(inst).slice(0, 200) };
    const afterInstall = await componentStatus(id);
    record("upgrade.install-old", afterInstall.version === olderVersion && job.state === "SUCCEEDED", "job=" + job.state + " active=" + afterInstall.version + "（期望 " + olderVersion + "）");
  } else record("upgrade.install-old", true, "已是旧版 " + olderVersion + "，跳过降级安装");
  await mcp("file_component_download", { id });
  await new Promise(function (r) { setTimeout(r, 4000); });
  const afterDownload = await componentStatus(id);
  record("upgrade.download-no-upgrade", afterDownload.version === olderVersion, "download 后 active=" + afterDownload.version + "（期望仍 " + olderVersion + "，trigger=" + afterDownload.trigger + "）");
  const retrySource = [
    "var out = {};",
    "try {",
    "  var P = Java.type(\"com.stardust.autojs.components.ComponentAutoProvisioner\");",
    "  P.ensureAsync(context, \"" + id + "\", \"ui-retry\");",
    "  out.triggered = true;",
    "} catch (e) { out.error = String(e); }",
    "console.log(\"SCEN:\" + JSON.stringify(out));",
  ].join("\n");
  const retryRun = await mcp("run_script", { engine: "quickjs", source: retrySource, wait: true, timeoutSeconds: 90 });
  console.log("    ui-retry 触发: " + JSON.stringify(readScenarioPayload(retryRun)));
  const upgraded = await pollUntilVersion(id, latestVersion, 180000);
  record("upgrade.ui-retry", upgraded.version === latestVersion, "ui-retry 后 active=" + upgraded.version + "（期望 " + latestVersion + "，trigger=" + upgraded.trigger + "）");
  const listData = await mcp("file_component_list", {});
  const listItem = (listData.items || []).find(function (x) { return x.id === id; });
  const registry = await activeVersionFromRegistry(id);
  const versions = { autoStatus: upgraded.version, list: listItem ? listItem.activeVersion : null, registry: registry.version };
  record("upgrade.version-consistency", versions.autoStatus === latestVersion && versions.list === latestVersion && versions.registry === latestVersion, "auto_status=" + versions.autoStatus + " list=" + versions.list + " registry=" + versions.registry + (registry.error ? " err=" + registry.error : ""));
  try { adb(["shell", "rm", "-f", TOOL_DIR + "/" + olderZipName], 30000); } catch (e) { }
}

async function scenarioChecksum() {
  console.log("\n=== 场景 B：ZIP 校验失败后旧版仍可用（ocr）===");
  const cat = JSON.parse(fs.readFileSync(CATALOG, "utf8").replace(/^\uFEFF/, ""));
  const entries = (cat.components || []).filter(function (c) { return c.id === "ocr"; });
  if (!entries.length) { record("checksum.precondition", false, "目录里没有 ocr 条目"); return; }
  const entry = entries[0];
  const zipName = decodeURIComponent(String(entry.url).split("/").pop());
  const src = path.join(COMP_DIR, zipName);
  const corruptedName = "corrupted-" + zipName;
  const corrupted = path.join(ROOT, "output", corruptedName);
  fs.mkdirSync(path.dirname(corrupted), { recursive: true });
  const ps = [
    "Add-Type -AssemblyName System.IO.Compression.FileSystem;",
    "$src = \"" + src.replace(/\\/g, "\\\\") + "\";",
    "$dst = \"" + corrupted.replace(/\\/g, "\\\\") + "\";",
    "Copy-Item -LiteralPath $src -Destination $dst -Force;",
    "$zip = [System.IO.Compression.ZipFile]::Open($dst, \"Update\");",
    // 篡改「载荷文件」而不是 component.json：让清单仍可解析，触发文件摘要/内容校验失败。
    "$e = $zip.Entries | Where-Object { $_.FullName -ne \"component.json\" -and $_.Length -gt 1024 } | Sort-Object Length -Descending | Select-Object -First 1;",
    "if (-not $e) { $e = $zip.Entries | Where-Object { $_.FullName -ne \"component.json\" } | Select-Object -First 1 };",
    "$len = [int]$e.Length;",
    "$stream = $e.Open(); $buf = New-Object byte[] $len; $n = $stream.Read($buf,0,$len); $stream.Close();",
    "for ($i = 0; $i -lt 16 -and $i -lt $len; $i++) { $buf[$i] = [byte]($buf[$i] -bxor 255) };",
    "$out = $e.Open(); $out.SetLength(0); $out.Write($buf,0,$len); $out.Close(); $zip.Dispose(); Write-Output (\"TAMPERED \" + $e.FullName)",
  ].join(" ");
  try { execFileSync("powershell", ["-NoProfile", "-Command", ps], { encoding: "utf8", timeout: 180000 }); record("checksum.craft", true, "已生成篡改 ZIP（" + corruptedName + "）"); }
  catch (e) { record("checksum.craft", false, "篡改失败: " + String(e.message || e).slice(0, 200)); return; }
  const beforeOcr = await componentStatus("ocr");
  adb(["push", corrupted, TOOL_DIR + "/" + corruptedName], 600000);
  const inst = await mcp("file_component_install", { path: corruptedName, id: "ocr", replaceExisting: true });
  const job = inst.jobId ? await waitJob(inst.jobId) : { state: inst.state || "NOJOB", content: JSON.stringify(inst).slice(0, 300) };
  const rejected = job.state === "FAILED" || /sha|摘要|hash|INVALID|校验|COMPONENT/i.test(String(job.content));
  record("checksum.install-rejected", rejected, "job=" + job.state + " 片段=" + String(job.content).slice(0, 160));
  const afterOcr = await componentStatus("ocr");
  record("checksum.old-version-intact", afterOcr.version === beforeOcr.version && afterOcr.state === "ready", "active 保持=" + afterOcr.version + " state=" + afterOcr.state);
  const loadSource = [
    "var out = {};",
    "try {",
    "  var s = $ocr.create({ backend: \"ppocr\" });",
    "  out.created = true;",
    "  try { out.backend = s.backend; } catch (e) {}",
    "  try { s.release(); out.released = true; } catch (e) { out.releaseError = String(e); }",
    "} catch (e) { out.error = String(e); }",
    "console.log(\"SCEN:\" + JSON.stringify(out));",
  ].join("\n");
  const loadData = await mcp("run_script", { engine: "quickjs", source: loadSource, wait: true, timeoutSeconds: 120 });
  const payload = readScenarioPayload(loadData);
  record("checksum.old-version-loadable", !!(payload && payload.created), "OCR 会话创建=" + JSON.stringify(payload));
  try { adb(["shell", "rm", "-f", TOOL_DIR + "/" + corruptedName], 30000); } catch (e) { }
  try { fs.rmSync(corrupted, { force: true }); } catch (e) { }
}

(async function main() {
  try { if (adb(["get-state"]) !== "device") { console.log("设备未连接: " + DEVICE); process.exit(2); } }
  catch (e) { console.log("设备未连接: " + DEVICE + " " + String(e.message || e).slice(0, 120)); process.exit(2); }
  if (SCENARIO === "upgrade" || SCENARIO === "all") await scenarioUpgrade("apkbuilder");
  if (SCENARIO === "checksum" || SCENARIO === "all") await scenarioChecksum();
  const failed = results.filter(function (r) { return !r.ok; }).length;
  console.log("\n场景结论：" + (failed ? "发现 " + failed + " 项失败" : "全部通过（" + results.length + " 项）"));
  process.exit(failed ? 1 : 0);
})().catch(function (e) { console.log("✗ [UNEXPECTED] " + String(e && e.stack || e)); process.exit(1); });