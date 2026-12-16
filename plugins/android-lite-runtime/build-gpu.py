# SPDX-License-Identifier: GPL-3.0-only
"""Build the optional Android Lite GPU bridge outside the CPU-only build directories."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from tempfile import TemporaryDirectory
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parent
RELEASE = "a45f80b1aaa463d199c9056bb8dda7c01be5ece7"
URL = "https://api.github.com/repos/yoro1836/wayondroid/releases/assets/684003261"
APK_SHA = "785ad82a1b135e7b85419c17b5098337a1f339847d8a837749d03474bda7207e"
LIBS = {
    "libc++_shared.so": "cd61762848882a16c8244c964a6f396c0caa0b440588a210ce9cc4ab0e6d9f0c",
    "libgfxstream_backend.so": "88d0e759c70ba0fb1cf74813feea93dd214555001dd6d471e20814f377006139",
    "libvine_kumquat.so": "2b224cba1f90e29b1b1fa298b68b838f5a5b0b88c495450ebae2cca0cb822b61",
    "libvine_vk_gfxstream.so": "d2076f2d1d2e799ba1129d8e9e8c7d7a757e15023679a4ae43010f67fd56e59c",
}


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def require(ok, message):
    if not ok:
        raise RuntimeError(message)


def stage(path, tmp, download):
    if not path.exists():
        require(download, f"Missing {path}, supply --apk or use --download")
        dest = tmp / "upstream.apk"
        subprocess.run(["curl", "-fSL", "--proto", "=https", "--proto-redir", "=https",
                        "--retry", "2", "--connect-timeout", "12", "--max-time", "300",
                        "--max-filesize", "33379021", "-H", "Accept: application/octet-stream",
                        "-o", dest, URL], check=True)
        require(sha(dest) == APK_SHA, "Unexpected upstream artifact")
        os.link(dest, path)
    require(path.stat().st_size == 33379021 and sha(path) == APK_SHA, "Upstream APK hash mismatch")
    with ZipFile(path) as z:
        for name, expected in LIBS.items():
            data = z.read("lib/arm64-v8a/" + name)
            require(hashlib.sha256(data).hexdigest() == expected, "Unexpected library " + name)
            (tmp / name).write_bytes(data)


def build(args):
    out = args.lab.resolve() / "gpu-out"
    output = out / "lib/arm64-v8a"
    output.mkdir(parents=True, exist_ok=True)
    os_name = {"win32": "windows", "linux": "linux", "darwin": "darwin"}[sys.platform]
    suffix = ".exe" if sys.platform == "win32" else ""
    tools = args.ndk / "toolchains/llvm/prebuilt" / (os_name + "-x86_64") / "bin"
    compiler = tools / ("clang++" + suffix)
    readelf = tools / ("llvm-readelf" + suffix)
    bridge = "liblite_gpu.so"
    source = ROOT / "lite_gpu.cpp"
    with TemporaryDirectory(dir=out) as temp:
        tmp = Path(temp)
        stage(args.apk or out / "wayondroid-debug.apk", tmp, args.download)
        ahb = None
        if args.ahb:
            ahb = json.loads((out / "ahb.json").read_text(encoding="utf-8"))
            backend = out / "libgfxstream_ahb.so"
            require(ahb["script"] == sha(ROOT / "build-gfxstream.py") and
                    ahb["patch"] == sha(ROOT / "gfxstream-ahb.inc") and
                    ahb["sha256"] == sha(backend), "Stale AHB renderer. Run build-gfxstream.py first.")
            shutil.copyfile(backend, tmp / "libgfxstream_backend.so")
        subprocess.run([compiler, "--target=aarch64-linux-android29", "-std=c++17", "-O2", "-Wall",
                        "-Wextra", "-Werror", "-fPIC", "-fvisibility=hidden", "-shared", "-static-libstdc++",
                        "-Wl,--no-undefined,-z,relro,-z,now,-z,noexecstack,-z,max-page-size=16384",
                        "-Wl,--build-id=none,-soname," + bridge, "-s", source, "-landroid", "-lnativewindow",
                        "-lvulkan", "-o", tmp / bridge], check=True)
        files = []
        for name in [*LIBS, bridge]:
            lib = tmp / name
            headers = subprocess.check_output([readelf, "-Whld", lib], text=True)
            loads = [l.split()[-1] for l in headers.splitlines() if l.lstrip().startswith("LOAD ")]
            require("AArch64" in headers and loads and all(int(s, 16) >= 16384 for s in loads),
                    "Invalid ABI or segment alignment " + name)
            files.append({"name": name, "size": lib.stat().st_size, "sha256": sha(lib),
                          "needed": re.findall(r"Shared library: \[(.+?)\]", headers)})
        for row in files:
            os.replace(tmp / row["name"], output / row["name"])
            print(row["name"], row["size"], row["sha256"])
        manifest = {"commit": RELEASE, "asset": URL, "apkSha256": APK_SHA, "files": files,
                    "sourceSha256": sha(source), "buildSha256": sha(Path(__file__))}
        if ahb:
            manifest["ahbImport"] = ahb
        (tmp / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
        os.replace(tmp / "manifest.json", out / "manifest.json")


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--lab", type=Path, default=ROOT / "build")
    p.add_argument("--ndk", type=Path, default=os.getenv("ANDROID_NDK_HOME") or "C:/Android/ndk/28.2.13676358")
    p.add_argument("--apk", type=Path, help="Previously downloaded, hash-pinned upstream APK")
    p.add_argument("--download", action="store_true", help="Fetch missing upstream archive from GitHub")
    p.add_argument("--ahb", action="store_true", help="Use the backend rebuilt by build-gfxstream.py")
    build(p.parse_args())
