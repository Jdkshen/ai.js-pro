#!/usr/bin/env python3
"""Build the on-device Android SDK component from pinned upstream files."""

import argparse
import hashlib
import json
import posixpath
import tarfile
import zipfile
from pathlib import Path


PLATFORM_REVISION = "f40140c79226b1a491c5c76c12c532a3e688418e"
PLATFORM_SOURCE = f"https://android.googlesource.com/platform/prebuilts/fullsdk/platforms/+/{PLATFORM_REVISION}/android-35/"
BUILD_TOOLS_SOURCE = "https://github.com/AndroidIDEOfficial/androidide-tools/releases/download/v34.0.4/build-tools-34.0.4-aarch64.tar.xz"
BUILD_TOOLS_SHA256 = "4bbbdeee608ff8d3a2c1534d0a5270305a02b1f200403a536c75ac84c41e52fa"
AAPT2_SOURCE = "https://github.com/AndroidIDE-Dev/platform-tools/releases/download/v35.0.2/aapt2-arm64-v8a"
AAPT2_SHA256 = "db737b3bbee99dd8a9e56108cc05d032597874d3f8ac557a69f3c5de5efaf57f"
AAPT2_LICENSE_SHA256 = "0d1716de270c6546ca5ae74fb77e503068afb04d34b97af52da5b9bf8b540b4b"
PLATFORM_FILES = {
    "android.jar": "4566663c3876e022b4fa4ced8c8697c4ab1688267f090114fd92d027b32e619b",
    "build.prop": "b4debe8dc53774525faa78a6adadf907c55e4ea0c108d79bed51a590431add91",
    "core-for-system-modules.jar": "9208cb66ef635f9808f6f3aae0ee5d65a0154950683a75ece30b692b48575289",
    "framework.aidl": "732ec4d49719b7473549d2010d37380946b52bfc2600b5f7fcecf549017e88b2",
    "package.xml": "7bca67e2f0f7258856d6f7ff0aa1a883e67ec8cce2553dbaf56baa79876e657f",
    "sdk.properties": "c86105280c89b32babbf6ad5c70a98e43489f1dd69bb710179e93262f57daeeb",
    "source.properties": "2c3764446f335ad2cc44383a0360fe247620b7c774ec100d5087771ac8ed3b28",
}


def sha256(file):
    with file.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--platform-dir", type=Path, required=True)
    parser.add_argument("--build-tools-tar", type=Path, required=True)
    parser.add_argument("--aapt2", type=Path, required=True, help="AndroidIDE-Dev v35.0.2 aapt2-arm64-v8a")
    parser.add_argument("--aapt2-license", type=Path, required=True, help="LICENSE.txt from the v35.0.2 tag")
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    if sha256(args.build_tools_tar) != BUILD_TOOLS_SHA256:
        parser.error("AndroidIDE build-tools archive SHA-256 does not match")
    if sha256(args.aapt2) != AAPT2_SHA256 or sha256(args.aapt2_license) != AAPT2_LICENSE_SHA256:
        parser.error("AndroidIDE-Dev AAPT2 or its license SHA-256 does not match")
    args.output.mkdir(parents=True, exist_ok=True)
    archive = args.output / "android-sdk-35-34.0.4-arm64-r2.zip"
    entries = {}
    executables = []
    with tarfile.open(args.build_tools_tar, "r:xz") as source:
        for item in source.getmembers():
            name = item.name.removeprefix("./")
            if item.isdir():
                continue
            if (not item.isfile() or not name.startswith("build-tools/34.0.4/")
                    or name != posixpath.normpath(name) or name in entries):
                raise ValueError(f"Unsupported build-tools member: {item.name}")
            with source.extractfile(item) as data:
                entries[name] = data.read()
            if item.mode & 0o111:
                executables.append(name)
    # The original Build Tools binary cannot read API 35 resource values.
    aapt2_entry = "build-tools/34.0.4/aapt2"
    if aapt2_entry not in executables:
        raise ValueError("AndroidIDE build-tools archive is missing its AAPT2 executable")
    entries[aapt2_entry] = args.aapt2.read_bytes()
    entries["build-tools/34.0.4/AAPT2-LICENSE.txt"] = args.aapt2_license.read_bytes()
    for key, digest in PLATFORM_FILES.items():
        path = args.platform_dir / key
        if sha256(path) != digest:
            raise ValueError(f"AOSP platform SHA-256 mismatch: {key}")
        entries[f"platforms/android-35/{key}"] = path.read_bytes()
    provenance = {
        "platform": {"source": PLATFORM_SOURCE, "sha256": PLATFORM_FILES},
        "buildTools": {"source": BUILD_TOOLS_SOURCE, "sha256": BUILD_TOOLS_SHA256},
        "aapt2": {"source": AAPT2_SOURCE, "sha256": AAPT2_SHA256, "licenseSha256": AAPT2_LICENSE_SHA256},
        "notices": "Build-tools NOTICE.txt and license files are preserved. Platform package metadata is unchanged.",
    }
    entries["source-provenance.json"] = (json.dumps(provenance, indent=2) + "\n").encode()
    with zipfile.ZipFile(archive, "w") as output:
        for name, data in sorted(entries.items()):
            info = zipfile.ZipInfo(name, (2026, 1, 1, 0, 0, 0))
            info.create_system = 3
            info.external_attr = (0o100755 if name in executables else 0o100644) << 16
            info.compress_type = zipfile.ZIP_DEFLATED
            output.writestr(info, data)
    manifest = {
        "schemaVersion": 1,
        "id": "android-sdk",
        "version": "35.2",
        "abi": "arm64-v8a",
        "minSdk": 26,
        "url": archive.name,
        "size": archive.stat().st_size,
        "sha256": sha256(archive),
        "unpackedSize": sum(len(data) for data in entries.values()),
        "executables": sorted(executables),
        "license": "AOSP and AndroidIDE upstream notices included",
        "source": " + ".join((PLATFORM_SOURCE, BUILD_TOOLS_SOURCE, AAPT2_SOURCE)),
    }
    payload = json.dumps(manifest, indent=2) + "\n"
    (args.output / "android-sdk-arm64-v1.json").write_text(payload, encoding="utf-8")
    (args.output / "android-sdk-35.2-arm64.json").write_text(payload, encoding="utf-8")
    print(payload, end="")


if __name__ == "__main__":
    main()
