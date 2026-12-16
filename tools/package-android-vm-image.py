#!/usr/bin/env python3
"""Prepare the pinned LineageOS guest ZIP for a software-emulated Android host."""

import argparse
import hashlib
import json
import mmap
import shutil
import subprocess
import tempfile
import zipfile
from pathlib import Path


SOURCE_SHA256 = "a3f70a6fb2b354fe15a18daeaaeae55617d0436c5e4a1e40b710adf51fcc2480"
SYSTEM_DISK = "LineageOS_on_arm64.utm/Data/vda.qcow2"
GRUB_HEADER = b"# GRUB Environment Block\n"
NORMAL_SETTING = b"\nandroid_low_perf=0\n"
SOFTWARE_SETTING = b"\nandroid_low_perf=1\n"
SECTOR_SIZE = 512


def configure_disk(disk: Path) -> None:
    """Change one existing GRUB environment variable via the QCOW2 block layer."""
    disk = disk.resolve()
    with disk.open("rb") as source, mmap.mmap(source.fileno(), 0, access=mmap.ACCESS_READ) as image:
        position = image.find(NORMAL_SETTING)
        if position < 0 or image.find(NORMAL_SETTING, position + len(NORMAL_SETTING)) >= 0:
            raise ValueError("Expected exactly one LineageOS software-emulation setting")
        if GRUB_HEADER not in image[max(0, position - 1024):position]:
            raise ValueError("The setting was not in a GRUB environment block")

    mappings = json.loads(subprocess.check_output(
        ["qemu-img", "map", "-f", "qcow2", "--output=json", str(disk)], text=True,
    ))
    offsets = [entry["start"] + position - entry["offset"] for entry in mappings
               if entry.get("data") and not entry.get("compressed") and entry.get("depth") == 0
               and "offset" in entry and entry["offset"] <= position
               and position + len(NORMAL_SETTING) <= entry["offset"] + entry["length"]]
    if len(offsets) != 1:
        raise ValueError("Could not map the GRUB environment to a single guest disk sector")
    sector, within = divmod(offsets[0], SECTOR_SIZE)

    with tempfile.TemporaryDirectory(prefix="aijs-vm-grub-") as scratch:
        block = Path(scratch) / "sector"
        # qemu-img dd includes skipped input blocks in its count.
        read = ["qemu-img", "dd", "-f", "qcow2", "-O", "raw", f"if={disk}",
                f"of={block}", f"bs={SECTOR_SIZE}", f"skip={sector}", f"count={sector + 1}"]
        subprocess.run(read, check=True)
        existing = block.read_bytes()
        end = within + len(NORMAL_SETTING)
        if (len(existing) != SECTOR_SIZE or not existing.startswith(GRUB_HEADER)
                or existing[within:end] != NORMAL_SETTING):
            raise ValueError("The GRUB setting did not match the source sector")
        configured = existing[:within] + SOFTWARE_SETTING + existing[end:]
        block.write_bytes(configured)
        subprocess.run(["qemu-io", "-f", "qcow2", "-c",
                        f"write -q -s {block} {sector * SECTOR_SIZE} {SECTOR_SIZE}", str(disk)], check=True)
        block.unlink()
        subprocess.run(read, check=True)
        if block.read_bytes() != configured:
            raise ValueError("Could not verify the GRUB setting after writing")


def package(source: Path, output: Path) -> None:
    if output.exists():
        raise FileExistsError(output)
    with source.open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != SOURCE_SHA256:
            raise ValueError("Expected the original LineageOS ARM64 UTM ZIP from v2026.11.29")

    with tempfile.TemporaryDirectory(prefix="aijs-vm-image-", dir=output.parent) as scratch:
        disk = Path(scratch) / "vda.qcow2"
        prepared = Path(scratch) / "guest.zip"
        with zipfile.ZipFile(source) as original:
            with original.open(SYSTEM_DISK) as stream, disk.open("wb") as materialized:
                shutil.copyfileobj(stream, materialized, 1024 * 1024)
            configure_disk(disk)
            with zipfile.ZipFile(prepared, "w", zipfile.ZIP_DEFLATED, compresslevel=3) as archive:
                for entry in original.infolist():
                    if entry.filename == SYSTEM_DISK:
                        archive.write(disk, entry.filename)
                    elif entry.is_dir():
                        archive.mkdir(entry.filename)
                    else:
                        with original.open(entry) as stream, archive.open(entry.filename, "w") as target:
                            shutil.copyfileobj(stream, target, 1024 * 1024)
        prepared.rename(output)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path, help="Original v2026.11.29 ARM64 UTM ZIP")
    parser.add_argument("output", type=Path, help="New ZIP with the LineageOS software-emulation profile")
    options = parser.parse_args()
    package(options.source.resolve(), options.output.resolve())
