#!/usr/bin/env python3
"""Build the own-display file component offline using javac and Android D8."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import zipfile


ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "tools/components/own-display"
DEX_NAME = "dex/classes.dex"


def sdk_directory():
    properties = ROOT / "local.properties"
    if properties.is_file():
        for line in properties.read_text(encoding="utf-8-sig").splitlines():
            key, _, value = line.partition("=")
            if key.strip() == "sdk.dir" and value.strip():
                return Path(value.strip().replace("\\:", ":").replace("\\\\", "\\"))
    return os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")


def build(args):
    exe = ".exe" if os.name == "nt" else ""
    sdk = args.sdk or sdk_directory()
    if not sdk:
        raise SystemExit("Set sdk.dir in local.properties or pass --sdk <Android SDK>.")
    sdk = Path(sdk).resolve()
    jdk = args.jdk or os.environ.get("JAVA_HOME")
    if not jdk:
        compiler = shutil.which("javac")
        if not compiler:
            raise SystemExit("Set JAVA_HOME or pass --jdk <JDK 17>.")
        jdk = Path(compiler).resolve().parents[1]
    java_bin = Path(jdk).resolve() / "bin"
    javac = java_bin / ("javac" + exe)
    java = java_bin / ("java" + exe)
    platform = sdk / "platforms" / ("android-" + str(args.compile_sdk)) / "android.jar"
    d8 = sdk / "build-tools" / args.build_tools / "lib/d8.jar"
    for tool in (javac, java, platform, d8):
        if not tool.is_file():
            raise SystemExit("Missing build input: " + str(tool))

    manifest = json.loads((SOURCE / "component.json").read_text(encoding="utf-8"))
    sources = sorted((SOURCE / "src/main/java").rglob("*.java"))
    if not sources:
        raise SystemExit("No own-display Java sources found.")
    output = args.out_dir.resolve()
    output.mkdir(parents=True, exist_ok=True)
    destination = output / ("own-display-" + manifest["version"] + ".zip")
    with tempfile.TemporaryDirectory(prefix=".own-display-", dir=output) as work:
        classes = Path(work) / "classes"
        dex = Path(work) / "dex"
        classes.mkdir()
        dex.mkdir()
        subprocess.run([javac, "--release", "8", "-encoding", "UTF-8", "-proc:none",
                        "-classpath", platform, "-d", classes, *sources], check=True)
        entry = manifest["entry"]
        if entry["dex"] != DEX_NAME or not (classes / (entry["class"].replace(".", "/") + ".class")).is_file():
            raise SystemExit("own-display entry does not match the compiled classes.")
        subprocess.run([java, "-cp", d8, "com.android.tools.r8.D8", "--release",
                        "--min-api", str(manifest["minSdk"]), "--lib", platform, "--output", dex,
                        *sorted(classes.rglob("*.class"))], check=True)
        if list(dex.glob("*.dex")) != [dex / "classes.dex"]:
            raise SystemExit("own-display must produce exactly one classes.dex.")

        payload = (dex / "classes.dex").read_bytes()
        manifest["files"] = {DEX_NAME: hashlib.sha256(payload).hexdigest()}
        declaration = (json.dumps(manifest, ensure_ascii=False, indent=2) + "\n").encode("utf-8")
        # Fixed order, timestamp and POSIX file attributes keep repeat builds identical.
        archive = Path(work) / "component.zip"
        with zipfile.ZipFile(archive, "w") as package:
            for name, data in (("component.json", declaration), (DEX_NAME, payload)):
                info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
                info.create_system = 3
                info.external_attr = 0o100644 << 16
                package.writestr(info, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=9)
        data = archive.read_bytes()
        archive.replace(destination)
    return {"file": str(destination), "bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out-dir", type=Path, required=True, help="Directory for the component ZIP")
    parser.add_argument("--sdk", "--android-sdk", type=Path, help="Android SDK root")
    parser.add_argument("--jdk", type=Path, help="JDK 17 root (default: JAVA_HOME)")
    parser.add_argument("--compile-sdk", type=int, default=35)
    parser.add_argument("--build-tools", default="34.0.0")
    try:
        print(json.dumps(build(parser.parse_args())))
    except subprocess.CalledProcessError as error:
        raise SystemExit(f"{Path(error.cmd[0]).name} exited with code {error.returncode}") from error


if __name__ == "__main__":
    main()
