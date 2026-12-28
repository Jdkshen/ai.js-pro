#!/usr/bin/env node
// 检查「组件状态一致性」（architecture-overview.md §3 建议 1 的落地）。
//
// 覆盖三层对账（不需要设备即可跑前两层）：
//   A. 目录 ↔ 磁盘：components.json 每条 → updates/components/ 下的 zip 存在、sizeBytes/sha256 实测一致；
//   B. 包内自证：zip 里的 component.json 的 id/version/versionCode/minAppVersion 与目录条目一致；
//   C. 孤儿/缺失：不在册的 zip（历史版本）与目录里缺失的文件分别列出（缺失=错误，孤儿=提示）。
// --device <serial> 追加 D：设备 file_component_list 的已装版本 vs 目录最新版（需 MCP 在线）。
//
// 用法：
//   node tools/check-component-consistency.mjs
//   node tools/check-component-consistency.mjs --json
//   node tools/check-component-consistency.mjs --write-tool-index   校验工具包后更新局域网汇总目录
//   node tools/check-component-consistency.mjs --device cccc62c7
//   node tools/check-component-consistency.mjs --root <仓库/夹具根> --catalog <components.json>
//   （--root 默认=脚本上级仓库；--catalog 默认=<root>/.artifacts/updates/components/components.json；
//    zip 内的 component.json 用纯 Node 读取，不依赖 PowerShell，干净克隆/Linux 也能跑。）
// 退出码：0 = 一致；1 = 发现不一致。
import fs from 'node:fs';
import path from 'node:path';
import process from 'node:process';
import crypto from 'node:crypto';
import zlib from 'node:zlib';
import { fileURLToPath } from 'node:url';

const args = process.argv.slice(2);
const JSON_OUT = args.includes('--json');
const deviceIdx = args.indexOf('--device');
const DEVICE = deviceIdx >= 0 ? args[deviceIdx + 1] : null;

