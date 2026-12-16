#!/usr/bin/env node
// 校验每个资源包与它实际加载时的资源表。宿主和独立运行时模板是两种 APK。
import { createHash } from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { isDeepStrictEqual, parseArgs } from 'node:util';
import { readZip } from './components/lib/component-format.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const hostPackage = 'com.jdkshen.aijspro';
const templatePackage = 'com.jdkshen.aijspro.inrt';
const templateEntry = 'assets/template.apk';
const packName = 'project-res.apk';
const sidecarName = 'project-res.json';

function requireThat(condition, message) {
  if (!condition) throw new Error(message);
}

function sha256(bytes) {
  return createHash('sha256').update(bytes).digest('hex');
}

function latest(directory, pattern) {
  if (!fs.existsSync(directory)) return undefined;
  return fs.readdirSync(directory)
    .filter(name => pattern.test(name))
    .map(name => path.join(directory, name))
    .sort((a, b) => fs.statSync(b).mtimeMs - fs.statSync(a).mtimeMs)[0];
}

function archive(bytes) {
  const entries = new Map();
  for (const { name, data } of readZip(bytes).entries) {
    requireThat(!entries.has(name), `ZIP 内条目重复：${name}`);
    entries.set(name, data);
  }
  return entries;
}

function entry(entries, name) {
  const data = entries.get(name);
  requireThat(data?.length, `缺少或存在空的 ZIP 条目：${name}`);
  return data;
}

function* chunks(bytes, start, end) {
  for (let offset = start; offset < end;) {
    requireThat(end - offset >= 8, '资源表块头被截断');
    const type = bytes.readUInt16LE(offset);
    const header = bytes.readUInt16LE(offset + 2);
    const size = bytes.readUInt32LE(offset + 4);
    requireThat(header >= 8 && size >= header && size <= end - offset, '资源表块大小无效');
    yield { type, offset, header, size };
    offset += size;
  }
}

function packageName(bytes, offset) {
  const name = bytes.toString('utf16le', offset, offset + 256).split('\0', 1)[0];
  requireThat(/^[A-Za-z_][\w]*(\.[A-Za-z_][\w]*)*$/.test(name), '资源包名无效');
  return name;
}

function resourceTable(entries, expectedId, expectedPackage) {
  const bytes = entry(entries, 'resources.arsc');
  const [table, extra] = chunks(bytes, 0, bytes.length);
  requireThat(table?.type === 2 && table.header >= 12 && !extra, 'resources.arsc 不是单一资源表');
  const children = [...chunks(bytes, table.header, bytes.length)];
  const packages = children.filter(chunk => chunk.type === 0x0200);
  requireThat(children.some(chunk => chunk.type === 1) && bytes.readUInt32LE(8) === 1 && packages.length === 1,
    '资源表必须含全局字符串池和单一资源包');
  const resourcePackage = packages[0];
  requireThat(resourcePackage.header >= 268 && bytes.readUInt32LE(resourcePackage.offset + 8) === expectedId,
    `需要资源包 ID 0x${expectedId.toString(16)}`);
  const nameOffset = resourcePackage.offset + 12;
  const name = packageName(bytes, nameOffset);
  requireThat(!expectedPackage || name === expectedPackage, `资源包名 ${name} 与预期 ${expectedPackage} 不符`);
  const packageChunks = [...chunks(bytes, resourcePackage.offset + resourcePackage.header,
    resourcePackage.offset + resourcePackage.size)];
  requireThat(packageChunks.some(chunk => chunk.type === 0x0201), '资源包缺少资源类型块');
  return { bytes, nameOffset, packageChunks, sha256: sha256(bytes), size: bytes.length, packageName: name };
}

function summary(location, { sha256, size, packageName }) {
  return { path: location, sha256, size, packageName };
}

function projectPack(sidecarBytes, apkBytes, target) {
  const sidecar = JSON.parse(sidecarBytes.toString('utf8'));
  requireThat(typeof sidecar?.appResourcesSha256 === 'string' &&
    sidecar.appResourcesSha256.toLowerCase() === target.sha256,
  'project-res.json 的 appResourcesSha256 与目标资源表不符');
  const resources = resourceTable(archive(apkBytes), 0x7e);
  requireThat(sidecar.resourcePackageName === resources.packageName,
    'project-res.json 的 resourcePackageName 与工程 APK 资源包名不符');
  return { sidecar, resources, apkSha256: sha256(apkBytes) };
}

