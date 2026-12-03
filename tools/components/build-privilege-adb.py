#!/usr/bin/env python3
"""Standalone NDK + javac + D8 component build. Never invokes repository Gradle or adb."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "tools/components/privilege-adb"
BORINGSSL = "https://repo.maven.apache.org/maven2/io/github/vvb2060/ndk/boringssl/20250114/boringssl-20250114.aar"
BORINGSSL_SHA256 = "366c9af78cee572ffcfad6e8c17650646b9f79492e8177d35226a2a5569f3fbc"

def run(arguments, **kwargs):
    print("[privilege-adb]", Path(str(arguments[0])).name, flush=True)
    subprocess.run([str(arg) for arg in arguments], check=True, **kwargs)

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ndk", default="C:/Android/ndk-r26d")
    parser.add_argument("--sdk", default="C:/Android")
    parser.add_argument("--jdk", default="C:/Program Files/Microsoft/jdk-17.0.19.10-hotspot")
    parser.add_argument("--out", default=str(ROOT / ".artifacts/privilege-adb-component"))
    args = parser.parse_args()
    output = Path(args.out).resolve()
    work = output / "build"
    work.mkdir(parents=True, exist_ok=True)
    ndk = Path(args.ndk).resolve()
    sdk = Path(args.sdk).resolve()
    jdk = Path(args.jdk).resolve()
    suffix = ".exe" if os.name == "nt" else ""
    host = "windows-x86_64" if os.name == "nt" else "linux-x86_64"
    compiler = ndk / "toolchains/llvm/prebuilt" / host / ("bin/clang++" + suffix)
    strip = compiler.with_name("llvm-strip" + suffix)
    readelf = compiler.with_name("llvm-readelf" + suffix)
    javac = jdk / ("bin/javac" + suffix)
    jar = jdk / ("bin/jar" + suffix)
    java = jdk / ("bin/java" + suffix)
    platform = sdk / "platforms/android-35/android.jar"
    d8 = sdk / "build-tools/34.0.0/lib/d8.jar"
    for tool in (compiler, strip, javac, java, jar, platform, d8):
        if not tool.is_file():
            raise SystemExit("Required standalone build input missing: " + str(tool))
    archive = work / "boringssl-20250114.aar"
    if not archive.exists():
        print("[privilege-adb] Download pinned official Shizuku native dependency", flush=True)
        with urllib.request.urlopen(BORINGSSL, timeout=60) as response:
            with archive.open("wb") as target:
                shutil.copyfileobj(response, target)
    actual = hashlib.sha256(archive.read_bytes()).hexdigest()
    if actual != BORINGSSL_SHA256:
        raise SystemExit("BoringSSL dependency checksum mismatch; refusing to compile")
    bssl = work / "boringssl"
    with zipfile.ZipFile(archive) as package:
        for item in package.infolist():
            target = (bssl / item.filename).resolve()
            if not target.is_relative_to(bssl.resolve()):
                raise SystemExit("Unsafe dependency archive path")
        package.extractall(bssl)
    modules = bssl / "prefab/modules"
    library = work / "libadb.so"
    run([compiler, "--target=aarch64-linux-android30", "-std=c++17", "-Os", "-fPIC", "-shared",
         "-fvisibility=hidden", "-fvisibility-inlines-hidden", "-ffunction-sections", "-fdata-sections",
         "-static-libstdc++", "-Wl,--gc-sections", "-Wl,--exclude-libs,ALL", "-Wl,-z,max-page-size=16384",
         "-Wl,-soname,libadb.so", "-Wl,--build-id=sha1", "-I", modules / "crypto_static/include",
         "-I", modules / "ssl_static/include", SOURCE / "src/main/cpp/adb_component.cpp",
         modules / "ssl_static/libs/android.arm64-v8a/libssl_static.a",
         modules / "crypto_static/libs/android.arm64-v8a/libcrypto_static.a", "-o", library])
    run([strip, "--strip-unneeded", library])
    elf = subprocess.check_output([str(readelf), "-l", "-d", str(library)], text=True)
    (output / "native-readelf.txt").write_text(elf, encoding="utf-8")
    # Only system libraries are allowed: libc++ is linked statically inside the downloadable component.
    for line in elf.splitlines():
        if "NEEDED" in line and not any("[" + name + "]" in line for name in ("libc.so", "libm.so", "libdl.so")):
            raise SystemExit("Unexpected native dependency: " + line)
        if line.strip().startswith("LOAD") and int(line.split()[-1], 16) < 16384:
            raise SystemExit("Native library is not 16 KB LOAD-aligned")
    classes = work / "classes"
    classes.mkdir(exist_ok=True)
    sources = sorted((SOURCE / "src/main/java").rglob("*.java"))
    run([javac, "--release", "8", "-encoding", "UTF-8", "-cp", platform, "-d", classes, *sources])
    classes_jar = work / "classes.jar"
    run([jar, "--create", "--file", classes_jar, "-C", classes, "."])
    dex = work / "dex"
    dex.mkdir(exist_ok=True)
    run([java, "-cp", d8, "com.android.tools.r8.D8", "--release", "--min-api", "30", "--lib", platform,
         "--output", dex, classes_jar])
    manifest = json.loads((SOURCE / "component.json").read_text(encoding="utf-8"))
    # Build payload first: component.json must not hash itself, otherwise no fixed-point digest exists.
    entries = {"dex/classes.dex": (dex / "classes.dex").read_bytes(),
               "lib/arm64-v8a/libadb.so": library.read_bytes()}
    for path in sorted((SOURCE / "licenses").rglob("*")):
        if path.is_file(): entries[path.relative_to(SOURCE).as_posix()] = path.read_bytes()
    entries["SOURCE.md"] = (SOURCE / "README.md").read_bytes()
    entries["sources.lock.json"] = (SOURCE / "sources.lock.json").read_bytes()
    for path in sorted((SOURCE / "src").rglob("*")):
        if path.is_file(): entries["sources/" + path.relative_to(SOURCE).as_posix()] = path.read_bytes()
    entries["sources/build-privilege-adb.py"] = Path(__file__).read_bytes()
    manifest["files"] = {name: hashlib.sha256(data).hexdigest() for name, data in sorted(entries.items())}
    entries["component.json"] = (json.dumps(manifest, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
    destination = output / (manifest["id"] + "-" + manifest["version"] + "-arm64-v8a.zip")
    with zipfile.ZipFile(destination, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as package:
        for name, data in sorted(entries.items()):
            info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o644 << 16
            package.writestr(info, data)
    report = {"file": str(destination), "bytes": destination.stat().st_size,
              "sha256": hashlib.sha256(destination.read_bytes()).hexdigest(), "abi": "arm64-v8a",
              "minSdk": 30, "pageSize": 16384, "dependencySha256": actual,
              "fileHashes": len(manifest["files"]),
              "entries": [{"path": name, "bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()}
                          for name, data in sorted(entries.items())]}
    (output / "build-report.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({key: report[key] for key in ("file", "bytes", "sha256")}, ensure_ascii=False))

if __name__ == "__main__":
    main()
