#!/usr/bin/env python3
"""Publish a reviewed component asset plan, without pushing source or exposing credentials.

An asset plan contains local path/name/sha256/size/metadata entries. Archives are immutable;
mutable catalogs are replaced only after every archive has uploaded successfully.
"""
import argparse
import concurrent.futures
import hashlib
import http.client
import json
import os
from pathlib import Path
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request


API = 'https://api.github.com'
REPO = 'Jdkshen/ai.js-pro'


def digest_file(path):
    digest = hashlib.sha256()
    with path.open('rb') as source:
        for block in iter(lambda: source.read(1024 * 1024), b''):
            digest.update(block)
    return digest.hexdigest()


def credential():
    token = os.environ.get('GITHUB_TOKEN') or os.environ.get('GH_TOKEN')
    if token:
        return token
    result = subprocess.run(['git', 'credential', 'fill'],
                            input='protocol=https\nhost=github.com\n\n', capture_output=True,
                            text=True, timeout=20,
                            env=dict(os.environ, GIT_TERMINAL_PROMPT='0', GCM_INTERACTIVE='Never'))
    fields = dict(line.split('=', 1) for line in result.stdout.splitlines() if '=' in line)
    if not fields.get('password'):
        raise RuntimeError('GitHub login unavailable; no credentials were printed or written')
    return fields['password']


class Publisher:
    def __init__(self, token):
        self.headers = {'Authorization': 'Bearer ' + token,
                        'Accept': 'application/vnd.github+json',
                        'X-GitHub-Api-Version': '2022-11-28',
                        'User-Agent': 'AIjsPro-component-publisher'}

    def api(self, path, body=None, method=None, missing=False):
        data = None if body is None else json.dumps(body, ensure_ascii=False).encode('utf8')
        request = urllib.request.Request(API + '/repos/' + REPO + path, data=data,
                                         headers={**self.headers, 'Content-Type': 'application/json'},
                                         method=method or ('POST' if data is not None else 'GET'))
        attempts = 3 if request.get_method() in ('GET', 'PATCH', 'DELETE') else 1
        for attempt in range(attempts):
            try:
                with urllib.request.urlopen(request, timeout=40) as response:
                    payload = response.read()
                    return json.loads(payload) if payload else None
            except urllib.error.HTTPError as error:
                if missing and error.code == 404:
                    return None
                if error.code not in (429, 500, 502, 503, 504) or attempt + 1 == attempts:
                    raise RuntimeError('GitHub API HTTP ' + str(error.code) + ' at ' + path) from None
            except (urllib.error.URLError, OSError) as error:
                if attempt + 1 == attempts:
                    raise RuntimeError('GitHub API connection failed at ' + path + ': ' + str(error)) from None
            time.sleep(0.6 * (attempt + 1))

    def upload(self, release, asset):
        path = Path(asset['path'])
        current = self.api('/releases/' + str(release['id']) + '/assets?per_page=100')
        existing = next((item for item in current if item['name'] == asset['name']), None)
        expected = 'sha256:' + asset['sha256']
        if existing and existing.get('digest') == expected and existing['size'] == asset['size']:
            print('EXISTS ' + asset['name'], flush=True)
            return self.record(existing, asset)
        if existing and not asset.get('metadata'):
            raise RuntimeError('Refusing to overwrite immutable archive: ' + asset['name'])
        pending = ('pending-' + asset['sha256'][:12] + '-' + asset['name']) if existing else asset['name']
        old_pending = next((item for item in current if item['name'] == pending), None)
        if old_pending:
            if old_pending.get('digest') != expected:
                raise RuntimeError('Conflicting pending asset: ' + pending)
            uploaded = old_pending
        else:
            upload_url = release['upload_url'].split('{', 1)[0]
            parsed = urllib.parse.urlparse(upload_url)
            if parsed.scheme != 'https' or parsed.hostname != 'uploads.github.com':
                raise RuntimeError('Unexpected GitHub upload host')
            destination = parsed.path + '?name=' + urllib.parse.quote(pending)
            connection = http.client.HTTPSConnection(parsed.hostname, timeout=180)
            started = time.monotonic()
            try:
                connection.putrequest('POST', destination)
                for key, value in self.headers.items():
                    connection.putheader(key, value)
                connection.putheader('Content-Type', 'application/octet-stream')
                connection.putheader('Content-Length', str(asset['size']))
                connection.endheaders()
                with path.open('rb') as source:
                    while block := source.read(1024 * 1024):
                        connection.send(block)
                response = connection.getresponse()
                payload = response.read()
                if response.status != 201:
                    raise RuntimeError('Asset upload HTTP ' + str(response.status) + ': ' + asset['name'])
                uploaded = json.loads(payload)
            finally:
                connection.close()
            print('UPLOADED ' + asset['name'] + ' bytes=' + str(asset['size'])
                  + ' seconds=' + str(round(time.monotonic() - started, 2)), flush=True)
        if uploaded.get('digest') != expected or uploaded['size'] != asset['size']:
            raise RuntimeError('GitHub asset digest/size differs: ' + asset['name'])
        if existing:
            # Commit mutable metadata only after the replacement has completely uploaded.
            self.api('/releases/assets/' + str(existing['id']), method='DELETE')
            uploaded = self.api('/releases/assets/' + str(uploaded['id']), {'name': asset['name']}, 'PATCH')
        return self.record(uploaded, asset)

    @staticmethod
    def record(remote, local):
        return {'id': remote['id'], 'name': remote['name'], 'bytes': remote['size'],
                'sha256': local['sha256'], 'url': remote['browser_download_url'],
                'digestVerified': remote.get('digest') == 'sha256:' + local['sha256']}


