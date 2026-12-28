"""Build reproducible file-only components. Publish the archives before distributing the matching host."""
import argparse
import hashlib
import json
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
APP = ROOT / 'apps/app/src/main/assets'
ENGINE = ROOT / 'modules/engine/src/main/assets'
RELEASE = 'https://github.com/Jdkshen/ai.js-pro/releases/download/components/'
SPECS = {
    'yolo-sample': (ENGINE, APP / 'sample/QuickJS 引擎/YOLO目标检测/DNN/models/yolo26_160.onnx',
                    'models/yolo26_160.onnx', 'YOLO 示例模型', 'OpenCV DNN 目标检测示例，首次运行下载，已缓存时可离线使用。'),
    'apk-template': (APP, APP / 'template.apk', 'assets/template.apk', '轻量打包模板',
                     'Rhino、QuickJS、Node.js 独立 APK 共用。打包时复用宿主的运行库，无需另装完整 SDK。'),
}


def sha(data):
    return hashlib.sha256(data).hexdigest()


def render(data):
    return (json.dumps(data, ensure_ascii=False, indent=2) + '\n').encode('utf-8')


def build(key, out, update, version, code, minimum):
    parent, src, name, title, note = SPECS[key]
    pin = parent / 'on-demand' / (key + '.json')
    current = json.loads(pin.read_bytes()) if pin.exists() else {}
    if current and not update:
        version, code, minimum = (current[k] for k in ('version', 'versionCode', 'minAppVersion'))
    if not version or any(not x.isdecimal() for x in version.split('.')) or code < 1:
        raise ValueError('Invalid release identity')
    data = src.read_bytes()
    if len(data) < 1024 * 1024:
        raise ValueError('Missing resource, check git lfs: ' + str(src))
    if key == 'apk-template':
        with zipfile.ZipFile(src) as apk:
            entries = apk.namelist()
            if 'classes.dex' not in entries or any(x.startswith('lib/') for x in entries) or apk.testzip():
                raise ValueError('Expected a valid slim runtime')
    metadata = dict(schema=1, id=key, version=version, versionCode=code, displayName=title,
                    minAppVersion=minimum, requiresRestart=False, notes=note, resource=name, files={name:sha(data)})
    archive = out / f'{key}-component-{version}.zip'
    with zipfile.ZipFile(archive, 'w') as z:
        for filename, content in [('component.json', render(metadata)), (name, data)]:
            entry = zipfile.ZipInfo(filename)
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            z.writestr(entry, content, compress_type=zipfile.ZIP_DEFLATED, compresslevel=6)
    link = RELEASE + archive.name
    row = dict(id=key, name=title, version=version, versionCode=code, minAppVersion=minimum, abi='arm64-v8a',
               sizeBytes=archive.stat().st_size, sha256=sha(archive.read_bytes()), notes=note,
               url='https://gh-proxy.com/' + link, mirrors=[link])
    lock = dict(row, resource=name, resourceBytes=len(data), resourceSha256=sha(data))
    if current != lock:
        if not update:
            raise ValueError(f'{key}: missing or stale pin. Prepare a new immutable version using --update-lock.')
        if current and (code <= current['versionCode'] or version == current['version']):
            raise ValueError(f'{key}: archive changed. Increment version and version-code before publishing.')
        pin.parent.mkdir(parents=True, exist_ok=True)
        # A resource refresh must never expose a partially rewritten pin to concurrent builds.
        with tempfile.NamedTemporaryFile(dir=pin.parent, prefix=pin.name + '.', delete=False) as pending:
            tmp = Path(pending.name)
        try:
            tmp.write_bytes(render(lock))
            tmp.replace(pin)
        finally:
            tmp.unlink(missing_ok=True)
    print(key, row['sizeBytes'], row['sha256'])
    return row


if __name__ == '__main__':
    arg = argparse.ArgumentParser(description=__doc__)
    arg.add_argument('--out', type=Path, required=True)
    arg.add_argument('--only', choices=SPECS)
    arg.add_argument('--version', default='1.0.0')
    arg.add_argument('--version-code', type=int, default=1)
    arg.add_argument('--min-app-version', type=int, default=1768)
    arg.add_argument('--update-lock', action='store_true')
    a = arg.parse_args()
    a.out.mkdir(parents=True, exist_ok=True)
    rows = [build(i, a.out, a.update_lock, a.version, a.version_code, a.min_app_version)
            for i in ([a.only] if a.only else SPECS)]
    (a.out / 'rows.json').write_bytes(render(rows))
