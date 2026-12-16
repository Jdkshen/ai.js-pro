#!/usr/bin/env python3
"""Build a desktop-compatible guest from the one verified dbg3 disk layout."""

import argparse
import hashlib
import os
from pathlib import Path
import tempfile
import zipfile


SOURCE_SHA256 = "71a1bfc7b8bf899a3aafeecfac9b350cb458e7a82e61ffe51da10f825dcde056"
SYSTEM_DISK = "LineageOS_on_arm64.utm/Data/vda.qcow2"
PAGE_OFFSET = 1954766848  # Physical byte offset in this specific uncompressed QCOW2 file.
PAGE_SIZE = 4096
EDIT = 135
BEFORE = "a08013ef88ad5e6f7b7ede62c57f7bcdeef794645282a9d77dd3b25b26d91ceb"
AFTER = "0260cc064996d2d9d30bf28053ea980ad7c810fa32f60122c58a8f672f97ea85"
CHUNK = 1024 * 1024
STAMP = (2026, 12, 15, 0, 0, 0)


def patch_page(page: bytes) -> bytes:
    # Keep the guest's slow-CPU timeouts, setup wizard and animation settings.
    if (len(page) != PAGE_SIZE or hashlib.sha256(page).hexdigest() != BEFORE
            or not page.startswith(b" setprop ro.config.low_ram true\n", EDIT)
            or b"\n    setprop ro.hw_timeout_multiplier 50\n" not in page):
        raise ValueError("Unexpected init.low_performance.rc page")
    result = page[:EDIT] + b"#" + page[EDIT + 1:]
    if hashlib.sha256(result).hexdigest() != AFTER:
        raise ValueError("Patched page hash mismatch")
    return result


def copy_member(src, dst, info: zipfile.ZipInfo) -> str:
    digest = hashlib.sha256()

    def emit(data):
        dst.write(data)
        digest.update(data)

    if info.filename == SYSTEM_DISK:
        left = PAGE_OFFSET
        while left:
            block = src.read(min(CHUNK, left))
            if not block:
                raise ValueError("Truncated dbg3 system disk")
            emit(block)
            left -= len(block)
        emit(patch_page(src.read(PAGE_SIZE)))
    while block := src.read(CHUNK):
        emit(block)
    return digest.hexdigest()


def verify(path: Path, expected: dict) -> None:
    with zipfile.ZipFile(path) as archive:
        if archive.namelist() != list(expected):
            raise ValueError("Unexpected ZIP entries")
        for info in archive.infolist():
            size, digest = expected[info.filename]
            if (info.file_size != size or info.date_time != STAMP or info.flag_bits & 8
                    or info.compress_type != zipfile.ZIP_DEFLATED):
                raise ValueError(f"Unexpected ZIP metadata for {info.filename}")
            with archive.open(info) as stream:
                if hashlib.file_digest(stream, "sha256").hexdigest() != digest:
                    raise ValueError(f"Readback mismatch for {info.filename}")


def package(source: Path, output: Path) -> str:
    if os.path.lexists(output):
        raise FileExistsError(output)
    with source.open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != SOURCE_SHA256:
            raise ValueError("Expected the original LineageOS-arm64-TCG-dbg3.zip")
        stream.seek(0)
        with zipfile.ZipFile(stream) as original, tempfile.TemporaryDirectory(
                prefix=".vm-desktop-", dir=output.parent) as scratch:
            names = original.namelist()
            if SYSTEM_DISK not in names or len(set(names)) != len(names):
                raise ValueError("Missing system disk or duplicate ZIP entry")
            pending = Path(scratch) / "guest.zip"
            expected = {}
            # A seekable ZIP writer puts sizes in local headers for ZipInputStream.
            with zipfile.ZipFile(pending, "w") as archive:
                for item in original.infolist():
                    info = zipfile.ZipInfo(item.filename, STAMP)
                    info.create_system = 3
                    info.external_attr = item.external_attr
                    info.compress_type = zipfile.ZIP_DEFLATED
                    if hasattr(info, "compress_level"):
                        info.compress_level = 3
                    else:
                        info._compresslevel = 3  # Python 3.11 and 3.12
                    info.file_size = item.file_size
                    with original.open(item) as src, archive.open(info, "w") as dst:
                        expected[item.filename] = (item.file_size, copy_member(src, dst, item))
            verify(pending, expected)
            with pending.open("rb") as check:
                sha256 = hashlib.file_digest(check, "sha256").hexdigest()
            # Same volume, atomic publication. A concurrent creator must win.
            os.link(pending, output)
            return sha256


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    digest = package(args.source, args.output)
    print(f"{args.output}  {args.output.stat().st_size} bytes  SHA-256 {digest}")
