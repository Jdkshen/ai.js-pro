#!/usr/bin/env python3
"""Flatten the exact upstream Gradle 8.9 distribution into a ToolchainStore ZIP."""
import argparse
import hashlib
import json
from pathlib import Path, PurePosixPath
import shutil
import stat
import zipfile

UPSTREAM_SHA256 = "d725d707bfabd4dfdc958c624003b3c80accc03f7037b5122c4b1d0ef15cecab"
UPSTREAM_URL = "https://services.gradle.org/distributions/gradle-8.9-bin.zip"
SOURCE_URL = "https://github.com/gradle/gradle/tree/d536ef36a19186ccc596d8817123e5445f30fef8"
ZIP_NAME = "android-gradle-8.9-arm64-r1.zip"
LICENSE = "Apache-2.0 and upstream third-party license/notice terms retained in the distribution"


def digest(path):
    with path.open("rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()


def json_bytes(value):
    return (json.dumps(value, ensure_ascii=False, indent=2) + "\n").encode("utf-8")


def output_info(name, executable=False):
    info = zipfile.ZipInfo(name, (2026, 12, 8, 0, 0, 0))
    info.create_system = 3
    info.external_attr = ((stat.S_IFREG | (0o755 if executable else 0o644)) << 16)
    info.compress_type = zipfile.ZIP_DEFLATED
    return info


def main():
    parser = argparse.ArgumentParser(
        description=__doc__,
        epilog=f"Download the original distribution from {UPSTREAM_URL}. This command uses local inputs.",
    )
    parser.add_argument("gradle_zip", type=Path, help="Local copy of the official Gradle 8.9 binary ZIP")
    parser.add_argument("output_dir", type=Path, help="Directory for the component ZIP and version manifests")
    args = parser.parse_args()
    if digest(args.gradle_zip) != UPSTREAM_SHA256:
        raise SystemExit("Gradle upstream checksum did not match the official release")

    args.output_dir.mkdir(parents=True, exist_ok=True)
    output = args.output_dir / ZIP_NAME
    names = set()
    provenance = {
        "component": "android-gradle",
        "upstreamDistribution": UPSTREAM_URL,
        "upstreamDistributionSha256": UPSTREAM_SHA256,
        "checksumReference": "https://gradle.org/release-checksums/",
        "source": SOURCE_URL,
        "license": LICENSE,
        "packaging": "Remove only the gradle-8.9 parent directory; Gradle files retain original bytes.",
        "runtime": "Android ARM64 via a separately installed JDK. Native Gradle services may require disabling on Bionic.",
    }
    with zipfile.ZipFile(args.gradle_zip) as upstream, zipfile.ZipFile(output, "w") as archive:
        for entry in sorted(upstream.infolist(), key=lambda x: x.filename):
            if entry.is_dir():
                continue
            path = PurePosixPath(entry.filename)
            mode = entry.external_attr >> 16
            if path.parts[0] != "gradle-8.9" or path.is_absolute() or ".." in path.parts or stat.S_ISLNK(mode):
                raise SystemExit(f"Invalid upstream member: {entry.filename}")
            name = path.relative_to("gradle-8.9").as_posix()
            if name.casefold() in names or "\\" in name:
                raise SystemExit(f"Ambiguous upstream member: {name}")
            names.add(name.casefold())
            info = output_info(name, name == "bin/gradle")
            with upstream.open(entry) as source, archive.open(info, "w") as destination:
                shutil.copyfileobj(source, destination)
        archive.writestr(output_info("AIJS-COMPONENT-PROVENANCE.json"), json_bytes(provenance))
        archive.writestr(output_info("aijs-distribution.properties"),
                         f"distributionUrl={UPSTREAM_URL}\n"
                         f"distributionSha256Sum={UPSTREAM_SHA256}\n")

    required = {"license", "notice", "bin/gradle", "lib/gradle-launcher-8.9.jar"}
    if not required <= names:
        raise SystemExit(f"Gradle archive missing required members: {sorted(required - names)}")
    with zipfile.ZipFile(output) as archive:
        invalid = archive.testzip()
        if invalid:
            raise SystemExit(f"Gradle component ZIP member failed CRC verification: {invalid}")
        size = sum(entry.file_size for entry in archive.infolist())
    manifest = {
        "schemaVersion": 1,
        "id": "android-gradle",
        "version": "8.9-r1",
        "abi": "arm64-v8a",
        "minSdk": 26,
        "url": ZIP_NAME,
        "size": output.stat().st_size,
        "sha256": digest(output),
        "unpackedSize": size,
        "executables": ["bin/gradle"],
        "license": LICENSE,
        "source": SOURCE_URL,
        "upstreamSha256": UPSTREAM_SHA256,
    }
    for name in ("android-gradle-8.9-arm64-r1.json", "android-gradle-arm64-v1.json"):
        (args.output_dir / name).write_bytes(json_bytes(manifest))
    print(json.dumps(manifest, indent=2))


if __name__ == "__main__":
    main()
