import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { fileURLToPath, pathToFileURL } from 'node:url';

const script = fileURLToPath(new URL('./publish-app-release.mjs', import.meta.url));
const head = 'a'.repeat(40);
const older = 'b'.repeat(40);

// Run the actual CLI in an isolated process. No credentials, Git changes or network calls.
function run(t, scenario, ...args) {
  const cwd = mkdtempSync(join(tmpdir(), 'aijs-publish-'));
  t.after(() => rmSync(cwd, { recursive: true, force: true }));
  writeFileSync(join(cwd, 'app.apk'), 'fixture');
  writeFileSync(join(cwd, 'apkbuilder-plugin.apk'), 'fixture plugin');
  if (scenario.lan) {
    const dir = join(cwd, '.artifacts', 'updates');
    mkdirSync(dir, { recursive: true });
    const name = 'AI-js-Pro-Flutter-dev-1731.apk';
    const sha256 = 'sha256:' + createHash('sha256').update('fixture').digest('hex');
    writeFileSync(join(dir, name), scenario.lan === 'corrupt' ? 'changed' : 'fixture');
    writeFileSync(join(dir, 'update.json'), JSON.stringify({
      versionName: scenario.lan === 'stale' ? 'dev-1730' : 'dev-1731', versionCode: 1731,
      apkUrl: './' + name, apkSize: 7, apkSha256: sha256, releaseNotes: 'private notes',
      oldVersions: ['private history'], assets: [{ name, url: './' + name, size: 7, sha256 }],
    }));
  }
  const mock = join(cwd, 'mock.mjs');
  writeFileSync(mock, `
    import childProcess from 'node:child_process';
    import { syncBuiltinESMExports } from 'node:module';
    import { createHash } from 'node:crypto';
    import assert from 'node:assert/strict';
    const { main, tag, draft, moved, annotated, missing, renamed } = ${JSON.stringify({ main: head, ...scenario })};
    childProcess.execFileSync = (cmd, argv, opts) => {
      if (cmd === 'python' || cmd === 'python3') {
        assert.ok(argv[0].endsWith('check_release.py'));
        assert.deepEqual(argv.slice(1, 6), ['--source', 'github', '--code', '1731', '--apk']);
        console.log('verify host', argv.slice(6).join(' '));
        if (${Boolean(scenario.rejectPins)}) throw new Error('bad component pin');
        return;
      }
      assert.equal(cmd, 'git');
      assert.deepEqual(argv, ['rev-parse', '--verify', 'HEAD^{commit}']);
      assert.equal(opts.cwd.href, ${JSON.stringify(new URL('../', import.meta.url).href)});
      console.log('read HEAD');
      return '${head}';
    };
    syncBuiltinESMExports();
    const reply = data => Response.json(data ?? {}, { status: data ? 200 : 404 });
    const release = { id: 9, tag_name: 'dev-1731', draft: true, target_commitish: draft,
      upload_url: 'https://uploads.github.com/assets{?name,label}', assets: [] };
    globalThis.fetch = async (url, { method = 'GET', body }) => {
      const u = new URL(url);
      const path = decodeURIComponent(u.pathname).replace('/repos/Jdkshen/ai.js-pro', '');
      console.log(method, path);
      if (path === '/commits/heads/main' || path === '/commits/main') return reply({ sha: main });
      if (path === '/commits/tags/dev-1731') return reply({ sha: tag });
      if (path === '/commits/${older}') return reply(missing ? null : { sha: '${older}' });
      if (path === '/git/ref/tags/dev-1731') {
        const sha = release.assets.length && moved ? moved : tag;
        return reply(sha ? { object: { type: annotated ? 'tag' : 'commit', sha: annotated ? 'tag-object' : sha } } : null);
      }
      if (path === '/releases/tags/dev-1731') return reply(null);
      if (path === '/releases' && method === 'GET') return reply(draft ? [release] : []);
      if (path === '/releases/9' && method === 'GET') {
        if (renamed) release.tag_name = 'dev-1732';
        return reply(release);
      }
      if (path === '/assets') {
        const chunks = [];
        for await (const chunk of body) chunks.push(chunk);
        const data = Buffer.concat(chunks);
        const asset = { name: u.searchParams.get('name'), size: data.length, state: 'uploaded',
          digest: 'sha256:' + createHash('sha256').update(data).digest('hex') };
        release.assets.push(asset);
        return reply(asset);
      }
      if (method === 'POST' && path === '/releases' || method === 'PATCH' && path === '/releases/9') {
        Object.assign(release, JSON.parse(body));
        console.log('pinned', method, release.target_commitish);
        return reply(release);
      }
      throw new Error('unexpected request ' + url);
    };
  `);
  const result = spawnSync(process.execPath, ['--import', pathToFileURL(mock).href, script,
    '--tag', 'dev-1731', ...(scenario.lan ? ['--from-lan'] : ['--apk', 'app.apk']), '--out-dir', 'out', ...args], {
    cwd, encoding: 'utf8', timeout: 15000, env: { ...process.env, GITHUB_TOKEN: 'fixture', GH_TOKEN: '' },
  });
  assert.ifError(result.error);
  return { ...result, cwd };
}

