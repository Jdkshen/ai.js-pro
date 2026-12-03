#!/usr/bin/env node
// 资源表一致性守卫（2026-11-22）。
//
// 背景：资源表指纹 = APK 内 resources.arsc 的 sha256（本次离线验证：宿主 dev-1632=b9a1f32d、
// apkbuilder 1.0.11 模板=35f21368、打包版=548da0b3 —— 打包还会重写 arsc 的包名串）。
// CompiledProjectResources 用 sidecar.appResourcesSha256 对比「运行时宿主 APK 的 arsc sha」，
// 所以按「宿主」编译的 project-res 在打包版里必然对不上（宿主资源集 ≠ 模板资源集）。
//
// 本守卫在发布前检查：
//   1) 宿主候选 APK 与打包模板（组件 zip 里的 assets/template.apk）的 arsc 是否一致；
//   2) 工程 build/project-res.json 的 appResourcesSha256 是否等于宿主 arsc。
// 任一不一致 → 退出码 1，并打印两侧 sha/大小与修复建议。
//
// 用法：
//   node tools/check-resource-table-parity.mjs
//   node tools/check-resource-table-parity.mjs --host <apk> --template <component.zip|template.apk> --script <project-res.json>
//   node tools/check-resource-table-parity.mjs --json
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const args = process.argv.slice(2);
function flag(name, fallback) { const i = args.indexOf(name); return i >= 0 && args[i + 1] ? args[i + 1] : fallback; }
const JSON_OUT = args.includes('--json');

function latestHostApk() {
  const dir = path.join(ROOT, '.artifacts', 'flutter-release-candidate');
  if (!fs.existsSync(dir)) return null;
  const files = fs.readdirSync(dir).filter(function (f) { return /^AI-js-Pro-Flutter-release-candidate-\d+\.apk$/.test(f); });
  files.sort(function (x, y) { return fs.statSync(path.join(dir, y)).mtimeMs - fs.statSync(path.join(dir, x)).mtimeMs; });
  return files.length ? path.join(dir, files[0]) : null;
}
function componentTemplateZip() {
  const dir = path.join(ROOT, '.artifacts', 'updates', 'components');
  if (!fs.existsSync(dir)) return null;
  const zips = fs.readdirSync(dir).filter(function (f) { return /^apkbuilder-component-.*\.zip$/.test(f); });
  zips.sort(function (x, y) { return fs.statSync(path.join(dir, y)).mtimeMs - fs.statSync(path.join(dir, x)).mtimeMs; });
  return zips.length ? path.join(dir, zips[0]) : null;
}
// 用 Windows 自带 tar 直接从 zip/apk 抽条目到内存（避免 PowerShell 转义）。
function entryBytes(archive, entry) {
  try {
    const buf = execFileSync('tar', ['-xf', archive, '-O', entry], { cwd: ROOT, timeout: 600000, maxBuffer: 256 * 1024 * 1024 });
    return { bytes: buf.length, sha256: crypto.createHash('sha256').update(buf).digest('hex') };
  } catch (error) { return { error: String((error.stderr && error.stderr.toString()) || error.message).slice(0, 200) }; }
}
function arscOf(apkPath) { const r = entryBytes(apkPath, 'resources.arsc'); if (r.error) return r; return { sha256: r.sha256, size: r.bytes }; }

(function main() {
  const hostPath = flag('--host', '') || latestHostApk();
  const templatePath = flag('--template', '') || componentTemplateZip();
  const scriptPath = flag('--script', '');
  const problems = [];
  const result = { ok: true, host: null, template: null, script: null, problems };
  if (!hostPath || !fs.existsSync(hostPath)) { console.log('✗ 找不到宿主候选 APK（用 --host 指定）'); process.exit(2); }
  result.host = { path: hostPath, ...arscOf(hostPath) };
  if (!result.host.sha256) problems.push('读宿主 resources.arsc 失败：' + (result.host.error || '?'));

  if (!templatePath || !fs.existsSync(templatePath)) {
    problems.push('找不到打包模板（用 --template 指定组件 zip 或 template.apk）');
  } else if (/\.zip$/i.test(templatePath)) {
    const tmp = path.join(ROOT, 'output', 'res-parity', 'template.apk');
    fs.mkdirSync(path.dirname(tmp), { recursive: true });
    let extracted = null;
    try {
      const buf = execFileSync('tar', ['-xf', templatePath, '-O', 'assets/template.apk'], { cwd: ROOT, timeout: 600000, maxBuffer: 256 * 1024 * 1024 });
      fs.writeFileSync(tmp, buf);
      extracted = tmp;
    } catch (error) { problems.push('组件 ZIP 里取 assets/template.apk 失败：' + String((error.stderr && error.stderr.toString()) || error.message).slice(0, 160)); }
    if (extracted) {
      result.template = { path: templatePath + '!assets/template.apk', ...arscOf(extracted) };
      fs.rmSync(extracted, { force: true });
      if (!result.template.sha256) problems.push('读模板 resources.arsc 失败：' + (result.template.error || '?'));
    }
  } else {
    result.template = { path: templatePath, ...arscOf(templatePath) };
    if (!result.template.sha256) problems.push('读模板 resources.arsc 失败：' + (result.template.error || '?'));
  }

  if (scriptPath && fs.existsSync(scriptPath)) {
    try {
      const j = JSON.parse(fs.readFileSync(scriptPath, 'utf8'));
      result.script = { path: scriptPath, appResourcesSha256: j.appResourcesSha256 || null };
    } catch (error) { problems.push('读工程 sidecar 失败：' + String(error.message || error).slice(0, 120)); }
  }

  if (result.host.sha256 && result.template.sha256 && result.host.sha256 !== result.template.sha256) {
    problems.push('宿主资源表 ≠ 打包模板资源表：宿主 ' + result.host.sha256.slice(0, 12) + '…(' + result.host.size + 'B) vs 模板 ' + result.template.sha256.slice(0, 12) + '…(' + result.template.size + 'B)');
  }
  if (result.script && result.script.appResourcesSha256 && result.host.sha256 && result.script.appResourcesSha256 !== result.host.sha256) {
    problems.push('工程 project-res.json 的 appResourcesSha256 与宿主不一致（需按当前宿主重编资源）');
  }
  result.ok = problems.length === 0;
  if (JSON_OUT) { console.log(JSON.stringify(result, null, 2)); }
  else {
    console.log('=== 资源表一致性守卫 ===');
    console.log('宿主 APK : ' + (result.host.sha256 ? result.host.sha256 + '  (' + result.host.size + ' B)' : '(读取失败)') + '\n           ' + hostPath);
    console.log('打包模板 : ' + (result.template && result.template.sha256 ? result.template.sha256 + '  (' + result.template.size + ' B)' : '(读取失败)') + '\n           ' + (templatePath || ''));
    if (result.script) console.log('工程指纹 : ' + String(result.script.appResourcesSha256 || '(空)') + '  ' + result.script.path);
    console.log('');
    console.log('结论：' + (result.ok ? '一致 ✓' : '发现 ' + problems.length + ' 项问题'));
    problems.forEach(function (p) { console.log('  ✗ ' + p); });
    if (!result.ok) {
      console.log('');
      console.log('修复方向：A) 用当前宿主编译/发布打包模板（模板资源集须与宿主一致）；');
      console.log('          B) PocPackaging 产出 APK 后把 project-res.json 的 appResourcesSha256 重算为产物 arsc sha（改名后）。');
    }
  }
  process.exit(result.ok ? 0 : 1);
})();