function projectDirectories(entries, prefix) {
  return new Set([...entries.keys()]
    .filter(name => name.startsWith(prefix) && /\/project-res\.(apk|json)$/.test(name))
    .map(name => name.slice(0, name.lastIndexOf('/') + 1)));
}

function renamedTemplate(template, output) {
  requireThat(template.nameOffset === output.nameOffset && template.bytes.length === output.bytes.length,
    '独立 APK 的资源表布局与所选模板不同');
  const renamed = Buffer.from(template.bytes);
  renamed.fill(0, template.nameOffset, template.nameOffset + 256);
  const name = Buffer.from(output.packageName, 'utf16le');
  requireThat(name.length <= 254, '独立 APK 的资源包名过长');
  name.copy(renamed, template.nameOffset);
  requireThat(renamed.equals(output.bytes), '独立 APK 的资源表不符合仅重命名模板包名的约定');
}

function verifyStaticReferences(resources, originalPackage) {
  const libraryEntrySize = 260;
  for (const chunk of resources.packageChunks.filter(item => item.type === 0x0203)) {
    requireThat(chunk.header >= 12, '工程资源的库引用表头无效');
    const count = resources.bytes.readUInt32LE(chunk.offset + 8);
    requireThat(count <= Math.floor((chunk.size - chunk.header) / libraryEntrySize), '工程资源的库引用表越界');
    for (let index = 0; index < count; index++) {
      const offset = chunk.offset + chunk.header + index * libraryEntrySize;
      requireThat(resources.bytes.readUInt32LE(offset) !== 0x7f &&
        packageName(resources.bytes, offset + 4) !== originalPackage,
      '工程资源动态依赖原模板包名，需要重新链接');
    }
  }
}