test('LAN mode reuses only the verified APK without local history or notes', t => {
  const result = run(t, { lan: 'valid' }, '--prepare-only');
  assert.equal(result.status, 0, result.stderr);
  for (const name of ['update.json', 'update-gh-proxy.json']) {
    const raw = readFileSync(join(result.cwd, 'out', name), 'utf8');
    assert.doesNotMatch(raw, /private/);
    assert.equal(JSON.parse(raw).assets[0].name, 'AI-js-Pro-Flutter-dev-1731.apk');
  }
});

for (const lan of ['stale', 'corrupt']) {
  test('reject ' + lan + ' LAN package before contacting GitHub', t => {
    const result = run(t, { lan });
    assert.equal(result.status, 1);
    assert.match(result.stderr, /不一致/);
    assert.doesNotMatch(result.stdout, /verify host|read HEAD|GET |POST |PATCH /);
  });
}

test('offline preparation never resolves Git or GitHub, including CI assets', t => {
  const result = run(t, {}, '--prepare-only', '--version-code', '1731', '--version-name', 'dev-1731',
    '--assets', 'apkbuilder-plugin.apk');
  assert.equal(result.status, 0, result.stderr);
  assert.doesNotMatch(result.stdout, /verify host|read HEAD|GET |POST |PATCH /);
  assert.match(readFileSync(join(result.cwd, 'out', 'SHA256SUMS'), 'utf8'), /  apkbuilder-plugin\.apk/);
  for (const name of ['update.json', 'update-gh-proxy.json']) {
    const manifest = JSON.parse(readFileSync(join(result.cwd, 'out', name)));
    assert.equal(manifest.versionCode, 1731);
    assert.equal(manifest.assets[0].name, 'app.apk');
  }
});

for (const args of [[], ['--target', 'main']]) {
  test('reject stale remote main before any mutation ' + args.join(' '), t => {
    const result = run(t, { main: older }, ...args);
    assert.equal(result.status, 1);
    assert.match(result.stderr, /预期提交/);
    assert.doesNotMatch(result.stdout, /POST |PATCH /);
  });
}

test('component preflight blocks mutation and excludes plugin attachments', t => {
  const result = run(t, { rejectPins: true }, '--assets', 'apkbuilder-plugin.apk');
  assert.equal(result.status, 1);
  assert.match(result.stderr, /bad component pin/);
  assert.match(result.stdout, /verify host app\.apk\r?\n/);
  assert.doesNotMatch(result.stdout, /GET |POST |PATCH /);
});

test('new draft and final publication both pin local HEAD', t => {
  const result = run(t, {});
  assert.equal(result.status, 0, result.stderr);
  assert.ok(result.stdout.includes('pinned POST ' + head));
  assert.ok(result.stdout.includes('pinned PATCH ' + head));
});

test('explicit pushed commit may differ from HEAD even with an annotated tag', t => {
  const result = run(t, { tag: older, annotated: true }, '--target', older);
  assert.equal(result.status, 0, result.stderr);
  assert.doesNotMatch(result.stdout, /read HEAD/);
  assert.ok(result.stdout.includes('pinned PATCH ' + older));
});

for (const [reason, scenario, args] of [
  ['unpublished commit', { missing: true }, ['--target', older]],
  ['existing wrong tag', { tag: older }, []],
  ['draft points to older source', { draft: older }, []],
]) {
  test('refuse ' + reason + ' before uploading', t => {
    const result = run(t, scenario, ...args);
    assert.equal(result.status, 1);
    assert.match(result.stderr, /GitHub HTTP 404|已有标签|已有草稿/);
    assert.doesNotMatch(result.stdout, /POST |PATCH /);
  });
}

test('resuming a matching draft does not create a second release', t => {
  const result = run(t, { draft: 'main' });
  assert.equal(result.status, 0, result.stderr);
  assert.doesNotMatch(result.stdout, /pinned POST /);
  assert.ok(result.stdout.includes('pinned PATCH ' + head));
});

test('refuse to publish when a conflicting tag appeared during upload', t => {
  const result = run(t, { moved: older });
  assert.equal(result.status, 1);
  assert.match(result.stderr, /已有标签/);
  assert.match(result.stdout, /POST \/assets/);
  assert.doesNotMatch(result.stdout, /PATCH /);
});

test('refuse to publish a draft renamed during upload', t => {
  const result = run(t, { renamed: true });
  assert.equal(result.status, 1);
  assert.match(result.stderr, /发布标签已变更/);
  assert.doesNotMatch(result.stdout, /PATCH /);
});
