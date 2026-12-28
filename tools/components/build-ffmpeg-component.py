#!/usr/bin/env python3
"""Package the optional arm64 FFmpeg runtime without changing the app's dependencies."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import struct
import subprocess
import tempfile
import urllib.request
import zipfile

SRC = Path(__file__).resolve().parent / "ffmpeg"
CENTRAL = "https://repo.maven.apache.org/maven2/"
FILES = {
    "kit.aar": (CENTRAL + "io/github/maxrave-dev/ffmpeg-kit-audio/6.0.1/ffmpeg-kit-audio-6.0.1.aar",
                "9d87c166e5738fdfedad884e878494943e63f8a0c8232d9369e4c2ea1a5a3487"),
    "common.jar": (CENTRAL + "com/arthenica/smart-exception-common/0.2.1/smart-exception-common-0.2.1.jar",
                   "1cad0fb4dfa01755a014331b5ed199281d2c3fab5aca5c9d7abd0b41d0ec3f7b"),
    "smart.jar": (CENTRAL + "com/arthenica/smart-exception-java/0.2.1/smart-exception-java-0.2.1.jar",
                  "5b96aaa5f191dedbef72fb0c38f1a2b01807920afc0d92a75a2acd6e0cc7703c"),
    "smart-license.txt": ("https://raw.githubusercontent.com/tanersener/smart-exception/master/LICENSE",
                          "6f175f503ff4cd705891a490c86bd4282256076cdb293cfb4bc26453188f15ff"),
}
ABI = "arm64-v8a"
VERSION = "1.0.0"


def digest(data):
    return hashlib.sha256(data).hexdigest()


def fetch(cache, name):
    path = cache / name
    url, expected = FILES[name]
    if not path.exists():
        with urllib.request.urlopen(url, timeout=90) as source:
            data = source.read()
        if digest(data) != expected:
            raise ValueError(f"Unexpected SHA-256 from {url}")
        path.write_bytes(data)
    if digest(path.read_bytes()) != expected:
        raise ValueError(f"Invalid cache file {path}")
    return path


def verify_arm64(name, data):
    if data[:6] != b"\x7fELF\x02\x01" or struct.unpack_from("<H", data, 18)[0] != 183:
        raise ValueError(f"Not a little-endian 64-bit ARM library: {name}")
    start = struct.unpack_from("<Q", data, 32)[0]
    stride, count = struct.unpack_from("<HH", data, 54)
    for i in range(count):
        kind, _, offset, addr, _, _, _, align = struct.unpack_from("<II6Q", data, start + stride*i)
        if kind == 1 and (align < 16384 or (offset-addr) % 16384):
            raise ValueError(f"Unaligned PT_LOAD: {name}")


def payload(cache, sdk, tmp):
    files = {"assets/scripts/index.js": (SRC / "assets/scripts/index.js").read_bytes(),
             "assets/licenses/smart-exception.txt": fetch(cache, "smart-license.txt").read_bytes()}
    libraries = []
    kit = tmp / "classes.jar"
    with zipfile.ZipFile(fetch(cache, "kit.aar")) as aar:
        kit.write_bytes(aar.read("classes.jar"))
        for name in sorted(aar.namelist()):
            leaf = Path(name).name
            if name == f"jni/{ABI}/{leaf}" and leaf.endswith(".so"):
                data = aar.read(name)
                verify_arm64(leaf, data)
                libraries.append(leaf)
                files[f"lib/{ABI}/{leaf}"] = data
            elif name == f"res/raw/{leaf}" and leaf.endswith(".txt"):
                files["assets/licenses/" + leaf] = aar.read(name)
    common = fetch(cache, "common.jar")
    smart = fetch(cache, "smart.jar")
    android = sdk / "platforms/android-35/android.jar"
    d8 = sdk / "build-tools/36.0.0/lib/d8.jar"
    java_home = os.environ.get("JAVA_HOME")
    def java(name):
        return str(Path(java_home) / "bin" / name) if java_home else name
    classes, dex = tmp / "classes", tmp / "dex"
    classes.mkdir()
    dex.mkdir()
    subprocess.run([java("javac"), "-encoding", "UTF-8", "--release", "8", "-cp",
                    os.pathsep.join(map(str, (android, kit, smart, common))), "-d", str(classes),
                    str(SRC / "src/com/jdkshen/aijspro/ffmpeg/Registry.java")], check=True)
    subprocess.run([java("java"), "-Xmx600m", "-cp", str(d8), "com.android.tools.r8.D8",
                    "--min-api", "26", "--lib", str(android), "--output", str(dex),
                    str(kit), str(smart), str(common), *map(str, sorted(classes.rglob("*.class")))], check=True)
    files["dex/classes.dex"] = (dex / "classes.dex").read_bytes()
    manifest = dict(schema=1, id="ffmpeg", version=VERSION, versionCode=1, minAppVersion=1829,
                    displayName="FFmpeg 音视频组件", requiresRestart=True, assetsScriptDir="scripts",
                    entry={"dex": "dex/classes.dex", "class": "com.jdkshen.aijspro.ffmpeg.Registry",
                           "method": "loadDefault"},
                    native={"load": "component", "abi": ABI, "libraries": libraries},
                    notes="视频提取 MP3、音频转码。支持 Rhino、QuickJS 和 Node.js，兼容 org.autojs.plugin.ffmpeg。",
                    files={name: digest(data) for name, data in sorted(files.items())})
    files["component.json"] = json.dumps(manifest, ensure_ascii=False, indent=2).encode("utf8")
    return files


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--sdk", type=Path, default=os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT"))
    args = parser.parse_args()
    if not args.sdk:
        parser.error("Provide --sdk or set ANDROID_HOME")
    args.cache.mkdir(parents=True, exist_ok=True)
    args.out.mkdir(parents=True, exist_ok=True)
    target = args.out / f"ffmpeg-component-{VERSION}.zip"
    with tempfile.TemporaryDirectory(dir=args.cache) as staging:
        files = payload(args.cache, args.sdk, Path(staging))
        bundle = Path(staging) / target.name
        with zipfile.ZipFile(bundle, "w") as archive:
            for name, data in sorted(files.items()):
                archive.writestr(zipfile.ZipInfo(name), data, compress_type=zipfile.ZIP_DEFLATED)
        shutil.copyfile(bundle, target)
    checksum = digest(target.read_bytes())
    target.with_suffix(".zip.sha256").write_text(f"{checksum}  {target.name}\n", encoding="ascii")
    print(target, checksum)


if __name__ == "__main__":
    main()
