#!/usr/bin/env node
// 把主程序 APK 发布到 GitHub Release（只发资产，不推代码）。
// 与 upload-plugin-release.mjs 同一约定：token 只需 repo 权限，用完可撤销。
//
// 用法（PowerShell）：
//   $env:GITHUB_TOKEN='<token>'; node tools/publish-app-release.mjs \
//     --tag dev-1638 --name "FusionIDE dev-1638" --apk .artifacts/updates/AI-js-Pro-Flutter-dev-1638.apk \
//     --assets ".artifacts/updates/SHA256SUMS,.artifacts/updates/update.json,.artifacts/updates/update-gh-proxy.json" \
//     --notes-file output/release-notes-dev-1638.md
//
// 不传 GITHUB_TOKEN 时回退到 Git Credential Manager（git credential fill）。
import { createReadStream, existsSync, readFileSync, statSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { basename } from 'node:path';

const OWNER = 'Jdkshen';
const REPO = 'ai.js-pro';
const API = 'https://api.github.com';

function arg(name, fallback = '') {
  const i = process.argv.indexOf('--' + name);
  return i >= 0 && process.argv[i + 1] ? process.argv[i + 1] : fallback;
}

function token() {
  const env = process.env.GITHUB_TOKEN || process.env.GH_TOKEN || '';
  if (env) return env.trim();
  const out = execFileSync('git', ['credential', 'fill'], {
    input: 'protocol=https\nhost=github.com\n\n',
    encoding: 'utf8',
    env: { ...process.env, GIT_TERMINAL_PROMPT: '0', GCM_INTERACTIVE: 'Never' },
  });
  const line = out.split(/\r?\n/).find((l) => l.startsWith('password='));
  if (!line) throw new Error('拿不到 GitHub 凭据（GITHUB_TOKEN 未设置，credential manager 也没有）');
  return line.slice('password='.length).trim();
}

const TOKEN = token();
const headers = {
  Authorization: 'Bearer ' + TOKEN,
  Accept: 'application/vnd.github+json',
  'User-Agent': 'aijspro-app-release',
};

async function api(url, init = {}) {
  const res = await fetch(url, { ...init, headers: { ...headers, ...(init.headers || {}) } });
  const text = await res.text();
  let json = null;
  try { json = text ? JSON.parse(text) : null; } catch { }
  return { status: res.status, json, text, headers: res.headers };
}

async function uploadAsset(uploadUrl, file) {
  const name = basename(file);
  const size = statSync(file).size;
  const url = uploadUrl.replace('{?name,label}', '') + '?name=' + encodeURIComponent(name);
  const res = await fetch(url, {
    method: 'POST',
    headers: {
      ...headers,
      'Content-Type': 'application/octet-stream',
      'Content-Length': String(size),
    },
    body: createReadStream(file),
    duplex: 'half',
  });
  const text = await res.text();
  if (res.status >= 300) throw new Error('上传 ' + name + ' 失败：' + res.status + ' ' + text.slice(0, 300));
  const json = JSON.parse(text);
  console.log('  上传 OK: ' + json.name + '  ' + json.size + ' B  ' + (json.digest || ''));
  return json;
}

async function main() {
  const tag = arg('tag');
  const name = arg('name', tag);
  const target = arg('target', 'main');
  const notesFile = arg('notes-file');
  const apk = arg('apk');
  if (!tag || !apk || !existsSync(apk)) throw new Error('必须给 --tag 和存在的 --apk');
  const body = notesFile && existsSync(notesFile) ? readFileSync(notesFile, 'utf8') : '';
  const extra = arg('assets').split(',').map((s) => s.trim()).filter(Boolean);
  const files = [apk, ...extra];
  for (const f of files) if (!existsSync(f)) throw new Error('资产不存在：' + f);

  console.log('Release: ' + OWNER + '/' + REPO + '  tag=' + tag + '  target=' + target);
  let rel = await api(API + '/repos/' + OWNER + '/' + REPO + '/releases/tags/' + encodeURIComponent(tag));
  if (rel.status === 404) {
    console.log('创建 Release（不推代码，仅创建 tag 锚点 + 资产）…');
    rel = await api(API + '/repos/' + OWNER + '/' + REPO + '/releases', {
      method: 'POST',
      body: JSON.stringify({ tag_name: tag, target_commitish: target, name, body, draft: false, prerelease: false }),
    });
  }
  if (rel.status >= 300) throw new Error('创建/读取 Release 失败：' + rel.status + ' ' + rel.text.slice(0, 400));
  console.log('Release: ' + rel.json.html_url);

  const existing = new Set((rel.json.assets || []).map((a) => a.name));
  for (const file of files) {
    const nameOnly = basename(file);
    if (existing.has(nameOnly)) { console.log('  已存在，跳过: ' + nameOnly); continue; }
    await uploadAsset(rel.json.upload_url, file);
  }

  const done = await api(API + '/repos/' + OWNER + '/' + REPO + '/releases/tags/' + encodeURIComponent(tag));
  console.log('\n发布完成，资产：');
  for (const a of done.json.assets || []) console.log('  - ' + a.name + '  ' + a.size + ' B  ' + a.browser_download_url);
  console.log('页面：' + done.json.html_url);
}

main().catch((e) => { console.error('发布失败：' + (e && e.message || e)); process.exit(1); });
