"""task-148 PoC: build the file-form component fixture (no APK, no gradle, no install).

Outputs (all under output/file-comp-poc-20261116/):
  classes/            javac output (.class) - used by the JVM verifier, not shipped
  dex/classes.dex     d8 output  - the component's dex
  component/classes.jar  jar containing classes.dex (alternative container; A/B vs raw .dex)
  native/libpoc.so    v1 JNI library (returns native-ok|v=1)
  native-v2/libpoc.so v2 JNI library (returns native-ok|v=2, same SONAME -> SONAME-reuse experiment)
  poc-component.zip       v1 component (component.json version 1.0.0)
  poc-component-v2.zip    v2 component (component.json version 1.0.1, libpoc.so v2)

Zip layout follows the v1 contract:
  component.json  dex/classes.dex  classes.jar  lib/<abi>/libpoc.so  assets/probe.txt
(READY is written by the loader at install time, not shipped in the zip.)

Usage:
  C:/Python314/python.exe -X utf8 tools/fixtures/file-component/build.py

Override toolchain paths with env JAVA_HOME / ANDROID_HOME / ANDROID_NDK_HOME.
"""
from pathlib import Path
import hashlib
import json
import os
import shutil
import subprocess
import sys
import zipfile

FIX = Path(__file__).resolve().parent
ROOT = FIX.parents[2]
OUT = ROOT / "output" / "file-comp-poc-20261116"

def _first_dir(candidates, marker):
    for candidate in candidates:
        if candidate and (Path(candidate) / marker).exists():
            return Path(candidate)
    for candidate in candidates:
        if candidate and Path(candidate).is_dir():
            return Path(candidate)
    return Path(candidates[0]) if candidates else None


def _resolve_android_home():
    candidates = []
    env = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if env:
        candidates.append(Path(env))
    props = ROOT / "local.properties"  # 仓库里 sdk.dir 才是权威（env 可能是别的机器留下的）
    if props.is_file():
        for line in props.read_text(encoding="utf-8").splitlines():
            if line.strip().startswith("sdk.dir="):
                candidates.append(Path(line.split("=", 1)[1].strip()))
    candidates.append(Path("C:/Android"))
    return _first_dir([c for c in candidates if c], "platforms")


def _resolve_ndk():
    candidates = []
    env = os.environ.get("ANDROID_NDK_HOME") or os.environ.get("ANDROID_NDK_ROOT")
    if env:
        candidates.append(Path(env))
    candidates.append(_resolve_android_home() / "ndk-r26d")
    sdk_ndk = _resolve_android_home() / "ndk"
    if sdk_ndk.is_dir():
        candidates.extend(sorted(p for p in sdk_ndk.iterdir() if p.is_dir()))
    return _first_dir([c for c in candidates if c], "toolchains")


def _resolve_java_home():
    candidates = []
    env = os.environ.get("JAVA_HOME")
    if env:
        candidates.append(Path(env))
    msc = Path("C:/Program Files/Microsoft")
    if msc.is_dir():
        candidates.extend(sorted((p for p in msc.iterdir() if p.is_dir() and p.name.startswith("jdk-17")), reverse=True))
    candidates.append(Path("C:/Program Files/Microsoft/jdk-17.0.19.10-hotspot"))
    return _first_dir([c for c in candidates if c], "bin/javac.exe")


JAVA_HOME = _resolve_java_home()
ANDROID_HOME = _resolve_android_home()
NDK = _resolve_ndk()
ANDROID_JAR = ANDROID_HOME / "platforms" / "android-35" / "android.jar"
D8_JAR = ANDROID_HOME / "build-tools" / "34.0.0" / "lib" / "d8.jar"
LLVM_BIN = (NDK / "toolchains" / "llvm" / "prebuilt" / "windows-x86_64" / "bin") if NDK else Path("")
CLANG = LLVM_BIN / "aarch64-linux-android21-clang.cmd"
LLVM_NM = LLVM_BIN / "llvm-nm.exe"

ABI = "arm64-v8a"
SYMBOL = "Java_com_aijspro_poc_ComponentEntry_nativePingImpl"


def run(*args):
    print("+ " + " ".join(str(x) for x in args))
    subprocess.run([str(x) for x in args], check=True)


def sha256(path):
    digest = hashlib.sha256()
    with open(path, "rb") as handle:
        for chunk in iter(lambda: handle.read(1 << 20), b""):
            digest.update(chunk)
    return digest.hexdigest()


def build_so(out_dir, lib_version):
    out_dir.mkdir(parents=True, exist_ok=True)
    lib_so = out_dir / "libpoc.so"
    run(CLANG, "-shared", "-fPIC", "-O2", "-Wall", "-DPOC_LIB_VERSION=%d" % lib_version,
        "-Wl,-z,max-page-size=16384", "-o", lib_so, FIX / "native" / "native.c")
    nm = subprocess.run([str(LLVM_NM), "-D", "--defined-only", str(lib_so)],
                        check=True, capture_output=True, text=True).stdout
    if SYMBOL not in nm:
        sys.exit("libpoc.so does not export %s:\n%s" % (SYMBOL, nm))
    if "JNI_OnLoad" not in nm:
        sys.exit("libpoc.so does not export JNI_OnLoad:\n%s" % nm)
    return lib_so


def manifest_for(version):
    manifest = json.loads((FIX / "component.json").read_text(encoding="utf-8"))
    manifest["version"] = version
    return json.dumps(manifest, indent=2, ensure_ascii=False) + "\n"


