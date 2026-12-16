"""Verify the OpenCV 5 ARM64 runtime in a host, full template or standalone APK.

Run after building. Requires pyelftools. The slim template is checked through
the host APK that supplies its libraries.
"""
import argparse
import hashlib
from io import BytesIO
from pathlib import Path
from zipfile import ZipFile

from elftools.elf.elffile import ELFFile

ENGINE = Path(__file__).resolve().parents[1] / 'modules/engine'
ABI = 'arm64-v8a/'
CORE = 'libopencv_core.so'
EXT = 'libopencv_compat.so'


def require(condition, message):
    if not condition:
        raise ValueError(message)


def dependencies(data, name):
    elf = ELFFile(BytesIO(data))
    require(elf['e_machine'] == 'EM_AARCH64', f'{name}: wrong architecture')
    loads = [p for p in elf.iter_segments() if p['p_type'] == 'PT_LOAD']
    require(loads and all(p['p_align'] >= 16384 for p in loads), f'{name}: unaligned ELF')
    return {tag.needed for tag in elf.get_section_by_name('.dynamic').iter_tags('DT_NEEDED')}


def read_libs(archive, prefix):
    libs = {}
    for entry in archive.namelist():
        if not entry.startswith(prefix + ABI):
            continue
        name = entry.split('/')[-1]
        if name.startswith(('libopencv_', 'libtbb')) and name.endswith('.so'):
            require(name not in libs, f'Duplicate library {name}')
            libs[name] = archive.read(entry)
    return libs


def reference():
    with ZipFile(ENGINE / 'libs/opencv-5.0.0-16kb-page-fix.aar') as aar:
        libs = read_libs(aar, 'jni/')
    require(b'5.0.0' in libs[CORE] and 'libopencv_java5.so' in libs, 'Wrong main runtime')
    for name in (EXT, 'libopencv_metrics.so'):
        libs[name] = (ENGINE / 'src/main/jniLibs' / ABI / name).read_bytes()
    for name, data in libs.items():
        needed = dependencies(data, name)
        missing = {n for n in needed if n.startswith(('libopencv_', 'libtbb'))} - libs.keys()
        require(not missing, f'{name}: missing {missing}')
        if name == EXT:
            required = {CORE, 'libopencv_features.so', 'libopencv_imgproc.so', 'libopencv_dnn.so'}
            require(required <= needed, f'Extension must link the host libraries: {required - needed}')
            require(b'Java_com_stardust_autojs_runtime_api_OpenCvLegacyJs_nativeMatCall' in data,
                    'Missing Mat JNI entry')
            require(b'General configuration for OpenCV 4.' not in data, 'Embedded 4.x runtime found')
    return {name: hashlib.sha256(data).digest() for name, data in libs.items()}


def check(path, expected):
    with ZipFile(path) as apk:
        libs = read_libs(apk, 'lib/')
        require(libs.keys() == expected.keys(), f'{path}: unexpected library set {libs.keys() ^ expected.keys()}')
        for name, data in libs.items():
            require(hashlib.sha256(data).digest() == expected[name], f'{path}: stale or substituted {name}')
        models = [n for n in apk.namelist() if n.startswith('assets/opencv-cascades/') and n.endswith(('.xml', '.xml.gz'))]
        require(len(set(models)) == 22, f'{path}: expected 22 cascades')
        print(f'{path}: OpenCV 5.0.0, {len(libs)} libraries, {len(models)} models, matching hashes')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk', type=Path, nargs='+')
    args = parser.parse_args()
    expected = reference()
    for apk in args.apk:
        check(apk, expected)
