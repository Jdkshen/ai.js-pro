"""Rebuild the app's standalone arm64 virtual display pixel copier with Android NDK r28c."""
import argparse
import hashlib
import os
from pathlib import Path
import platform
import shutil
import subprocess
import tempfile


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ndk", type=Path,
                        default=os.environ.get("ANDROID_NDK_HOME", "C:/Android/ndk/28.2.13676358"))
    args = parser.parse_args()
    host = {"Windows": "windows", "Darwin": "darwin", "Linux": "linux"}[platform.system()]
    tools = args.ndk / "toolchains/llvm/prebuilt" / (host + "-x86_64") / "bin"
    suffix = ".exe" if host == "windows" else ""
    base = Path(__file__).resolve().parents[1] / "apps/app/src/main"
    output = base / "jniLibs/arm64-v8a/libaijs_vdpixels.so"
    with tempfile.TemporaryDirectory(prefix="aijs-vd-pixels-") as tmp:
        env = dict(os.environ, TEMP=tmp, TMP=tmp, TMPDIR=tmp)
        lib = Path(tmp) / output.name
        subprocess.run([
            tools / ("clang" + suffix), "--target=aarch64-linux-android26",
            "-std=c11", "-Wall", "-Wextra", "-Werror", "-O3", "-fPIC", "-fvisibility=hidden",
            "-fstack-protector-strong", "-D_FORTIFY_SOURCE=2", "-shared", "-Wl,-z,defs,-z,now,-z,relro",
            "-Wl,-z,max-page-size=16384", "-Wl,--build-id=sha1", "-Wl,-soname," + output.name,
            "-s", base / "cpp/vd_pixels.c", "-ljnigraphics", "-o", lib,
        ], env=env, check=True)
        info = subprocess.check_output([tools / ("llvm-readelf" + suffix), "-lWs", lib],
                                       env=env, text=True)
        loads = [line for line in info.splitlines() if line.lstrip().startswith("LOAD ")]
        if not loads or any(int(line.split()[-1], 0) < 16384 for line in loads):
            raise RuntimeError("ELF LOAD segments require 16 KiB alignment")
        for method in ("nativeCopy", "nativeMatches", "nativeMatchesRegion"):
            symbol = "Java_com_jdkshen_aijspro_vd_VdNativePixels_" + method
            if not any(line.split()[-1:] == [symbol] and "GLOBAL" in line and "UND" not in line
                       for line in info.splitlines()):
                raise RuntimeError(f"Missing JNI export: {symbol}")
        output.parent.mkdir(parents=True, exist_ok=True)
        if not output.is_file() or lib.read_bytes() != output.read_bytes():
            shutil.copyfile(lib, output)
        print(output, output.stat().st_size, hashlib.sha256(output.read_bytes()).hexdigest())


if __name__ == "__main__":
    main()
