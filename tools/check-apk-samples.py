"""Compare an AI.js Pro APK with this checkout's samples and offline API index."""
import argparse
import hashlib
import json
import re
import xml.etree.ElementTree as ET
from pathlib import Path
from zipfile import ZipFile


ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / 'apps/app/src/main/assets'
ENGINE_ASSETS = ROOT / 'modules/engine/src/main/assets'
MODEL = 'sample/QuickJS 引擎/YOLO目标检测/DNN/models/yolo26_160.onnx'


def check(apk):
    errors = []
    sources = {p.relative_to(ASSETS).as_posix(): p
               for p in (ASSETS / 'sample').rglob('*') if p.is_file()}
    # The script constructs @drawable references at runtime. Resource shrinking
    # cannot infer those references from JS, so verify the precise keep list.
    viewer = sources['sample/Rhino 引擎/界面控件/表格控件-内置图标查看器.js']
    icons = set(re.findall(r"'(ic_\w+)'", viewer.read_text(encoding='utf-8-sig')))
    res = ASSETS.parent / 'res'
    catalog = ET.parse(res / 'raw/com_jdkshen_aijspro_script_icons_keep.xml').getroot()
    entries = catalog.attrib['{http://schemas.android.com/tools}keep'].split(',')
    if not icons or sorted(x.strip() for x in entries) != sorted('@drawable/' + x for x in icons):
        errors.append('Rhino icon browser and script drawable keep list differ')
    for name in sorted(icons - {p.stem for p in res.glob('drawable*/*') if p.is_file()}):
        errors.append('missing script drawable: ' + name)
    generated = set()
    with ZipFile(apk) as archive:
        entries = {}
        for info in archive.infolist():
            if info.is_dir() or not info.filename.startswith('assets/'):
                continue
            # Android packages can use UTF-8 for entry names without setting bit 11.
            path = info.filename[7:]
            if not info.flag_bits & 0x800:
                path = path.encode('cp437').decode('utf-8')
            if path in entries:
                errors.append('duplicate: ' + path)
            entries[path] = info

        def read(name):
            return archive.read(entries[name])

        host = hashlib.sha256(archive.read('resources.arsc')).hexdigest()
        for name, path in sources.items():
            if path.name != 'project.json':
                continue
            if not isinstance(json.loads(path.read_text(encoding='utf-8-sig')).get('androidResources'), dict):
                continue
            base = name.rsplit('/', 1)[0] + '/build/project-res'
            generated.update([base + '.json', base + '.apk'])
            if base + '.json' in entries:
                metadata = json.loads(read(base + '.json'))
                if metadata.get('appResourcesSha256') != host:
                    errors.append('resource table mismatch: ' + base)
                label = metadata.get('hostRes', '')
                if not label or any(c in label for c in ('/', '\\', ':')):
                    errors.append('invalid hostRes label: ' + base)
            if base + '.apk' in entries and not read(base + '.apk').startswith(b'PK\x03\x04'):
                errors.append('invalid compiled resources: ' + base)

        model = sources.pop(MODEL).read_bytes()
        pin = json.loads(read('on-demand/yolo-sample.json'))
        if (pin.get('resourceBytes') != len(model)
                or pin.get('resourceSha256') != hashlib.sha256(model).hexdigest()):
            errors.append('on-demand YOLO model differs from the source')
        expected = set(sources) | generated
        actual = {name for name in entries if name.startswith('sample/')}
        for name in sorted(expected ^ actual):
            errors.append(('missing: ' if name in expected else 'unexpected: ') + name)
        for name in sorted(set(sources) & actual):
            if read(name) != sources[name].read_bytes():
                errors.append('changed: ' + name)
        for folder, name in ((ASSETS, 'docs/api-reference-data.js'),
                             (ENGINE_ASSETS, 'on-demand/yolo-sample.json'),
                             (ASSETS, 'on-demand/apk-template.json')):
            if name not in entries or read(name) != (folder / name).read_bytes():
                errors.append('changed: ' + name)
    if errors:
        raise SystemExit('\n'.join(errors))
    print(f'Checked {len(sources)} sample files, {len(generated)} generated resources, '
          f'{len(icons)} script icons, 2 component manifests, YOLO model digest and API index')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk', type=Path)
    try:
        check(parser.parse_args().apk)
    except (KeyError, ValueError, OSError) as error:
        raise SystemExit(f'Unable to verify APK assets: {error}') from error