def write_zip(target, entries):
    """Deterministic zip (fixed timestamps) so the same inputs give the same sha256."""
    with zipfile.ZipFile(target, "w", zipfile.ZIP_STORED) as archive:
        for source, arcname in entries:
            info = zipfile.ZipInfo(arcname, date_time=(1980, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_STORED
            data = source.read_bytes() if isinstance(source, Path) else source.encode("utf-8")
            archive.writestr(info, data)


def main():
    for path in (JAVA_HOME, ANDROID_JAR, D8_JAR, CLANG, LLVM_NM):
        if not path.exists():
            sys.exit("missing toolchain path: %s" % path)

    if OUT.exists():
        shutil.rmtree(OUT)
    classes = OUT / "classes"
    dex_dir = OUT / "dex"
    component = OUT / "component"
    for path in (classes, dex_dir, component):
        path.mkdir(parents=True, exist_ok=True)

    javac = JAVA_HOME / "bin" / "javac.exe"
    jar = JAVA_HOME / "bin" / "jar.exe"
    java = JAVA_HOME / "bin" / "java.exe"

    # 1) java -> .class (-source/-target 8 == engine module 口径)
    sources = sorted(str(p) for p in (FIX / "src").rglob("*.java"))
    # -encoding UTF-8 必须显式给：Windows 下 javac 默认 GBK，中文注释会解析失败。
    run(javac, "-encoding", "UTF-8", "-source", "8", "-target", "8", "-Xlint:-options", "-d", classes, *sources)

    # 2) .class -> dex (d8)；d8 只吃 jar 或 dex，不吃目录 => 先封一个仅含 .class 的 jar 作为输入
    classes_input = OUT / "classes-input.jar"
    run(jar, "cf", classes_input, "-C", classes, ".")
    run(java, "-cp", D8_JAR, "com.android.tools.r8.D8", "--min-api", "21",
        "--lib", ANDROID_JAR, "--output", dex_dir, classes_input)
    dex_file = dex_dir / "classes.dex"
    if not dex_file.is_file():
        sys.exit("d8 produced no classes.dex")
    magic = dex_file.read_bytes()[:8]
    if not magic.startswith(b"dex\n"):
        sys.exit("not a dex file: %r" % magic)
    dex_version = magic[4:7].decode("ascii", "replace")
    # 内容级校验：dex 里必须真的有点名的类（dexdump 来自 build-tools，无需设备）
    dexdump = ANDROID_HOME / "build-tools" / "34.0.0" / "dexdump.exe"
    if dexdump.exists():
        dump = subprocess.run([str(dexdump), "-f", str(dex_file)],
                              check=True, capture_output=True, text=True, errors="replace").stdout
        if "Lcom/aijspro/poc/ComponentEntry;" not in dump:
            sys.exit("dex does not contain Lcom/aijspro/poc/ComponentEntry;")
        if "nativePingImpl" not in dump:
            sys.exit("dex does not declare nativePingImpl")
        print("+ dexdump: Lcom/aijspro/poc/ComponentEntry; + nativePingImpl present")
    else:
        print("! dexdump not found, skip dex content check")

    # classes.jar 用确定性的写法（固定时间戳）：否则每次构建 sha256 都会变，产物无法内容寻址
    classes_jar = component / "classes.jar"
    write_zip(classes_jar, [(dex_file, "classes.dex")])

    # 3) 两个版本的最小 JNI .so（16 KB 页对齐，与仓库既有 native 产物口径一致）
    lib_v1 = build_so(OUT / "native" / ABI, 1)
    lib_v2 = build_so(OUT / "native-v2" / ABI, 2)

    # 4) 组装 v1 / v2 组件包（content-addressed；不改 source tree）
    assets_probe = "file-component poc asset\n"
    v1_zip = OUT / "poc-component.zip"
    write_zip(v1_zip, [
        (manifest_for("1.0.0"), "component.json"),
        (dex_file, "dex/classes.dex"),
        (classes_jar, "classes.jar"),
        (lib_v1, "lib/%s/libpoc.so" % ABI),
        (assets_probe, "assets/probe.txt"),
    ])
    v2_zip = OUT / "poc-component-v2.zip"
    write_zip(v2_zip, [
        (manifest_for("1.0.1"), "component.json"),
        (dex_file, "dex/classes.dex"),
        (classes_jar, "classes.jar"),
        (lib_v2, "lib/%s/libpoc.so" % ABI),
        (assets_probe, "assets/probe.txt"),
    ])

    print("")
    print("== file-form component fixture ==")
    for path, label in ((dex_file, "dex/classes.dex"), (classes_jar, "classes.jar (dex inside)"),
                        (lib_v1, "libpoc.so v1 (%s)" % ABI), (lib_v2, "libpoc.so v2 (%s)" % ABI),
                        (v1_zip, "poc-component.zip"), (v2_zip, "poc-component-v2.zip")):
        print("  %-30s %9d B  sha256=%s" % (label, path.stat().st_size, sha256(path)[:16]))
    print("  dex version=%s  exported jni symbol=%s" % (dex_version, SYMBOL))
    for target in (v1_zip, v2_zip):
        with zipfile.ZipFile(target) as archive:
            print("  %s entries:" % target.name)
            for info in archive.infolist():
                print("    %-30s %9d B" % (info.filename, info.file_size))
    print("")
    print("EXPECTED ON DEVICE (ping/native):")
    print("  v1 install+probe -> ping=ok  native=native-ok|v=1|via=component-loadLibrary  ok=true")
    print("  control (no librarySearchPath) -> nativePing fails, 'dlopen failed ... not found'")
    print("ARTIFACT: %s" % v1_zip)


if __name__ == "__main__":
    main()
