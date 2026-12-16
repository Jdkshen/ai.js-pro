# SPDX-License-Identifier: GPL-3.0-only
"""Repack two pinned, unmodified Waydroid OTA images into the Android Lite VROM."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
from zipfile import BadZipFile, ZipFile, ZipInfo, ZIP_DEFLATED


ROOT = Path(__file__).resolve().parent
NAME = "android13-arm64-1.vrom"
REFERENCE = (955243114, "ee227c9fdd17e4f4426e373c98e3fd0da8f4fb642b3663a58db0d104005ece47")
# Entries were pinned from the Waydroid arm64_only OTA feeds (see README).
# Order is significant for both manifest.json and the ZIP central directory.
IMAGES = {
    "vendor.img": (
        "vendor/waydroid_arm64_only/lineage-20.0-20261022-MAINLINE-waydroid_arm64_only-vendor.zip",
        77356908, "b634f6376cd20accfa835a78381e16f076057f8ca9a538a17282f25af04b44cc",
        235610112, "629befa189a36fc82d35723efcc00b01e01cfee08e9f3d09872c063855863ad1",
    ),
    "system.img": (
        "system/lineage/waydroid_arm64_only/lineage-20.0-20260927-VANILLA-waydroid_arm64_only-system.zip",
        733009660, "a7806741ea8ca5be917d0c66b031d97a60abb7a95031ca5b35c40620b6273ccd",
        1633239040, "890bb709c06c68e95f7d35809996f3142bac67db741fc824b5f8617b0f5c13dd",
    ),
}
MANIFEST = {
    "kind": "waydroid", "displayName": "Waydroid LineageOS 20", "androidVersion": "13",
    "apiLevel": 33, "description": "", "supportedAbis": ["arm64-v8a"],
    "sha256": {name: pin[4] for name, pin in IMAGES.items()},
}


def require(ok, message):
    if not ok:
        raise ValueError(message)


def digest(source, dest=None):
    h = hashlib.sha256()
    while chunk := source.read(1024 * 1024):
        h.update(chunk)
        if dest is not None:
            dest.write(chunk)
    return h.hexdigest()


def check_archive(path, size, checksum):
    require(path.stat().st_size == size, f"Incorrect byte count: {path}")
    with path.open("rb") as source:
        require(digest(source) == checksum, f"OTA ZIP SHA-256 mismatch: {path}")


def archive(cache, pin, download):
    relative, size, checksum, _, _ = pin
    path = cache / Path(relative).name
    if path.exists():
        check_archive(path, size, checksum)
    else:
        require(download, f"Missing {path}. Supply both OTA ZIPs or use --download.")
        cache.mkdir(exist_ok=True, parents=True)
        url = "https://sourceforge.net/projects/waydroid/files/images/" + relative + "/download"
        with TemporaryDirectory(dir=cache) as tmp:
            part = Path(tmp) / path.name
            subprocess.run(["curl", "-fSL", "--proto", "=https", "--proto-redir", "=https",
                            "--retry", "3", "--connect-timeout", "20", "--max-time", "1800",
                            "--max-filesize", str(size), "--output", part, url], check=True)
            check_archive(part, size, checksum)
            os.link(part, path)  # Publish only verified files. Never replace an existing cache entry.
    return path


def image(z, name, dest=None):
    _, _, _, size, checksum = IMAGES[name]
    require(z.getinfo(name).file_size == size, f"Wrong size for {name}")
    with z.open(name) as source:
        require(digest(source, dest) == checksum, f"Image SHA-256 mismatch: {name}")
    print(name, size, checksum, flush=True)


def entry(name):
    info = ZipInfo(name, (1980, 1, 1, 0, 0, 0))
    info.create_system = 0
    info.external_attr = 0o600 << 16
    info.compress_type = ZIP_DEFLATED
    if hasattr(info, "compress_level"):
        info.compress_level = 1
    else:  # Python 3.9–3.12
        info._compresslevel = 1
    return info


def verify(path, exact):
    with ZipFile(path) as z:
        require(z.namelist() == ["manifest.json", *IMAGES], "Unexpected VROM entries")
        require(z.getinfo("manifest.json").file_size < 4096, "Unexpected manifest size")
        require(json.loads(z.read("manifest.json")) == MANIFEST, "Unexpected VROM manifest")
        for name in IMAGES:
            image(z, name)
    with path.open("rb") as f:
        result = (path.stat().st_size, digest(f))
    print(path.name, *result, flush=True)
    if result == REFERENCE:
        print("Exact reference VROM match.")
    else:
        message = "Manifest and both images match, but container bytes differ from the reference VROM."
        require(not exact, message)
        print(message)


def build(cache, out, download, exact):
    require(not out.exists(), f"{out} already exists. Use --verify or choose another --out.")
    sources = {name: archive(cache, pin, download) for name, pin in IMAGES.items()}
    out.parent.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(dir=out.parent) as tmp:
        part = Path(tmp) / out.name
        with ZipFile(part, "x") as dest:
            dest.writestr(entry("manifest.json"), json.dumps(MANIFEST, indent=2) + "\n")
            for name, path in sources.items():
                with ZipFile(path) as z:
                    require(z.namelist() == [name], f"Unexpected OTA ZIP contents: {path}")
                    with dest.open(entry(name), "w") as target:
                        image(z, name, target)
        verify(part, exact)
        os.link(part, out)  # Same-volume atomic publication without replacing an existing VROM.
    print("Created", out)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache", type=Path, default=ROOT / "build/rom-data")
    parser.add_argument("--out", type=Path, default=ROOT / "build" / NAME)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--download", action="store_true", help="Fetch missing pinned ZIPs via curl.")
    mode.add_argument("--verify", type=Path, help="Verify an existing VROM offline, without writing.")
    parser.add_argument("--exact", action="store_true", help="Also require the reference container hash.")
    args = parser.parse_args()
    try:
        if args.verify:
            verify(args.verify, args.exact)
        else:
            build(args.cache, args.out, args.download, args.exact)
    except (OSError, ValueError, BadZipFile, subprocess.CalledProcessError) as error:
        parser.exit(1, f"ROM error: {error}\n")
