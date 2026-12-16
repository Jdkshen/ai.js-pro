import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';
import { buildZip } from './components/lib/component-format.mjs';

const checker = fileURLToPath(new URL('./check-resource-table-parity.mjs', import.meta.url));
const hostName = 'com.jdkshen.aijspro';
const templateName = 'com.jdkshen.aijspro.inrt';
const projectName = 'com.example.probe.feature';
const resourcePath = 'assets/project/build/';

function chunk(type, header, suffix = Buffer.alloc(0)) {
  const bytes = Buffer.alloc(header + suffix.length);
  bytes.writeUInt16LE(type);
  bytes.writeUInt16LE(header, 2);
  bytes.writeUInt32LE(bytes.length, 4);
  suffix.copy(bytes, header);
  return bytes;
}

function table(name, id, seed) {
  const types = chunk(0x0201, 12);
  types.writeUInt32LE(seed, 8);
  const resourcePackage = chunk(0x0200, 288, types);
  resourcePackage.writeUInt32LE(id, 8);
  resourcePackage.write(name, 12, 'utf16le');
  const resources = chunk(2, 12, Buffer.concat([chunk(1, 28), resourcePackage]));
  resources.writeUInt32LE(1, 8);
  return resources;
}

function apk(resourceTable, extras = {}) {
  return buildZip(Object.entries({ 'resources.arsc': resourceTable, ...extras })
    .map(([name, data]) => ({ name, data }))).buffer;
}

function metadata(resourceTable) {
  return JSON.stringify({ resourcePackageName: projectName,
    appResourcesSha256: createHash('sha256').update(resourceTable).digest('hex') });
}

function fixture(context) {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'aijs-resource-check-'));
  context.after(() => {
    for (const name of fs.readdirSync(directory)) fs.unlinkSync(path.join(directory, name));
    fs.rmdirSync(directory);
  });
  const write = (name, bytes) => {
    const file = path.join(directory, name);
    fs.writeFileSync(file, bytes);
    return file;
  };
  const template = table(templateName, 0x7f, 2);
  const templateApk = apk(template);
  const project = apk(table(projectName, 0x7e, 3));
  const host = table(hostName, 0x7f, 1);
  const hostWith = (extras = {}, selected = host) => apk(selected, {
    'assets/template.apk': templateApk,
    ...extras,
  });
  const hostPath = write('host.apk', hostWith({
    [`${resourcePath}project-res.apk`]: project,
    [`${resourcePath}project-res.json`]: metadata(host),
  }));
  const templatePath = write('template.apk', templateApk);
  const run = (args = [], selectedHost = hostPath, selectedTemplate = templatePath) => {
    const execution = spawnSync(process.execPath, [checker, '--host', selectedHost, '--template', selectedTemplate, '--json', ...args],
      { encoding: 'utf8' });
    assert.equal(execution.error, undefined);
    return { status: execution.status, ...JSON.parse(execution.stdout) };
  };
  return { write, run, host, hostPath, hostWith, template, project };
}

test('independent host and template tables pass with their own role and a valid host resource pair', context => {
  const { run } = fixture(context);
  const result = run();
  assert.equal(result.status, 0, result.problems.join('\n'));
  assert.equal(result.embeddedProjects.length, 1);
  assert.notEqual(result.host.sha256, result.template.sha256);
});

test('on-demand templates verify the exact downloaded component and its nested APK', context => {
  const { write, run, host, template } = fixture(context);
  const payload = apk(template);
  const meta = { id: 'apk-template', version: '1.0.0', versionCode: 1 };
  const component = buildZip([
    { name: 'component.json', data: JSON.stringify(meta) },
    { name: 'assets/template.apk', data: payload },
  ]).buffer;
  const zip = write('component.zip', component);
  const digest = bytes => createHash('sha256').update(bytes).digest('hex');
  const check = overrides => run([], write('host.apk', apk(host, {
    'assets/on-demand/apk-template.json': JSON.stringify({
      ...meta, resource: 'assets/template.apk', sizeBytes: component.length, sha256: digest(component),
      resourceBytes: payload.length, resourceSha256: digest(payload), ...overrides,
    }),
  })), zip);
  const result = check({});
  assert.equal(result.status, 0, result.problems.join('\n'));
  assert.equal(result.resourceTemplate.sha256, result.template.sha256);
  for (const bad of [{ versionCode: 2 }, { sha256: digest(payload) }, { resourceSha256: digest(component) }]) {
    assert.notEqual(check(bad).status, 0);
  }
});

test('wrong APK role, unpaired assets, stale digests and a changed host baseline are rejected', context => {
  const { write, run, hostPath, project, template, hostWith } = fixture(context);
  assert.match(run([], hostPath, hostPath).problems[0], /资源包名/);
  const orphan = write('orphan.apk', hostWith({ [`${resourcePath}project-res.apk`]: project }));
  assert.match(run([], orphan).problems[0], /project-res\.json/);
  const stale = write('stale.apk', hostWith({
    [`${resourcePath}project-res.apk`]: project,
    [`${resourcePath}project-res.json`]: metadata(template),
  }));
  assert.match(run([], stale).problems[0], /appResourcesSha256/);
  const different = write('baseline.apk', hostWith({}, table(hostName, 0x7f, 8)));
  assert.match(run(['--baseline-host', different]).problems[0], /宿主资源表.*基线/);
  const lost = write('lost.apk', hostWith());
  assert.match(run(['--baseline-host', hostPath], lost).problems[0], /工程资源对.*基线/);
  assert.notEqual(run(['--script', path.join(path.dirname(hostPath), 'missing.json')]).status, 0);
});

test('standalone verification requires a rename-only table and the exact rebound resource pair', context => {
  const { write, run, template, project } = fixture(context);
  write('project-res.apk', project);
  const sidecar = write('project-res.json', metadata(template));
  const args = ['--script', sidecar, '--script-target', 'template'];
  const outputTable = table('com.example.probe', 0x7f, 2);
  const extras = {
    [`${resourcePath}project-res.apk`]: project,
    [`${resourcePath}project-res.json`]: metadata(outputTable),
  };
  const matching = run([...args, '--output', write('standalone.apk', apk(outputTable, extras))]);
  assert.equal(matching.status, 0, matching.problems.join('\n'));
  const changed = write('changed.apk', apk(table('com.example.probe', 0x7f, 7), extras));
  assert.match(run([...args, '--output', changed]).problems[0], /仅重命名/);
  const missing = write('missing.apk', apk(outputTable));
  assert.match(run([...args, '--output', missing]).problems[0], /工程资源对/);
  const stale = write('output-stale.apk', apk(outputTable, {
    ...extras, [`${resourcePath}project-res.json`]: metadata(template),
  }));
  assert.match(run([...args, '--output', stale]).problems[0], /appResourcesSha256/);
});
