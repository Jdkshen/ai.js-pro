#!/usr/bin/env python3
"""Build the pinned Android ARM64 JDK component and matching source ZIP."""
import argparse
import hashlib
import io
import json
import lzma
from pathlib import Path, PurePosixPath
import posixpath
import shutil
import stat
import struct
import subprocess
import tarfile
import zipfile

VERSION = "17.0.21.1-r1"
BASE = f"android-jdk-{VERSION}-arm64"
TERMUX_COMMIT = "74128b5b4a284dfe3fd166cbfd7e9c82e375e383"
TERMUX = "https://packages.termux.dev/apt/termux-main/pool/main/"
JDK_PREFIX = "data/data/com.termux/files/usr/lib/jvm/java-17-openjdk/"
SOURCES = {
    "jdk-17.0.21.1-ga.tar.gz": ("https://codeload.github.com/openjdk/jdk17u/tar.gz/refs/tags/jdk-17.0.21.1-ga", "e25ed894ac1c20173e52435d56bc3d44030e7a468a9fd12d184a097e3ebde752"),
    "termux-packages-74128b5b.tar.gz": (f"https://codeload.github.com/termux/termux-packages/tar.gz/{TERMUX_COMMIT}", "d83843e3df845e162990d386b31aff348f8f3e2034bdca887c01f881f9d6de99"),
    "libandroid-shmem-0.7.tar.gz": ("https://codeload.github.com/termux/libandroid-shmem/tar.gz/refs/tags/v0.7", "1e5ff8459bc0a8c229dd8a94b27d119987e09ef3414331c2b5ebfff20b98e867"),
    "libiconv-1.19.1.tar.gz": ("https://ftp.gnu.org/pub/gnu/libiconv/libiconv-1.19.1.tar.gz", "9a06844846d664d7122161700c10a64480d7c7bcead3091925a785b38c91edab"),
    "zlib-1.4.tar.xz": ("https://github.com/madler/zlib/releases/download/v1.4/zlib-1.4.tar.xz", "4f11c512053d7bab8d9e9b89bde3575add3e4c50a383b42ef6cb837035fc5a7c"),
    "libjpeg-turbo-3.2.1.tar.gz": ("https://github.com/libjpeg-turbo/libjpeg-turbo/releases/download/3.2.1/libjpeg-turbo-3.2.1.tar.gz", "c27ad72a68da151177929aa969ae773a2da5ac2af9ce946079314fdac8cece7f"),
    "lcms2-2.20.tar.gz": ("https://codeload.github.com/mm2/Little-CMS/tar.gz/refs/tags/lcms2.20", "49908a4492fe7fc886517d636474bd953ebe698d38ecd3ee5862dfa308dd43ae"),
    "cacert-2026-12-03.pem": ("https://curl.se/ca/cacert-2026-12-03.pem", "e356a5219f234da64b8589947e3a6f1ed9fc0906358c8d354d804bf3c0ff2f12"),
    "keyutil-0.4.0.tar.gz": ("https://codeload.github.com/use-sparingly/keyutil/tar.gz/862f9c66bd262c5f1b3a37f4490dd99617066e7a", "6498d64f46fa443a0cc60945fc8f3a19db7b5a17739c71c676f358f1f634ad0a"),
}
JAVA_BINARY = (TERMUX + "o/openjdk-17/openjdk-17_17.0.21.1_aarch64.deb", "2a5d2dd9da2bca153877b664a100495262562c4a7bb6c850b00c1d6412b4c6b8")
DEPENDENCY_BINARIES = {
    "libandroid-shmem-0.7.deb": (TERMUX + "liba/libandroid-shmem/libandroid-shmem_0.7_aarch64.deb", "0da3a24d558b93c92bcf8d611e0826a99ff96e396b148e6cdf33b47c47c57ff6"),
    "libiconv-1.19.1.deb": (TERMUX + "libi/libiconv/libiconv_1.19.1_aarch64.deb", "a1c6323eff4f660e16ae6f5832356444b3269c19a4f61146355a49e7c4be5ed1"),
    "zlib-1.4.deb": (TERMUX + "z/zlib/zlib_1.4_aarch64.deb", "e3027565ae50bcd8ba5113c988b589754ae192c9cc3e6afbe3e4ed7c06b2598e"),
    "libjpeg-turbo-3.2.1.deb": (TERMUX + "libj/libjpeg-turbo/libjpeg-turbo_3.2.1_aarch64.deb", "3e46721f2fbb10d5f53a45b99e2549d18a34ca3751aa4b704b3404fcdea5f8e7"),
    "littlecms-2.20.deb": (TERMUX + "l/littlecms/littlecms_2.20_aarch64.deb", "20be10d39b67e50366e172d11e7f3895fa2a71b5a86139713a101fa1d3b8d015"),
    "ca-certificates-java-1_2026.12.03.deb": (TERMUX + "c/ca-certificates-java/ca-certificates-java_1%3A2026.12.03_all.deb", "a9573b7fe917f79f8e53ee7c0d92452d831fd1e6929f7adec396f5ec8b676957"),
}
LIBRARIES = {
    "libandroid-shmem": ("libandroid-shmem.so",),
    "libiconv": ("libiconv.so", "libcharset.so"),
    "zlib": ("libz.so", "libz.so.1"),
    "libjpeg-turbo": ("libjpeg.so", "libjpeg.so.8"),
    "littlecms": ("liblcms2.so",),
}
PORTABLE_LICENSE = "OpenJDK GPL-2.0 with Classpath Exception; included dependencies under BSD-2-Clause, BSD-3-Clause, LGPL-2.1, Zlib, IJG, MIT and MPL-2.0 terms. See legal/ and the matching corresponding source archive."
SPAWN_OPTIONS = ["--target=aarch64-linux-android26", "-shared", "-fPIC", "-O2", "-fno-exceptions", "-fno-rtti", "-nostdlib++", "-Wl,--no-undefined", "-Wl,-soname,libandroid-spawn.so", "-Wl,-z,max-page-size=16384", "-Wl,-z,common-page-size=16384"]
SPAWN_SHA256 = "21edc1c36f49f059a7f1536deec9dcc260f8c33c12af7fb76c00a065930d138f"


