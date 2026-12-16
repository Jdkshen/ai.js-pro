# SPDX-License-Identifier: GPL-3.0-only
"""Build the optional ARM64 component, pin its hashes in the host and archive sources."""
import argparse
import hashlib
import json
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo
import runpy

from embedded_gpu import embedded_library
from native_sources import ROOT, REV


def stage(args):
    build = runpy.run_path(str(ROOT / "build-apk.py"))
    lab, repo = args.lab.resolve(), args.source.resolve()
    native = build["native_inputs"](args, lab, repo)
    gpu, provenance = build["gpu_inputs"](lab, args.sdk)
    payload = ROOT / "embedded"
    notices = payload / "assets/licenses/android-lite"
    notices.mkdir(parents=True, exist_ok=True)
    blobs = {f.name: f.read_bytes() for f in native}
    for f in gpu:
        name, blob = embedded_library(f)
        if name in blobs or name == "libc++_shared.so":
            raise ValueError("Host dependency collision: " + name)
        blobs[name] = blob
    if len(blobs) != 15 or "libc++_litevm.so" not in blobs:
        raise ValueError("Unexpected runtime library set")
    component = lab / "AIjsPro-AndroidLite-5.zip"
    with ZipFile(component, "w") as z:
        for name, blob in sorted(blobs.items()):
            info = ZipInfo(name, (2026, 1, 1, 0, 0, 0))
            info.create_system = 3
            info.external_attr = 0o100500 << 16
            z.writestr(info, blob, compress_type=ZIP_DEFLATED, compresslevel=9)
    print(component.name, component.stat().st_size, build["sha"](component))
    for name in ("LICENSE", "LICENSE.MIT", "GPU.md", "README.md"):
        (notices / name).write_bytes((ROOT / name).read_bytes())
    (notices / "gpu-manifest.json").write_bytes(provenance.read_bytes())
    metadata = json.loads((lab / "native-manifest.json").read_text("utf8"))
    lock = dict(version=5, size=component.stat().st_size, sha256=build['sha'](component), commit=REV, sourcesSha256=metadata["sourcesSha256"],
                files={n: hashlib.sha256(b).hexdigest() for n, b in blobs.items()})
    (notices / "embedded.json").write_text(json.dumps(lock, sort_keys=True, indent=2) + "\n", encoding="utf8")
    archive = lab / "AIjsPro-AndroidLite-5-source.zip"
    build["source_archive"](archive, repo, sorted((ROOT / "src").glob("*.java")), provenance)
    print("ARM64 runtime:", len(blobs), "verified libraries,", sum(map(len, blobs.values())), "bytes")
    print(archive, build["sha"](archive))


if __name__ == "__main__":
    cli = argparse.ArgumentParser()
    cli.add_argument("--lab", type=Path, required=True)
    cli.add_argument("--source", type=Path, required=True)
    cli.add_argument("--sdk", type=Path, required=True)
    cli.add_argument("--rebuild-native", action="store_true")
    stage(cli.parse_args())