function run(options, result) {
  const hostPath = options.host ?? latest(path.join(root, '.artifacts/flutter-release-candidate'),
    /^AI-js-Pro-Flutter-release-candidate-\d+\.apk$/);
  const templatePath = options.template ?? latest(path.join(root, '.artifacts/updates/components'),
    /^apkbuilder-component-.*\.zip$/);
  requireThat(hostPath, '找不到宿主候选 APK，请使用 --host');
  requireThat(templatePath, '找不到打包模板，请使用 --template');
  requireThat(['host', 'template'].includes(options['script-target']), '--script-target 只能是 host 或 template');
  requireThat(!options.output || (options.script && options['script-target'] === 'template'),
    '--output 需要 --script 和 --script-target template');

  const hostEntries = archive(fs.readFileSync(hostPath));
  const host = resourceTable(hostEntries, 0x7f, hostPackage);
  result.host = summary(hostPath, host);
  const templateBytes = fs.readFileSync(templatePath);
  const component = /\.zip$/i.test(templatePath);
  const contents = component ? archive(templateBytes) : null;
  const selected = component ? entry(contents, templateEntry) : templateBytes;
  const lockEntry = 'assets/on-demand/apk-template.json';
  const embeddedBytes = hostEntries.get(templateEntry);
  if (embeddedBytes) {
    requireThat(!hostEntries.has(lockEntry), '宿主同时包含模板和按需索引');
    const embedded = resourceTable(archive(embeddedBytes), 0x7f, templatePackage);
    result.embeddedTemplate = summary(`${hostPath}!${templateEntry}`, embedded);
  } else {
    const lock = JSON.parse(entry(hostEntries, lockEntry));
    requireThat(lock.id === 'apk-template' && lock.resource === templateEntry, '宿主缺少有效的模板组件索引');
    // A newer local inrt build can have different code while the app still
    // downloads a pinned release. Check both layers of that actual artifact.
    const meta = contents?.has('component.json') ? JSON.parse(entry(contents, 'component.json')) : null;
    const pinned = meta?.id === lock.id;
    if (pinned) {
      requireThat(meta.version === lock.version && meta.versionCode === lock.versionCode &&
        lock.sizeBytes === templateBytes.length && lock.sha256 === sha256(templateBytes),
      '下载的模板组件版本、大小或 SHA-256 与宿主索引不匹配');
    }
    const file = pinned ? `${templatePath}!${templateEntry}` : path.join(root, 'apps/app/src/main/assets/template.apk');
    const payload = pinned ? selected : fs.readFileSync(file);
    requireThat(lock.resourceBytes === payload.length && lock.resourceSha256 === sha256(payload),
      '模板组件与宿主索引不匹配，请重新制包');
    result.resourceTemplate = summary(file, resourceTable(archive(payload), 0x7f, templatePackage));
  }

  const template = resourceTable(archive(selected), 0x7f, templatePackage);
  result.template = summary(component ? `${templatePath}!${templateEntry}` : templatePath, template);

  const hostProjects = projectDirectories(hostEntries, 'assets/');
  for (const directory of hostProjects) {
    const pack = projectPack(entry(hostEntries, directory + sidecarName), entry(hostEntries, directory + packName), host);
    result.embeddedProjects.push({ path: directory, sha256: pack.apkSha256 });
  }

  if (options['baseline-host']) {
    const baseline = archive(fs.readFileSync(options['baseline-host']));
    const baselineTable = resourceTable(baseline, 0x7f, hostPackage);
    requireThat(host.bytes.equals(baselineTable.bytes), '宿主资源表与指定的已发布基线不同');
    const templateHash = entries => entries.has(templateEntry) ? sha256(entry(entries, templateEntry))
      : JSON.parse(entry(entries, lockEntry)).resourceSha256;
    requireThat(templateHash(hostEntries) === templateHash(baseline), '宿主模板与指定的已发布基线不同');
    requireThat(isDeepStrictEqual(hostProjects, projectDirectories(baseline, 'assets/')),
      '宿主内置工程资源对与指定的已发布基线不同');
    result.baselineHost = summary(options['baseline-host'], baselineTable);
  }

  if (!options.script) return;
  const target = options['script-target'] === 'template' ? template : host;
  const project = projectPack(fs.readFileSync(options.script),
    fs.readFileSync(path.join(path.dirname(options.script), packName)), target);
  result.script = { path: options.script, target: options['script-target'], appResourcesSha256: target.sha256 };
  if (!options.output) return;
  const outputEntries = archive(fs.readFileSync(options.output));
  const output = resourceTable(outputEntries, 0x7f);
  renamedTemplate(template, output);
  verifyStaticReferences(project.resources, template.packageName);
  const pairs = [...projectDirectories(outputEntries, 'assets/')].map(directory => {
    requireThat(!outputEntries.has(directory + 'project-res.stale.json'), '独立 APK 的工程资源对仍标记为过期');
    return projectPack(entry(outputEntries, directory + sidecarName), entry(outputEntries, directory + packName), output);
  });
  requireThat(pairs.some(pair => pair.apkSha256 === project.apkSha256 && isDeepStrictEqual(pair.sidecar,
    { ...project.sidecar, appResourcesSha256: output.sha256 })), '独立 APK 中未找到正确绑定的原工程资源对');
  result.output = summary(options.output, output);
}

const result = { ok: false, host: null, template: null, script: null, embeddedProjects: [], problems: [] };
let json = process.argv.includes('--json');
try {
  const string = { type: 'string' };
  const { values, tokens } = parseArgs({ tokens: true, options: {
    host: string, template: string, script: string, output: string, 'baseline-host': string,
    'script-target': { ...string, default: 'host' }, json: { type: 'boolean', default: false },
  } });
  const optionNames = tokens.filter(token => token.kind === 'option').map(token => token.name);
  requireThat(new Set(optionNames).size === optionNames.length, '命令选项不能重复');
  json = values.json;
  run(values, result);
  result.ok = true;
} catch (error) {
  result.problems.push(error.message);
}
if (json) console.log(JSON.stringify(result, null, 2));
else {
  for (const role of ['host', 'embeddedTemplate', 'resourceTemplate', 'template', 'baselineHost', 'output']) {
    const table = result[role];
    if (table) console.log(`${role}  ${table.packageName}  ${table.sha256}  ${table.path}`);
  }
  for (const problem of result.problems) console.error(problem);
  if (result.ok) console.log(`资源表和工程资源配对校验通过，宿主内置资源对 ${result.embeddedProjects.length} 组。`);
}
process.exitCode = result.ok ? 0 : 1;