def main():
    if hasattr(sys.stdout, 'reconfigure'):
        sys.stdout.reconfigure(encoding='utf8')
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--plan', type=Path, required=True)
    parser.add_argument('--report', type=Path, required=True)
    parser.add_argument('--publish', action='store_true')
    args = parser.parse_args()
    plan = json.loads(args.plan.read_text(encoding='utf8'))
    assets = plan['assets']
    if len({a['name'] for a in assets}) != len(assets):
        raise RuntimeError('Duplicate asset names')
    for asset in assets:
        path = Path(asset['path'])
        if not path.is_file() or path.stat().st_size != asset['size'] or digest_file(path) != asset['sha256']:
            raise RuntimeError('Local plan verification failed: ' + asset['name'])
        if Path(asset['name']).name != asset['name'] or '/' in asset['name'] or '\\' in asset['name']:
            raise RuntimeError('Unsafe asset name')
    print('VERIFIED assets=' + str(len(assets)) + ' bytes=' + str(sum(a['size'] for a in assets)), flush=True)
    if not args.publish:
        return
    publisher = Publisher(credential())
    repository = publisher.api('')
    if not repository.get('permissions', {}).get('push'):
        raise RuntimeError('Authenticated GitHub account lacks repository push permission')
    tag = plan['tag']
    # A component refresh must never replace the application at releases/latest.
    make_latest = 'false' if tag == 'components' or plan.get('prerelease', True) else 'true'
    release = publisher.api('/releases/tags/' + urllib.parse.quote(tag, safe=''), missing=True)
    if release is None:
        release = publisher.api('/releases', {'tag_name': tag, 'target_commitish': repository['default_branch'],
                                'name': plan['name'], 'body': plan['body'],
                                'draft': not plan.get('prerelease', True),
                                'prerelease': plan.get('prerelease', True),
                                'make_latest': make_latest})
    reports = []
    archives = [a for a in assets if not a.get('metadata')]
    metadata = [a for a in assets if a.get('metadata')]
    with concurrent.futures.ThreadPoolExecutor(max_workers=3) as pool:
        futures = [pool.submit(publisher.upload, release, asset) for asset in archives]
        for future in concurrent.futures.as_completed(futures):
            reports.append(future.result())
    for asset in metadata:
        reports.append(publisher.upload(release, asset))
    release = publisher.api('/releases/' + str(release['id']), {'name': plan['name'], 'body': plan['body'],
                  'draft': False, 'prerelease': plan.get('prerelease', True),
                  'make_latest': make_latest}, 'PATCH')
    # Draft release/asset URLs can use an untagged temporary route. Read the
    # published URLs before returning a receipt that another client can use.
    published_assets = publisher.api('/releases/' + str(release['id']) + '/assets?per_page=100')
    by_name = {asset['name']: asset for asset in published_assets}
    reports = [publisher.record(by_name[asset['name']], asset) for asset in assets]
    if not all(item['digestVerified'] and item['bytes'] == asset['size']
               for item, asset in zip(reports, assets)):
        raise RuntimeError('Published asset verification failed')
    report = {'tag': tag, 'url': release['html_url'], 'published': True, 'assets': reports}
    args.report.parent.mkdir(parents=True, exist_ok=True)
    args.report.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding='utf8')
    print('PUBLISHED ' + release['html_url'], flush=True)


if __name__ == '__main__':
    main()