function optionValue(name) {
  const index = args.indexOf(name);
  if (index < 0) return null;
  const value = args[index + 1];
  if (!value || value.startsWith('--')) { console.error(name + ' 需要一个路径参数'); process.exit(2); }
  return value;
}
const rootArg = optionValue('--root');
const catalogArg = optionValue('--catalog');
const ROOT = path.resolve(rootArg || path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..'));
const CATALOG = catalogArg ? path.resolve(catalogArg)
    : path.join(ROOT, '.artifacts', 'updates', 'components', 'components.json');
const COMP_DIR = path.dirname(CATALOG);
const UPDATES = path.dirname(COMP_DIR);
const problems = [];
const notes = [];

function sha256(file) {
  const h = crypto.createHash('sha256');
  const fd = fs.openSync(file, 'r');
  try {
    const buffer = Buffer.allocUnsafe(1024 * 1024);
    let count;
    while ((count = fs.readSync(fd, buffer, 0, buffer.length, null)) > 0) h.update(buffer.subarray(0, count));
  } finally { fs.closeSync(fd); }
  return h.digest('hex');
}
// ---------------------------------------------------------------------------
// 纯 Node ZIP 读取（只需根目录 component.json；不依赖 PowerShell/额外 npm 依赖）。
// 路径：EOCD → central directory（取 compressed size/method/local offset）→
// local file header → data。支持 store(0) 与 deflate(8)；组件包不触发 ZIP64。
// ---------------------------------------------------------------------------
const ZIP_EOCD_SIGNATURE = 0x06054b50;
const ZIP_CENTRAL_SIGNATURE = 0x02014b50;
const ZIP_LOCAL_SIGNATURE = 0x04034b50;
const MAX_COMPONENT_JSON_BYTES = 4 * 1024 * 1024;

function readZipEntryBytes(zipPath, entryName) {
  const data = fs.readFileSync(zipPath);
  if (data.length < 22) throw new Error('ZIP 太小，缺少 EOCD');
  let eocd = -1;
  const floor = Math.max(0, data.length - 22 - 0xffff);
  for (let i = data.length - 22; i >= floor; i--) {
    if (data.readUInt32LE(i) === ZIP_EOCD_SIGNATURE) { eocd = i; break; }
  }
  if (eocd < 0) throw new Error('找不到 ZIP 的 EOCD');
  const count = data.readUInt16LE(eocd + 10);
  const cdSize = data.readUInt32LE(eocd + 12);
  const cdOffset = data.readUInt32LE(eocd + 16);
  if (count === 0xffff || cdSize === 0xffffffff || cdOffset === 0xffffffff) throw new Error('不支持 ZIP64');
  let p = cdOffset;
  const cdEnd = cdOffset + cdSize;
  if (cdEnd > data.length) throw new Error('ZIP 中央目录越界');
  for (let i = 0; i < count; i++) {
    if (p + 46 > cdEnd || data.readUInt32LE(p) !== ZIP_CENTRAL_SIGNATURE) throw new Error('ZIP 中央目录损坏');
    const flags = data.readUInt16LE(p + 8);
    const method = data.readUInt16LE(p + 10);
    const compressedSize = data.readUInt32LE(p + 20);
    const uncompressedSize = data.readUInt32LE(p + 24);
    const nameLen = data.readUInt16LE(p + 28);
    const extraLen = data.readUInt16LE(p + 30);
    const commentLen = data.readUInt16LE(p + 32);
    const localOffset = data.readUInt32LE(p + 42);
    const name = data.subarray(p + 46, p + 46 + nameLen).toString('utf8');
    p += 46 + nameLen + extraLen + commentLen;
    if (name !== entryName) continue;
    if (flags & 1) throw new Error('ZIP 条目已加密');
    if (uncompressedSize > MAX_COMPONENT_JSON_BYTES) throw new Error('component.json 过大');
    if (localOffset + 30 > data.length || data.readUInt32LE(localOffset) !== ZIP_LOCAL_SIGNATURE) {
      throw new Error('ZIP local header 损坏');
    }
    const localNameLen = data.readUInt16LE(localOffset + 26);
    const localExtraLen = data.readUInt16LE(localOffset + 28);
    const start = localOffset + 30 + localNameLen + localExtraLen;
    if (start + compressedSize > data.length) throw new Error('ZIP 条目数据越界');
    const raw = data.subarray(start, start + compressedSize);
    let bytes;
    if (method === 0) bytes = raw;
    else if (method === 8) bytes = zlib.inflateRawSync(raw);
    else throw new Error('不支持的 ZIP 压缩方式 ' + method);
    if (bytes.length !== uncompressedSize) throw new Error('ZIP 条目解压大小不符');
    return bytes;
  }
  return null;
}

function readZipComponentJson(zipPath) {
  try {
    const bytes = readZipEntryBytes(zipPath, 'component.json');
    if (!bytes) return null;
    const text = bytes.toString('utf8').replace(/^\uFEFF/, '').trim();
    if (!text) return null;
    return JSON.parse(text);
  } catch (error) {
    return null;
  }
}

const report = { catalog: null, rows: [], orphans: [], device: null };
if (!fs.existsSync(CATALOG)) {
  problems.push({ layer: 'catalog', detail: '缺少 ' + path.relative(ROOT, CATALOG) });
} else {
  const cat = JSON.parse(fs.readFileSync(CATALOG, 'utf8').replace(/^\uFEFF/, ''));
  report.catalog = { generatedAt: cat.generatedAt, count: (cat.components || []).length };
  const listed = new Set();
  const releases = new Set();
  for (const c of cat.components || []) {
    const name = decodeURIComponent(String(c.url || '').split('/').pop());
    listed.add(name);
    const file = path.join(COMP_DIR, name);
    const row = { id: c.id, version: c.version, versionCode: c.versionCode, file: name, ok: true, issues: [] };
    const key = JSON.stringify([c.id, c.versionCode, c.abi || '']);
    if (releases.has(key)) {
      row.ok = false;
      row.issues.push('同一组件、版本号和 ABI 重复登记');
    }
    releases.add(key);
    if (!fs.existsSync(file)) {
      row.ok = false; row.issues.push('目录里的文件不存在');
    } else {
      const size = fs.statSync(file).size;
      if (size !== c.sizeBytes) { row.ok = false; row.issues.push('大小不符：目录 ' + c.sizeBytes + ' vs 实测 ' + size); }
      const sha = sha256(file);
      const want = String(c.sha256 || '').replace(/^sha256:/, '');
      if (sha !== want) { row.ok = false; row.issues.push('sha256 不符：目录 ' + want.slice(0, 16) + '… vs 实测 ' + sha.slice(0, 16) + '…'); }
      const inner = readZipComponentJson(file);
      if (!inner) { row.ok = false; row.issues.push('zip 里读不到 component.json'); }
      else {
        if (inner.id !== c.id) { row.ok = false; row.issues.push('包内 id=' + inner.id + ' ≠ 目录 id=' + c.id); }
        if (inner.version !== c.version) { row.ok = false; row.issues.push('包内 version=' + inner.version + ' ≠ 目录 ' + c.version); }
        if (Number(inner.versionCode) !== Number(c.versionCode)) { row.ok = false; row.issues.push('包内 versionCode=' + inner.versionCode + ' ≠ 目录 ' + c.versionCode); }
        if (inner.minAppVersion != null && c.minAppVersion != null && Number(inner.minAppVersion) !== Number(c.minAppVersion)) {
          row.ok = false; row.issues.push('包内 minAppVersion=' + inner.minAppVersion + ' ≠ 目录 ' + c.minAppVersion);
        }
      }
    }
    if (!row.ok) problems.push({ layer: 'catalog-vs-disk', id: row.id, version: row.version, detail: row.issues.join('；') });
    report.rows.push(row);
  }
  // 工具链是独立的下载协议。v1 是客户端发现入口，具体版本和文件名以清单为准。
  const tools = [];
  const required = new Set(['android-jdk', 'android-sdk', 'android-gradle', 'apk-resources', 'cpp',
      'jadx', 'apktool', 'frida', 'frida-gadget', 'radare2', 'r2ghidra', 'unicorn', 'yara']);
  const digestCache = new Map();
  for (const dir of [COMP_DIR, path.join(UPDATES, 'toolchains')]) {
    if (!fs.existsSync(dir)) continue;
    for (const file of fs.readdirSync(dir).filter(f => /-arm64-v1\.json$/.test(f)).sort()) {
      const id = file.replace(/-arm64-v1\.json$/, '');
      try {
        const m = JSON.parse(fs.readFileSync(path.join(dir, file), 'utf8').replace(/^\uFEFF/, ''));
        if (m.id !== id || !m.version || m.abi !== 'arm64-v8a') throw Error('工具名称、版本或 ABI 不匹配');
        function verify(name, info) {
          if (!/^[\w.-]+\.zip$/.test(name)) throw Error('无效工具包文件名 ' + name);
          const target = path.join(dir, name);
          if (dir === COMP_DIR) listed.add(name);
          if (fs.statSync(target).size !== info.size) throw Error(name + ' 大小不符');
          if (!digestCache.has(target)) digestCache.set(target, sha256(target));
          if (digestCache.get(target) !== info.sha256) throw Error(name + ' SHA-256 不符');
        }
        const name = String(m.url).replace(/^\.\//, '');
        verify(name, m);
        if (m.correspondingSource) verify(m.correspondingSource.name, m.correspondingSource);
        const base = dir === COMP_DIR ? './' : '../toolchains/';
        tools.push({id, version:m.version, size:m.size, sha256:m.sha256, abi:m.abi, minSdk:m.minSdk,
          manifestUrl:base + file, url:base + name});
        required.delete(id);
      } catch (e) { problems.push({layer:'tool-manifest', id, detail:e.message}); }
    }
  }
  const index = path.join(COMP_DIR, 'toolkit-components.json');
  const writeIndex = args.includes('--write-tool-index');
  if (tools.length || writeIndex || fs.existsSync(index)) {
    for (const id of required) problems.push({layer:'tool-manifest',id,detail:'缺少有效工具清单'});
    report.tools = tools;
    const payload = {schemaVersion: 1, components:tools};
    if (writeIndex && !problems.length) {
      const tmp = index + '.' + crypto.randomUUID() + '.tmp';
      fs.writeFileSync(tmp, JSON.stringify(payload, null, 2) + '\n', {flag:'wx'});
      fs.renameSync(tmp, index);
    }
    if (fs.existsSync(index) && JSON.stringify(JSON.parse(fs.readFileSync(index, 'utf8'))) !== JSON.stringify(payload)) {
      problems.push({layer:'tool-index', detail:'汇总清单已过期，核对后执行 --write-tool-index'});
    }
  }
  // 孤儿 zip
  if (fs.existsSync(COMP_DIR)) {
    for (const f of fs.readdirSync(COMP_DIR)) {
      if (!f.endsWith('.zip')) continue;
      if (!listed.has(f)) report.orphans.push(f);
    }
  }
}

// D) 设备：已装版本 vs 目录最新
async function deviceCheck() {
  const http = await import('node:http');
  function rpc(payload) {
    return new Promise((resolve, reject) => {
      const body = Buffer.from(JSON.stringify(payload), 'utf8');
      const req = http.request({ host: '127.0.0.1', port: 18768, path: '/mcp', method: 'POST',
        headers: { 'content-type': 'application/json; charset=utf-8', accept: 'application/json, text/event-stream', 'content-length': body.length } },
        res => { let b = ''; res.on('data', c => { b += c; }); res.on('end', () => resolve(b)); });
      req.on('error', reject); req.write(body); req.end();
    });
  }
  const raw = await rpc({ jsonrpc: '2.0', id: 1, method: 'tools/call', params: { name: 'file_component_list', arguments: {} } });
  const j = JSON.parse(raw);
  const text = j.result && j.result.content && j.result.content[0] && j.result.content[0].text;
  let data = null;
  try { const outer = JSON.parse(text); data = outer.data || outer; } catch (e) { data = null; }
  const items = (data && data.items) || [];
  const out = [];
  const latest = {};
  for (const c of (report.rows || [])) {
    const cur = latest[c.id];
    if (!cur || Number(c.versionCode) > Number(cur.versionCode)) latest[c.id] = c;
  }
  for (const it of items) {
    const cat = latest[it.id];
    const row = { id: it.id, activeVersion: it.activeVersion, versions: it.versions || [], catalogLatest: cat ? cat.version : null, ok: true, issues: [] };
    if (!cat) { row.ok = true; row.notes = ['目录未收录（可能是内置/历史组件，不视为失败）']; }
    else if (String(it.activeVersion) !== String(cat.version)) {
      // 目录最新可能带更高 minAppVersion（兼容旧宿主）或用户暂缓升级；MCP file_component_download{id}
      // 实测保持已装版本，升级走组件页/带版本入口 ⇒ 落后只算 warning，不阻断 exit 0。
      row.warning = '已装 ' + it.activeVersion + ' < 目录最新 ' + cat.version;
    }
    if (!row.ok) problems.push({ layer: 'device-vs-catalog', id: row.id, detail: row.issues.join('；') });
    out.push(row);
  }
  return { items: out };
}

if (DEVICE) {
  try { report.device = await deviceCheck(); }
  catch (e) { report.device = { error: String(e).slice(0, 200) }; problems.push({ layer: 'device', detail: '设备检查失败：' + report.device.error }); }
}

// --json 与文本模式同源：problems 是 failures 唯一数据源（此前只在文本分支打印，JSON 调用方读不到）。
report.problems = problems;
if (JSON_OUT) console.log(JSON.stringify(report, null, 2));
else {
  console.log('=== 组件状态一致性 ===');
  console.log('目录：' + (report.catalog ? report.catalog.count + ' 条（generatedAt ' + report.catalog.generatedAt + '）' : '缺失'));
  for (const r of report.rows) console.log('  ' + (r.ok ? '✓' : '✗') + ' ' + r.id + '@' + r.version + '/vc' + r.versionCode + '  ' + r.file + (r.ok ? '' : '  → ' + r.issues.join('；')));
  if (report.tools) console.log('  工具清单与下载包校验通过 ' + report.tools.length + ' 项');
  if (report.orphans.length) console.log('  孤儿 zip（不在册，历史版本）：' + report.orphans.join(', '));
  if (report.device) {
    if (report.device.error) console.log('设备：' + report.device.error);
    else for (const d of report.device.items) console.log('  设备 ' + (d.ok ? '✓' : '✗') + ' ' + d.id + '  active=' + d.activeVersion + '  目录最新=' + d.catalogLatest + (d.ok ? ((d.warning ? '  ⚠ ' + d.warning : '') + (d.notes ? '  （' + d.notes.join('；') + '）' : '')) : '  → ' + d.issues.join('；')));
  }
  const warns = (report.device && report.device.items ? report.device.items.filter(function (d) { return d.warning; }).length : 0);
  console.log('\n结论：' + (problems.length ? '发现 ' + problems.length + ' 项不一致' : '一致') + (warns ? '（另有 ' + warns + ' 项 warning：设备暂未升级到目录最新）' : ''));
  problems.forEach(p => console.log('  ✗ [' + p.layer + '] ' + (p.id || '') + ' ' + (p.version || '') + ' — ' + p.detail));
}
process.exit(problems.length ? 1 : 0);
