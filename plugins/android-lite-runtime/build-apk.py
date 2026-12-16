# SPDX-License-Identifier: GPL-3.0-only
"""Offline build and verification of the separately installed ARM64 companion."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import runpy
import subprocess
import sys
from tempfile import TemporaryDirectory
import xml.etree.ElementTree as ET
from zipfile import ZipFile, ZIP_DEFLATED, ZIP_STORED

from native_sources import ROOT, REV, sources_hash, upstream_files


def require(condition, message):
    if not condition:
        sys.exit(message)


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def run(*cmd, **kwargs):
    subprocess.run(cmd, check=True, **kwargs)


def native_inputs(args, lab, repo):
    manifest = lab / "native-manifest.json"
    dist = lab / "dist/lib/arm64-v8a"
    metadata = json.loads(manifest.read_text(encoding="utf-8")) if manifest.exists() else {}
    if args.rebuild_native or metadata.get("commit") != REV or metadata.get("sourcesSha256") != sources_hash(repo):
        run(sys.executable, "-B", ROOT / "build-native.py", "--lab", lab, "--source", repo,
            "--ndk", args.sdk / "ndk/28.2.13676358")
        metadata = json.loads(manifest.read_text(encoding="utf-8"))
    expected = {"lib" + n + ".so" for n in (
        "tawcroot", "binderd", "vine_runtime", "vine_helper", "vine_wl", "vine_pulse",
        "vine_hal_service", "vine_vold_shim", "vine_lmkd", "vine_gralloc")}
    files = {row["name"]: row["sha256"] for row in metadata["files"]}
    require(set(files) == expected, "Incorrect native set; rerun with -RebuildNative")
    for name, digest in files.items():
        require(sha(dist / name) == digest, "Stale or damaged " + name + "; rerun with -RebuildNative")
    return [dist / name for name in sorted(files)]


def gpu_inputs(lab, sdk):
    stage = lab / "gpu-out"
    manifest = stage / "manifest.json"
    pins = runpy.run_path(str(ROOT / "build-gpu.py"))
    if not manifest.exists():
        run(sys.executable, "-B", ROOT / "build-gpu.py", "--lab", lab,
            "--ndk", sdk / "ndk/28.2.13676358")
    meta = json.loads(manifest.read_text(encoding="utf-8"))
    require(meta["commit"] == pins["RELEASE"] and meta["apkSha256"] == pins["APK_SHA"],
            "Stale GPU dependencies. Rerun build-gpu.py")
    require(meta["sourceSha256"] == sha(ROOT / "lite_gpu.cpp") and
            meta["buildSha256"] == sha(ROOT / "build-gpu.py"), "Stale GPU bridge. Rerun build-gpu.py")
    files = {row["name"]: row["sha256"] for row in meta["files"]}
    require(len(files) == len(meta["files"]) and set(files) == set(pins["LIBS"]) | {"liblite_gpu.so"},
            "Unexpected GPU library set")
    verified = dict(pins["LIBS"])
    if "ahbImport" in meta:
        spec = meta["ahbImport"]
        settings = runpy.run_path(str(ROOT / "build-gfxstream.py"))
        require(spec["archive"] == settings["ARCHIVE"] and spec["commit"] == settings["REV"] and
                spec["script"] == sha(ROOT / "build-gfxstream.py") and
                spec["patch"] == sha(ROOT / "gfxstream-ahb.inc"), "Stale AHB renderer")
        verified["libgfxstream_backend.so"] = spec["sha256"]
    libs = []
    for name, digest in sorted(files.items()):
        f = stage / "lib/arm64-v8a" / name
        require(sha(f) == digest == verified.get(name, digest), "Damaged GPU library " + name)
        libs.append(f)
    return libs, manifest


def source_archive(dest, repo, java, gpu_manifest=None):
    local = ["build-apk.ps1", "build-apk.py", "build-native.py", "build-rom.py", "native_sources.py", "rootless-main.cpp",
             "AndroidManifest.xml", "LICENSE", "LICENSE.MIT", "README.md", "build-gpu.py", "lite_gpu.cpp", "GPU.md",
             "build-gfxstream.py", "gfxstream-ahb.inc", "prepare-embedded.py", "embedded_gpu.py",
             *(f"guest/{src.name}" for src in sorted((ROOT / "guest").glob("Guest*Settings.java")))]
    with ZipFile(dest, "w", compression=ZIP_DEFLATED) as z:
        for f in [*(ROOT / name for name in local), *java]:
            z.write(f, f.relative_to(ROOT).as_posix())
        for f in upstream_files(repo):
            z.write(f, "wayondroid/" + f.relative_to(repo).as_posix())
        if gpu_manifest:
            z.write(gpu_manifest, "gpu-manifest.json")
            meta = json.loads(gpu_manifest.read_text(encoding="utf-8"))
            if "ahbImport" in meta:
                src = gpu_manifest.parent / "gfxstream-source.zip"
                if not src.exists():
                    src = ROOT / src.name
                require(sha(src) == meta["ahbImport"]["archive"], "Missing gfxstream source archive")
                z.write(src, src.name, ZIP_STORED)
            for pattern in ["gpu/kumquat/Cargo.toml", "gpu/kumquat/src/main.rs", "scripts/lib/deps.sh",
                            "scripts/gpu/*.sh", "deps/deps.list", "deps/*-patches/*/*.patch"]:
                matches = sorted(repo.glob(pattern))
                require(matches, "Missing upstream GPU source " + pattern)
                for f in matches:
                    z.write(f, "wayondroid/" + f.relative_to(repo).as_posix())


def build(args, tmp):
    lab = args.lab.resolve()
    repo = args.source.resolve()
    require((repo / "tawcroot/build.sh").exists(), f"Provide Wayondroid {REV} with -Upstream or use source ZIP")
    require(args.keystore.is_file(), "Existing local debug keystore required")
    require('JAVA_VERSION="17.' in (args.jdk / "release").read_text(), "Use JDK 17")
    sdk = args.sdk / "build-tools/36.0.0"
    android = args.sdk / "platforms/android-35/android.jar"
    java, javac, jar = [args.jdk / "bin" / (t + ".exe") for t in ("java", "javac", "jar")]
    android_manifest = ROOT / "AndroidManifest.xml"
    doc = ET.parse(android_manifest).getroot()
    ns = "{http://schemas.android.com/apk/res/android}"
    min_sdk = doc.find("uses-sdk").attrib[ns + "minSdkVersion"]
    require(int(min_sdk) >= 29, "ARM64 native runtime requires minSdk 29")
    require(doc.find("application").attrib.get(ns + "extractNativeLibs") == "true", "Native tools must be extracted")
    name = "AIjsPro-AndroidLite-" + str(int(doc.attrib[ns + "versionCode"]))
    apk = tmp / (name + ".apk")
    src_zip = tmp / (name + "-source.zip")
    libs = native_inputs(args, lab, repo)
    gpu_manifest = None
    if args.gpu:
        gpu_libs, gpu_manifest = gpu_inputs(lab, args.sdk)
        libs.extend(gpu_libs)
    src = sorted((ROOT / "src").rglob("*.java"))
    classes = tmp / "classes"
    classes.mkdir()
    app_jar = tmp / "application.jar"
    unsigned = tmp / "resources.apk"
    aligned = tmp / "aligned.apk"

    run(sdk / "aapt2.exe", "link", "-I", android, "--manifest", android_manifest, "-o", unsigned)
    run(javac, "-encoding", "UTF-8", "-proc:none", "-source", "8", "-target", "8",
        "-bootclasspath", android, "-classpath", sdk / "core-lambda-stubs.jar", "-d", classes, *src)
    for entry in doc.find("application"):
        if entry.tag in {"provider", "service", "activity", "receiver"}:
            cname = entry.attrib[ns + "name"]
            if cname.startswith("."):
                cname = doc.attrib["package"] + cname
            require((classes / (cname.replace(".", "/") + ".class")).exists(), "Manifest class missing: " + cname)
    run(jar, "--create", "--file", app_jar, "-C", classes, ".")
    run(java, "-cp", sdk / "lib/d8.jar", "com.android.tools.r8.D8",
        "--min-api", min_sdk, "--lib", android, "--output", tmp, app_jar)
    # Match the app's :app:dexAndroidLiteRegion. Keep the guest helper off the host classpath.
    region = tmp / "guest-region"
    region.mkdir()
    run(javac, "-encoding", "UTF-8", "-proc:none", "-source", "8", "-target", "8",
        "-classpath", android, "-d", region, *sorted((ROOT / "guest").glob("Guest*Settings.java")))
    run(java, "-cp", sdk / "lib/d8.jar", "com.android.tools.r8.D8",
        "--min-api", "33", "--lib", android, "--output", region,
        *sorted(region.rglob("*.class")))
    with ZipFile(unsigned, "a") as z:
        z.write(region / "classes.dex", "assets/android-lite/region/classes.dex", ZIP_DEFLATED)
        for dex in sorted(tmp.glob("classes*.dex")):
            z.write(dex, dex.name, ZIP_STORED)
        for lib in libs:
            z.write(lib, "lib/arm64-v8a/" + lib.name, ZIP_STORED)
        for f in ["LICENSE", "LICENSE.MIT", "README.md"]:
            z.write(ROOT / f, "assets/licenses/android-lite/" + f, ZIP_DEFLATED)
        if gpu_manifest:
            z.write(ROOT / "GPU.md", "assets/licenses/android-lite/GPU.md", ZIP_DEFLATED)
            z.write(gpu_manifest, "assets/licenses/android-lite/gpu-manifest.json", ZIP_DEFLATED)

    run(sdk / "zipalign.exe", "-P", "16", "4", unsigned, aligned)
    signer = [java, "-jar", sdk / "lib/apksigner.jar"]
    # Use the existing local Android debug identity. Never generate or bundle a private key.
    password = os.environ.get("ANDROID_DEBUG_STORE_PASSWORD", "android")
    run(*signer, "sign", "--ks", args.keystore, "--ks-key-alias", "androiddebugkey",
        "--ks-pass", "stdin", "--v4-signing-enabled", "false", "--out", apk, aligned,
        input=(password + "\n").encode())
    run(*signer, "verify", "--verbose", "--print-certs", apk)
    run(sdk / "zipalign.exe", "-c", "-P", "16", "4", apk)
    with ZipFile(apk) as z:
        require(z.testzip() is None and "classes.dex" in z.namelist(), "Broken APK")
        for lib in libs:
            require(z.read("lib/arm64-v8a/" + lib.name) == lib.read_bytes(), "Invalid APK payload")
    source_archive(src_zip, repo, src, gpu_manifest)
    for f in [src_zip, apk]:
        print(f.name, f.stat().st_size, sha(f))
        os.replace(f, lab / f.name)


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    for option in ["lab", "sdk", "jdk", "source", "keystore"]:
        p.add_argument("--" + option, type=Path, required=True)
    p.add_argument("--rebuild-native", action="store_true")
    p.add_argument("--gpu", action="store_true", default=os.getenv("AIJS_LITE_GPU") == "1")
    options = p.parse_args()
    options.lab.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(dir=options.lab.resolve(), prefix="apk-build-") as folder:
        build(options, Path(folder))

