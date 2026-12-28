"""Cross-check the host, embedded resource pins, component catalog and actual archives."""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import subprocess
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parents[2]
CATALOG = 'https://raw.githubusercontent.com/Jdkshen/ai.js-pro/component-release/components.json'
RELEASE = 'https://github.com/Jdkshen/ai.js-pro/releases/download/components/'
PINS = {'apk-template': 'apps/app', 'yolo-sample': 'modules/engine'}


def read_pins():
    pins = {}
    for key, module in PINS.items():
        pin = json.loads((ROOT / module / 'src/main/assets/on-demand' / (key + '.json')).read_bytes())
        if pin['id'] != key or not re.fullmatch(r'\d+(?:\.\d+)*', pin['version']):
            raise ValueError('Invalid pin identity: ' + key)
        for field in ('versionCode', 'minAppVersion', 'sizeBytes', 'resourceBytes'):
            if type(pin[field]) is not int or pin[field] < 1:
                raise ValueError(f'{key}: invalid {field}')
        pins[key] = pin
    return pins


def default_code(versions, pins):
    return max(versions['appVersionCode'], *(p['minAppVersion'] for p in pins.values()))


def fetch(url, limit):
    with urllib.request.urlopen(url, timeout=60) as response:
        data = response.read(limit + 1)
    if len(data) > limit:
        raise ValueError('Oversized response: ' + url)
    return data


def verify_source(pins, code, source):
    public = source == 'github'
    base = Path(source)
    catalog = json.loads(fetch(CATALOG, 8 << 20) if public else (base / 'components.json').read_bytes())
    for key, pin in pins.items():
        if code < pin['minAppVersion']:
            raise ValueError(f'{key}: host {code} below minimum {pin["minAppVersion"]}')
        rows = [r for r in catalog['components'] if r['id'] == key and r['version'] == pin['version']]
        if len(rows) != 1:
            raise ValueError(f'{key} {pin["version"]}: expected exactly one catalog entry')
        row = rows[0]
        for field in ('versionCode', 'minAppVersion', 'sizeBytes', 'sha256', 'abi'):
            if row[field] != pin[field]:
                raise ValueError(f'{key}: catalog {field} differs from pin')
        filename = f'{key}-component-{pin["version"]}.zip'
        direct = RELEASE + filename
        if direct not in [pin['url'], *pin.get('mirrors', [])]:
            raise ValueError(f'{key}: missing direct mirror')
        if public:
            if direct not in [row['url'], *row.get('mirrors', [])] and row['url'] != 'https://gh-proxy.com/' + direct:
                raise ValueError(f'{key}: wrong release URL')
            data = fetch(direct, pin['sizeBytes'])
        else:
            if row['url'] not in (filename, './' + filename):
                raise ValueError(f'{key}: wrong local URL')
            data = (base / filename).read_bytes()
        if len(data) != pin['sizeBytes'] or hashlib.sha256(data).hexdigest() != pin['sha256']:
            raise ValueError(f'{key}: ZIP size or SHA-256 mismatch')
        with zipfile.ZipFile(io.BytesIO(data)) as archive:
            resource = pin['resource']
            if sorted(archive.namelist()) != sorted(['component.json', resource]):
                raise ValueError(f'{key}: unexpected or duplicate ZIP entries')
            meta = json.loads(archive.read('component.json'))
            for field in ('id', 'version', 'versionCode', 'minAppVersion', 'resource'):
                if meta[field] != pin[field]:
                    raise ValueError(f'{key}: ZIP {field} differs from pin')
            if (meta['files'] != {resource: pin['resourceSha256']}
                    or archive.getinfo(resource).file_size != pin['resourceBytes']
                    or hashlib.sha256(archive.read(resource)).hexdigest() != pin['resourceSha256']):
                raise ValueError(f'{key}: resource mismatch')
        print(key, pin['version'], pin['sha256'])


def verify_apk(path, pins, code, aapt, *, public=False):
    badging = subprocess.check_output([str(aapt), 'dump', 'badging', str(path)])
    match = re.search(rb"^package: .*?\bversionCode='(\d+)'", badging, re.M)
    if not match or int(match[1]) != code:
        raise ValueError(f'{path}: AndroidManifest versionCode does not match {code}')
    # --from-lan can reuse a local test APK without rebuilding it. Enforce
    # the public host policy against the actual APK before uploading.
    if public and b"android.permission.WRITE_SECURE_SETTINGS" in badging:
        raise ValueError(f'{path}: WRITE_SECURE_SETTINGS is limited to developer builds. Rebuild without lanSecureSettings.')
    with zipfile.ZipFile(path) as apk:
        for key, pin in pins.items():
            name = f'assets/on-demand/{key}.json'
            if apk.namelist().count(name) != 1 or json.loads(apk.read(name)) != pin:
                raise ValueError(f'{path}: missing or stale {key} pin')
    print(path, 'versionCode', code)


def find_aapt(build_tool):
    roots = []
    props = ROOT / 'local.properties'
    if props.is_file():
        for line in props.read_text(encoding='utf-8-sig').splitlines():
            key, sep, value = line.partition('=')
            if sep and key.strip() == 'sdk.dir':
                roots.append(value.strip().replace(r'\:', ':').replace('\\\\', '\\'))
    roots.extend(os.environ.get(k) for k in ('ANDROID_HOME', 'ANDROID_SDK_ROOT'))
    for root in filter(None, roots):
        candidate = Path(root) / 'build-tools' / build_tool / ('aapt.exe' if os.name == 'nt' else 'aapt')
        if candidate.is_file():
            return candidate
    raise FileNotFoundError(f'No aapt for Android Build Tools {build_tool}. Set ANDROID_HOME or --aapt.')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--source', help='github or a local directory with components.json and ZIP files')
    parser.add_argument('--apk', type=Path, action='append')
    parser.add_argument('--code', type=int, help='Explicit host code for a LAN build')
    parser.add_argument('--aapt', type=Path)
    flags = parser.parse_args()
    versions = json.loads((ROOT / 'project-versions.json').read_bytes())
    pins = read_pins()
    code = default_code(versions, pins) if flags.code is None else flags.code
    if not flags.source:
        if flags.apk or flags.code is not None:
            parser.error('--source required when verifying APKs')
        print(code)
        return
    if not flags.apk:
        parser.error('Pass at least one --apk')
    aapt = flags.aapt or find_aapt(versions['buildTool'])
    for apk in flags.apk:
        verify_apk(apk, pins, code, aapt, public=flags.source == 'github')
    verify_source(pins, code, flags.source)


if __name__ == '__main__':
    main()
