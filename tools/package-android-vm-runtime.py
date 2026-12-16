#!/usr/bin/env python3
"""Prepare the optional ARM64 Android VM runtime for an AI.js Pro APK."""

import argparse
import bz2
import hashlib
import shutil
import tempfile
import urllib.request
import zipfile
from pathlib import Path


PODROID_TAG = "v1.3.0"
PODROID_APK = f"Podroid-{PODROID_TAG}-release.apk"
PODROID_URL = f"https://github.com/ExTV/Podroid/releases/download/{PODROID_TAG}/{PODROID_APK}"
PODROID_SHA256 = "705d7f400e32d8e0b0f49b52c97dc25cd20bc8719bcecc1d24eb070b4456d6a3"
PODROID_SRC = f"https://raw.githubusercontent.com/ExTV/Podroid/{PODROID_TAG}"
QEMU_SRC = "https://raw.githubusercontent.com/qemu/qemu/v11.1.2"
NATIVE_LIBRARIES = (
    "libqemu-system-aarch64.so",
    "libslirp.so",
    "libpodroid-launcher.so",
)


def verify(path: Path, expected_sha256: str) -> None:
    with path.open("rb") as source:
        actual_sha256 = hashlib.file_digest(source, "sha256").hexdigest()
    if actual_sha256 != expected_sha256:
        raise ValueError(f"SHA-256 mismatch for {path.name}: {actual_sha256}")


def download(url: str, path: Path, sha256: str) -> None:
    with urllib.request.urlopen(url, timeout=120) as source, path.open("wb") as output:
        shutil.copyfileobj(source, output)
    verify(path, sha256)


def copy_entry(apk: zipfile.ZipFile, name: str, path: Path) -> None:
    with apk.open(name) as source, path.open("wb") as output:
        shutil.copyfileobj(source, output)


def prepare_runtime(destination: Path, podroid_apk: Path | None) -> None:
    destination.parent.mkdir(parents=True, exist_ok=True)
    if destination.exists():
        raise FileExistsError(f"Runtime output already exists: {destination}")

    with tempfile.TemporaryDirectory(prefix="aijs-android-vm-", dir=destination.parent) as temp:
        staging = Path(temp)
        runtime = staging / "runtime"
        assets = runtime / "assets/android-vm"
        native = runtime / "jniLibs/arm64-v8a"
        assets.mkdir(parents=True)
        native.mkdir(parents=True)

        if podroid_apk is None:
            podroid_apk = staging / PODROID_APK
            download(PODROID_URL, podroid_apk, PODROID_SHA256)
        else:
            verify(podroid_apk, PODROID_SHA256)

        with zipfile.ZipFile(podroid_apk) as apk:
            for name in NATIVE_LIBRARIES:
                copy_entry(apk, f"lib/arm64-v8a/{name}", native / name)
            copy_entry(apk, "assets/qemu/efi-virtio.rom", assets / "efi-virtio.rom")

        firmware = staging / "edk2-aarch64-code.fd.bz2"
        download(
            f"{QEMU_SRC}/pc-bios/{firmware.name}", firmware,
            "c023444108b7a132fdebf70c4765cd2dd9af2a9ff7d001a743aaabe87c20a458",
        )
        firmware_output = assets / "AAVMF_CODE.fd"
        with bz2.open(firmware, "rb") as source, firmware_output.open("wb") as output:
            shutil.copyfileobj(source, output)
        verify(firmware_output, "47765fe344818cbc464b1c14ae658fb4b854f5c2ceffa982411731eb4865594d")

        download(
            f"{PODROID_SRC}/LICENSE", assets / "podroid-license.txt",
            "364c6e29429caf00138533eca3c95b5a16ec5004215e61725c62c860503b8395",
        )
        download(
            f"{QEMU_SRC}/COPYING", assets / "qemu-copying.txt",
            "dd3ce02338c3a48abb6ba59b48809f7108a8bd242cb0cc8be90daafa30707c28",
        )
        download(
            f"{QEMU_SRC}/pc-bios/edk2-licenses.txt", assets / "edk2-licenses.txt",
            "1ddeaed2e7d2e9ecb960bdfc1b8ee45387aff70d056d985d145949af3951657c",
        )
        (assets / "sources.txt").write_text(
            "Podroid v1.3.0 provides the standalone QEMU executable and runtime binaries.\n"
            f"{PODROID_URL}\nhttps://github.com/ExTV/Podroid/tree/{PODROID_TAG}\n"
            f"{PODROID_SRC}/Dockerfile\nhttps://download.qemu.org/qemu-11.1.2.tar.xz\n"
            "The QEMU 11.1.2 distribution provides the EDK II firmware.\n"
            "https://github.com/qemu/qemu/tree/v11.1.2/roms/edk2\n",
            encoding="utf-8",
        )
        runtime.rename(destination)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True, help="New directory for -PandroidVmRuntimeDir")
    parser.add_argument("--podroid-apk", type=Path, help="Use an existing official Podroid v1.3.0 APK")
    args = parser.parse_args()
    destination = args.output.resolve()
    prepare_runtime(destination, args.podroid_apk)
    print(f"Prepared the Android VM runtime at {destination}")


if __name__ == "__main__":
    main()