def sha256(path):
    with path.open("rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()


def verify(path, expected):
    if sha256(path) != expected:
        raise SystemExit(f"Checksum mismatch: {path}")


def config_bytes(config):
    return (json.dumps(config, ensure_ascii=False, indent=2) + "\n").encode("utf-8")


def zip_info(name, executable=False, stored=False):
    path = PurePosixPath(name)
    if path.is_absolute() or ".." in path.parts or "\\" in name or path.as_posix() != name:
        raise SystemExit(f"Unsafe ZIP member: {name}")
    info = zipfile.ZipInfo(name, (2026, 12, 8, 0, 0, 0))
    info.create_system = 3
    info.external_attr = ((stat.S_IFREG | (0o755 if executable else 0o644)) << 16)
    if not stored:
        info.compress_type = zipfile.ZIP_DEFLATED
    return info


def data_tar(package):
    with package.open("rb") as file:
        if file.read(8) != b"!<arch>\n":
            raise SystemExit(f"Invalid Debian package: {package}")
        while header := file.read(60):
            name = header[:16].strip().rstrip(b"/")
            size = int(header[48:58])
            if name.startswith(b"data.tar"):
                content = file.read(size)
                if name.endswith(b".xz"):
                    content = lzma.decompress(content)
                return tarfile.open(fileobj=io.BytesIO(content))
            file.seek(size + size % 2, 1)
    raise SystemExit(f"No data archive: {package}")


def pinned_member(tar, members, name, allowed_prefix):
    member = members[name]
    while member.issym():
        name = posixpath.normpath(posixpath.join(posixpath.dirname(name), member.linkname))
        if not name.startswith(allowed_prefix):
            raise SystemExit(f"Out-of-tree archive link: {member.name}")
        target = members[name]
        if target is member:
            raise SystemExit(f"Recursive archive link: {member.name}")
        member = target
    if not member.isfile():
        raise SystemExit(f"Non-regular archive payload: {member.name}")
    return tar.extractfile(member).read()


def elf_headers(blob):
    if blob[4:6] != b"\x02\x01" or struct.unpack_from("<H", blob, 18)[0] != 183:
        raise SystemExit("Found non-AArch64 ELF")
    offset = struct.unpack_from("<Q", blob, 32)[0]
    width, count = struct.unpack_from("<HH", blob, 54)
    return [struct.unpack_from("<IIQQQQQQ", blob, offset + i * width) for i in range(count)]


def elf_needed(blob):
    headers = elf_headers(blob)
    loads = [header for header in headers if header[0] == 1]
    if not loads or any(header[7] < 16384 or (header[2] - header[3]) % 16384 for header in loads):
        raise SystemExit("Found ELF with non-16 KiB load segment alignment")
    dynamic = next((header for header in headers if header[0] == 2), None)
    if not dynamic:
        return set()
    tags = list(struct.iter_unpack("<QQ", blob[dynamic[2]:dynamic[2] + dynamic[5]]))
    string_va = next(value for tag, value in tags if tag == 5)
    load = next(header for header in loads if header[3] <= string_va < header[3] + header[5])
    strings = load[2] + string_va - load[3]
    return {blob[strings + value:blob.index(0, strings + value)].decode() for tag, value in tags if tag == 1}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("jdk_deb", type=Path)
    parser.add_argument("upstream_dir", type=Path)
    parser.add_argument("output_dir", type=Path)
    parser.add_argument("--clang", type=Path, help="Optional NDK 28.2.13676358 clang++ to rebuild the spawn helper")
    args = parser.parse_args()
    verify(args.jdk_deb, JAVA_BINARY[1])
    for name, (_, expected) in (SOURCES | DEPENDENCY_BINARIES).items():
        verify(args.upstream_dir / name, expected)

    args.output_dir.mkdir(parents=True, exist_ok=True)
    spawn_dir = args.upstream_dir / "aligned-libandroid-spawn"
    spawn_dir.mkdir(exist_ok=True)
    with tarfile.open(args.upstream_dir / "termux-packages-74128b5b.tar.gz") as recipes:
        for name in ("LICENSE", "posix_spawn.cpp", "posix_spawn.h", "build.sh"):
            member = f"termux-packages-{TERMUX_COMMIT}/packages/libandroid-spawn/{name}"
            (spawn_dir / name).write_bytes(recipes.extractfile(member).read())
        template = f"termux-packages-{TERMUX_COMMIT}/packages/termux-licenses/LICENSES/"
        extra_licenses = {name: recipes.extractfile(template + name).read() for name in ("LGPL-2.1.txt", "GPL-3.0.txt", "MPL-2.0.txt")}
    spawn_binary = spawn_dir / "libandroid-spawn.so"
    if args.clang:
        subprocess.run([args.clang, *SPAWN_OPTIONS, "-o", spawn_binary, spawn_dir / "posix_spawn.cpp"], check=True)
    verify(spawn_binary, SPAWN_SHA256)

    source_zip = args.output_dir / f"{BASE}-sources.zip"
    provenance = {
        "component": "android-jdk",
        "version": VERSION,
        "binaryInputs": {args.jdk_deb.name: JAVA_BINARY, **DEPENDENCY_BINARIES},
        "sourceInputs": SOURCES,
        "termuxBuildRecipesCommit": TERMUX_COMMIT,
        "independentlyRebuiltTermuxSpawn": {"ndk": "28.2.13676358", "sha256": SPAWN_SHA256, "compilerFlags": SPAWN_OPTIONS},
        "packaging": "Unmodified JDK files and stock dependencies from pinned Termux packages, plus a 16 KiB rebuild of the BSD Termux spawn source. Only regular-file aliases, normal certificates and matching notices are materialized. OpenJDK's optional native ALSA playback is outside this compilation package.",
    }
    with zipfile.ZipFile(source_zip, "w") as archive:
        for name in SOURCES:
            with (args.upstream_dir / name).open("rb") as source, archive.open(zip_info("upstream/" + name, stored=True), "w") as destination:
                shutil.copyfileobj(source, destination)
        archive.writestr(zip_info("build-jdk-component.py"), Path(__file__).read_bytes())
        for name in ("LICENSE", "posix_spawn.cpp", "posix_spawn.h", "build.sh"):
            archive.writestr(zip_info("spawn/" + name), (spawn_dir / name).read_bytes())
        archive.writestr(zip_info("SOURCE-PROVENANCE.json"), config_bytes(provenance))
    with zipfile.ZipFile(source_zip) as archive:
        if archive.testzip():
            raise SystemExit("Source archive failed CRC verification")

    provenance["correspondingSourceArchive"] = {"name": source_zip.name, "sha256": sha256(source_zip), "size": source_zip.stat().st_size}
    binary_zip = args.output_dir / f"{BASE}.zip"
    member_names = set()
    executables = []
    with zipfile.ZipFile(binary_zip, "w") as archive:
        def emit(name, data, executable=False):
            if name.casefold() in member_names:
                raise SystemExit(f"Duplicate archive member: {name}")
            member_names.add(name.casefold())
            if executable:
                executables.append(name)
            archive.writestr(zip_info(name, executable), data)

        with data_tar(args.jdk_deb) as tar:
            members = {posixpath.normpath(m.name): m for m in tar.getmembers()}
            for name, member in sorted(members.items()):
                if not name.startswith(JDK_PREFIX) or member.isdir():
                    continue
                relative = name[len(JDK_PREFIX):]
                if relative.startswith(("demo/", "man/")) or relative == "lib/security/cacerts":
                    continue
                data = pinned_member(tar, members, name, JDK_PREFIX)
                emit(relative, data, relative.startswith("bin/") or relative in ("lib/jexec", "lib/jspawnhelper"))

        for name in DEPENDENCY_BINARIES:
            package = next((package for package in LIBRARIES if name.startswith(package + "-")), None)
            with data_tar(args.upstream_dir / name) as tar:
                members = {posixpath.normpath(m.name): m for m in tar.getmembers()}
                prefix = "data/data/com.termux/files/usr/"
                if package is None:
                    emit("lib/security/cacerts", pinned_member(tar, members, prefix + "etc/tls/certs/java/cacerts", prefix))
                    continue
                for library in LIBRARIES[package]:
                    emit("lib/deps/" + library, pinned_member(tar, members, prefix + "lib/" + library, prefix + "lib/"))
                for path, member in sorted(members.items()):
                    if path.startswith(prefix + "share/doc/" + package + "/") and member.isfile():
                        emit("legal/" + package + "/" + PurePosixPath(path).name, tar.extractfile(member).read())

        emit("lib/deps/libandroid-spawn.so", spawn_binary.read_bytes())
        emit("legal/libandroid-spawn/LICENSE", (spawn_dir / "LICENSE").read_bytes())
        emit("legal/libiconv/LGPL-2.1.txt", extra_licenses["LGPL-2.1.txt"])
        emit("legal/libiconv/GPL-3.0.txt", extra_licenses["GPL-3.0.txt"])
        emit("legal/ca-certificates/MPL-2.0.txt", extra_licenses["MPL-2.0.txt"])
        emit("AIJS-COMPONENT-PROVENANCE.json", config_bytes(provenance))
        emit("CORRESPONDING-SOURCE.txt", (f"Matching source: {source_zip.name}\nSHA-256: {provenance['correspondingSourceArchive']['sha256']}\nWhen distributing the binary, make the matching source archive available alongside it. Full notices are under legal/.\n").encode())

    dependencies = set()
    elf_names = set()
    with zipfile.ZipFile(binary_zip) as archive:
        invalid = archive.testzip()
        if invalid:
            raise SystemExit(f"Component CRC verification failed: {invalid}")
        required = {"bin/java", "bin/javac", "bin/jlink", "bin/jmod", "bin/keytool", "lib/jspawnhelper", "lib/modules", "jmods/jdk.compiler.jmod"}
        if not required <= set(archive.namelist()) or not required - {"lib/modules", "jmods/jdk.compiler.jmod"} <= set(executables):
            raise SystemExit("Incomplete JDK toolchain")
        for item in archive.infolist():
            with archive.open(item) as file:
                magic = file.read(4)
                if magic == b"\x7fELF":
                    dependencies.update(elf_needed(magic + file.read()))
                    elf_names.add(PurePosixPath(item.filename).name)
        unpacked_size = sum(item.file_size for item in archive.infolist())
    external = dependencies - elf_names
    if external - {"libandroid.so", "libasound.so", "libc.so", "libdl.so", "liblog.so", "libm.so"}:
        raise SystemExit(f"Missing native dependencies: {sorted(external)}")

    manifest = {
        "schemaVersion": 1, "id": "android-jdk", "version": VERSION,
        "abi": "arm64-v8a", "minSdk": 26, "url": binary_zip.name,
        "size": binary_zip.stat().st_size, "sha256": sha256(binary_zip),
        "unpackedSize": unpacked_size, "executables": sorted(executables),
        "license": PORTABLE_LICENSE, "source": JAVA_BINARY[0],
        "correspondingSource": provenance["correspondingSourceArchive"],
    }
    for name in (f"{BASE}.json", "android-jdk-arm64-v1.json"):
        (args.output_dir / name).write_bytes(config_bytes(manifest))
    print(json.dumps({"manifest": manifest, "checkedElfObjects": len(elf_names), "externalLibraries": sorted(external)}, indent=2))


if __name__ == "__main__":
    main()
