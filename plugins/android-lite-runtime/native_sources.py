# SPDX-License-Identifier: GPL-3.0-only
"""Only production sources linked into this companion, plus required headers/notices."""
import hashlib
from pathlib import Path

ROOT = Path(__file__).resolve().parent
REV = "99f64b19a62500f03ee3b82175fe06ebcf54299c"


def upstream_files(repo):
    yield repo / "LICENSE"
    yield repo / "tawcroot/LICENSE.MIT"
    yield repo / "tawcroot/build.sh"
    yield repo / "rom/hwc/vinefb_writer.h"
    cpp = repo / "app/src/main/cpp"
    yield cpp / "vine_runtime.cpp"
    for part in ["line_server", "rootless_server"]:
        for ext in [".h", ".cpp"]:
            yield cpp / "helper" / (part + ext)
    for tree in [repo / "tawcroot" / d for d in ["src", "include", "binderd"]] + [
            cpp / d for d in ["audio", "diagnostics", "display", "rootless", "utils"]]:
        for f in sorted(tree.rglob("*")):
            if f.is_file() and f.suffix in {".c", ".cpp", ".h", ".hpp", ".S", ".inc"}:
                yield f


def sources_hash(repo):
    digest = hashlib.sha256()
    for f in [ROOT / "build-native.py", ROOT / "rootless-main.cpp", ROOT / "native_sources.py", *upstream_files(repo)]:
        name = f.relative_to(repo).as_posix() if f.is_relative_to(repo) else f.name
        digest.update(name.encode("utf-8") + b"\0")
        digest.update(hashlib.sha256(f.read_bytes().replace(b"\r\n", b"\n")).digest())
    return digest.hexdigest()

