#!/usr/bin/env node
// 用法：node tools/publish-app-release.mjs --tag dev-1694 --apk <apk> --notes-file <md>
// 加 --prepare-only 只生成两套清单、校验文件和下载说明。
// --from-lan 从当前工作区的更新源选已验收包，只复用 APK 和版本号，不公开本地历史和说明。
// 正式发布默认核对本地 HEAD 与 GitHub main。发布已推送的历史版本时用 --target <commit>。
import { createReadStream, mkdirSync, readFileSync, statSync, writeFileSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { basename, join } from 'node:path';
import { parseArgs } from 'node:util';
import { fileURLToPath } from 'node:url';

const REPO = 'Jdkshen/ai.js-pro';
const API = 'https://api.github.com/repos/' + REPO;
const DOWNLOAD = 'https://github.com/' + REPO + '/releases/download/';
const PROXY = 'https://gh-proxy.com/';

function releaseVersion(options, seed) {
  const { tag } = options;
  const dev = /^dev-(\d+)$/.exec(tag);
  const stable = /^v(.+)\+(\d+)$/.exec(tag);
  const versionCode = Number(options['version-code'] ?? seed.versionCode ?? dev?.[1] ?? stable?.[2]);
  const versionName = options['version-name'] ?? seed.versionName ?? (dev ? tag : stable?.[1]);
  if (!Number.isSafeInteger(versionCode) || versionCode <= 0 || !versionName ||
      (dev && versionCode !== Number(dev[1])) ||
      (stable && (versionCode !== Number(stable[2]) || versionName !== stable[1])) ||
      (seed.versionCode != null && seed.versionCode !== versionCode) ||
      (seed.versionName != null && seed.versionName !== versionName)) {
    throw new Error('版本信息缺失或不一致。请核对标签、--version-code、--version-name 与原清单');
  }
  return { versionCode, versionName };
}

function acceleratedNotes(notes, assets) {
  const title = '## APK 下载';
  const start = '<!-- aijspro-apk-downloads -->';
  const end = '<!-- /aijspro-apk-downloads -->';
  const startAt = notes.indexOf(start);
  if (startAt >= 0) {
    const endAt = notes.indexOf(end, startAt);
    if (endAt < 0) throw new Error('发布说明里的 APK 下载区块不完整');
    notes = notes.slice(0, startAt) + notes.slice(endAt + end.length);
  }
  const links = assets.map(asset =>
    '- `' + asset.name + '` · [加速下载](' + PROXY + asset.url + ') · [GitHub 直连](' + asset.url + ')');
  return [
    notes.trim(), '',
    start, title, '', ...links, '',
    'App 默认检查 GitHub 加速源。代理不可用时会尝试 GitHub 直连。', end, '',
  ].join('\n').trimStart();
}

async function releaseFile(path) {
  const name = basename(path);
  const size = statSync(path).size;
  const digest = createHash('sha256');
  for await (const chunk of createReadStream(path)) digest.update(chunk);
  return { path, name, size, digest: digest.digest('hex') };
}

function localRelease(options) {
  if (options.apk || options.manifest || options.assets) {
    throw new Error('--from-lan 不能与 --apk、--manifest 或 --assets 混用');
  }
  const dir = join('.artifacts', 'updates');
  const feed = JSON.parse(readFileSync(join(dir, 'update.json'), 'utf8').replace(/^\uFEFF/, ''));
  const name = 'AI-js-Pro-Flutter-' + options.tag + '.apk';
  if (!/^dev-\d+$/.test(options.tag) || feed.versionName !== options.tag ||
      feed.versionCode !== Number(options.tag.slice(4)) || feed.apkUrl !== './' + name) {
    throw new Error('局域网更新包与指定标签不一致');
  }
  const asset = feed.assets?.find(item => item.name === name);
  if (!asset || asset.url !== feed.apkUrl || asset.sha256 !== feed.apkSha256 || asset.size !== feed.apkSize) {
    throw new Error('局域网 APK 清单信息不一致');
  }
  return { path: join(dir, name), sha256: asset.sha256, size: asset.size,
    versionCode: feed.versionCode, versionName: feed.versionName };
}

async function prepare(options) {
  const { tag } = options;
  const local = options['from-lan'] ? localRelease(options) : null;
  const apk = local ? [local.path] : options.apk ?? [];
  if (!tag || apk.length === 0 || !/^[A-Za-z0-9][A-Za-z0-9._+-]*$/.test(tag)) {
    throw new Error('需要有效的 --tag 和至少一个 --apk');
  }
  const extra = (options.assets ?? '').split(',').map(path => path.trim()).filter(Boolean);
  const metadataNames = new Set(['SHA256SUMS', 'update.json', 'update-gh-proxy.json', 'release-notes.md']);
  const sourceManifest = options.manifest ?? extra.find(path => basename(path) === 'update.json');
  const seed = sourceManifest ? JSON.parse(readFileSync(sourceManifest, 'utf8').replace(/^\uFEFF/, '')) : {};
  const notes = options['notes-file']
    ? readFileSync(options['notes-file'], 'utf8').replace(/^\uFEFF/, '')
    : seed.releaseNotes ?? '';
  const { versionCode, versionName } = releaseVersion(options, local ?? seed);

  const allPaths = [...apk, ...extra.filter(path => !metadataNames.has(basename(path)))];
  const inputNames = allPaths.map(path => basename(path));
  if (new Set(inputNames).size !== inputNames.length ||
      inputNames.some(name => !/^[A-Za-z0-9][A-Za-z0-9._+-]*$/.test(name)) ||
      apk.some(path => !/\.apk$/i.test(path))) {
    throw new Error('APK 与附件应使用不重复的文件名，仅含字母、数字、点、下划线、加号或连字符');
  }

  const files = await Promise.all(allPaths.map(releaseFile));
  if (local && (local.sha256 !== 'sha256:' + files[0].digest || local.size !== files[0].size)) {
    throw new Error('局域网 APK 的大小或 SHA-256 与已发布清单不一致');
  }
  const assets = files.slice(0, apk.length).map(file => ({
    name: file.name,
    url: DOWNLOAD + encodeURIComponent(tag) + '/' + encodeURIComponent(file.name),
    abi: /(?:^|-)(arm64-v8a|armeabi-v7a|x86_64|x86)(?:-|\.)/.exec(file.name)?.[1] ?? '',
    sha256: 'sha256:' + file.digest,
    size: file.size,
  }));
  const primary = assets[0];
  // Only supply the manifest-wide fallback when there is one unrestricted APK.
  const fallback = assets.length === 1 && !primary.abi
    ? { apkUrl: primary.url, apkSha256: primary.sha256, apkSize: primary.size } : {};
  const direct = {
    versionCode, versionName, releaseNotes: notes.trim(),
    ...fallback,
    deprecated: seed.deprecated ?? 0, assets,
    oldVersions: seed.oldVersions ?? [],
  };
  const accelerated = {
    ...direct,
    ...(direct.apkUrl ? { apkUrl: PROXY + direct.apkUrl } : {}),
    assets: assets.map(asset => ({ ...asset, url: PROXY + asset.url })),
  };
  const out = options['out-dir'] ?? join('.artifacts', 'github-release', tag);
  mkdirSync(out, { recursive: true });
  const body = acceleratedNotes(notes, assets);
  const metadata = [
    ['update.json', JSON.stringify(direct, null, 2) + '\n'],
    ['update-gh-proxy.json', JSON.stringify(accelerated, null, 2) + '\n'],
    ['SHA256SUMS', files.map(({ name, digest }) => digest + '  ' + name).join('\n') + '\n'],
  ];
  const generated = metadata.map(([name, contents]) => {
    const path = join(out, name);
    writeFileSync(path, contents);
    return { name, path, size: Buffer.byteLength(contents),
      digest: createHash('sha256').update(contents).digest('hex') };
  });
  writeFileSync(join(out, 'release-notes.md'), body);
  console.log('已生成 GitHub 直连和加速更新清单：' + out);
  return { files: [...files, ...generated], body, apk, versionCode };
}

function token() {
  const env = process.env.GITHUB_TOKEN?.trim() || process.env.GH_TOKEN?.trim();
  if (env) return env;
  const credential = execFileSync('git', ['credential', 'fill'], {
    input: 'protocol=https\nhost=github.com\n\n',
    encoding: 'utf8',
    env: { ...process.env, GIT_TERMINAL_PROMPT: '0', GCM_INTERACTIVE: 'Never' },
    stdio: ['pipe', 'pipe', 'ignore'],
  }).split(/\r?\n/).find(line => line.startsWith('password='))?.slice(9);
  if (!credential) throw new Error('缺少 GitHub 发布凭据');
  return credential;
}

function verifyAsset(asset, file) {
  if (asset?.state !== 'uploaded' || asset.size !== file.size || asset.digest !== 'sha256:' + file.digest) {
    throw new Error('GitHub 附件校验失败：' + file.name);
  }
}

async function publish(options, prepared) {
  const { tag, name = 'AI.js Pro ' + tag } = options;
  const headers = {
    Authorization: 'Bearer ' + token(),
    Accept: 'application/vnd.github+json',
    'User-Agent': 'aijspro-app-release',
    'X-GitHub-Api-Version': '2022-11-28',
  };
  async function request(url, init, missing = false) {
    const response = await fetch(url, { ...init, headers: { ...headers, ...init?.headers } });
    const data = await response.json();
    if (missing && response.status === 404) return null;
    if (!response.ok) throw new Error(`GitHub HTTP ${response.status}：${data.message ?? url}`);
    return data;
  }
  function json(method, data) {
    return { method, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(data) };
  }
  async function commit(ref) {
    const data = await request(API + '/commits/' + encodeURIComponent(ref) + '?per_page=1');
    if (!/^[0-9a-f]{40}$/.test(data.sha)) throw new Error('GitHub 未返回有效提交：' + ref);
    return data.sha;
  }
  const ref = options.target ?? 'main';
  const explicitSha = /^[0-9a-f]{7,40}$/i.test(ref);
  const expected = explicitSha ? ref.toLowerCase() : execFileSync(
    'git', ['rev-parse', '--verify', 'HEAD^{commit}'],
    { cwd: new URL('../', import.meta.url), encoding: 'utf8' },
  ).trim();
  const target = await commit(ref);
  if (!target.startsWith(expected)) {
    throw new Error(`GitHub ${ref} 指向 ${target}，与预期提交 ${expected} 不一致。请核对源码和推送状态`);
  }
  console.log(`发布源码 https://github.com/${REPO}/commit/${target}`);

  // GitHub ignores target_commitish when a tag already exists. Check before uploading
  // and again before publishing a draft, including retries after an interrupted upload.
  async function verifyTarget(release) {
    if (release && release.tag_name !== tag) throw new Error('发布标签已变更：' + release.tag_name);
    const tagRef = await request(API + '/git/ref/tags/' + encodeURIComponent(tag), {}, true);
    if (tagRef) {
      const sha = tagRef.object.type === 'tag' ? await commit('tags/' + tag) : tagRef.object.sha;
      if (sha !== target) throw new Error(`已有标签 ${tag} 指向 ${sha}，与发布提交 ${target} 不一致`);
    } else if (release) {
      if (!release.draft || !release.target_commitish) throw new Error('无法核对已有发布的源码：' + tag);
      const draftRef = release.target_commitish;
      if (draftRef !== target && await commit(draftRef) !== target) {
        throw new Error('已有草稿的源码提交不一致：' + draftRef);
      }
    }
  }
  const releaseByTag = API + '/releases/tags/' + encodeURIComponent(tag);
  let release = await request(releaseByTag, {}, true);
  if (!release) {
    const recent = await request(API + '/releases?per_page=100');
    release = recent.find(item => item.tag_name === tag);
  }
  await verifyTarget(release);
  if (!release) {
    release = await request(API + '/releases', json('POST', {
      tag_name: tag, target_commitish: target, name, body: prepared.body,
      draft: true, prerelease: false,
    }));
  }

  const upload = new URL(release.upload_url.replace('{?name,label}', ''));
  if (upload.protocol !== 'https:' || upload.hostname !== 'uploads.github.com') {
    throw new Error('GitHub 附件上传地址无效');
  }
  for (const file of prepared.files) {
    const existing = release.assets.find(asset => asset.name === file.name);
    if (existing) {
      verifyAsset(existing, file);
      continue;
    }
    upload.searchParams.set('name', file.name);
    const asset = await request(upload.href, {
      method: 'POST',
      headers: { 'Content-Type': 'application/octet-stream', 'Content-Length': String(file.size) },
      body: createReadStream(file.path),
      duplex: 'half',
    });
    verifyAsset(asset, file);
    console.log('已上传并核验 ' + file.name);
  }
  const releaseUrl = API + '/releases/' + release.id;
  release = await request(releaseUrl);
  for (const file of prepared.files) verifyAsset(release.assets.find(asset => asset.name === file.name), file);
  await verifyTarget(release);
  if (release.draft) {
    release = await request(releaseUrl, json('PATCH', {
      target_commitish: target, draft: false, prerelease: false, make_latest: 'true', body: prepared.body,
    }));
  }
  console.log(release.html_url);
}

async function main() {
  const { values } = parseArgs({ options: {
    tag: { type: 'string' },
    name: { type: 'string' },
    target: { type: 'string' },
    apk: { type: 'string', multiple: true },
    assets: { type: 'string' },
    manifest: { type: 'string' },
    'version-code': { type: 'string' },
    'version-name': { type: 'string' },
    'notes-file': { type: 'string' },
    'out-dir': { type: 'string' },
    'from-lan': { type: 'boolean' },
    'prepare-only': { type: 'boolean' },
  } });
  const prepared = await prepare(values);
  if (!values['prepare-only']) {
    // Check each host APK, excluding plugin attachments. Offline preparation stays offline.
    execFileSync(process.platform === 'win32' ? 'python' : 'python3', [
      fileURLToPath(new URL('./components/check_release.py', import.meta.url)),
      '--source', 'github', '--code', String(prepared.versionCode),
      ...prepared.apk.flatMap(path => ['--apk', path]),
    ], { stdio: 'inherit' });
    await publish(values, prepared);
  }
}

main().catch(error => { console.error('发布失败：' + error.message); process.exitCode = 1; });
