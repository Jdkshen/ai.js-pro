# SPDX-License-Identifier: GPL-3.0-only
"""Namespace the embedded GPU bundle's C++ runtime without modifying upstream files."""
from pathlib import Path
from struct import unpack_from

_OLD = b"libc++_shared.so"
_NEW = b"libc++_litevm.so"


def embedded_library(path: Path) -> tuple[str, bytes]:
    data = path.read_bytes()

    def require(ok, message):
        if not ok:
            raise ValueError(f"{path.name}: {message}")

    require(len(_OLD) == len(_NEW), "runtime names must have identical lengths")
    require(len(data) >= 64 and data[:7] == b"\x7fELF\x02\x01\x01"
            and unpack_from("<HHI", data, 16) == (3, 183, 1), "expected ARM64 little-endian ELF shared object")
    phoff, = unpack_from("<Q", data, 32)
    ehsize, entsize, count = unpack_from("<HHH", data, 52)
    require(ehsize == 64 and entsize == 56 and phoff >= 64 and phoff + count * entsize <= len(data),
            "invalid ELF program headers")

    loads, dynamic = [], None
    for i in range(count):
        kind, _, offset, addr, _, size, memsize, _ = unpack_from("<IIQQQQQQ", data, phoff + i * entsize)
        if kind not in (1, 2):  # PT_LOAD, PT_DYNAMIC
            continue
        require(offset + size <= len(data) and size <= memsize, "invalid segment bounds")
        if kind == 1:
            loads.append((addr, offset, size))
        else:
            require(dynamic is None and size > 0 and size % 16 == 0, "invalid PT_DYNAMIC")
            dynamic = (addr, offset, size)

    def mapped(addr, size):
        offsets = {off + addr - start for start, off, length in loads
                   if start <= addr and addr + size <= start + length}
        require(len(offsets) == 1, "dynamic data outside a unique file-backed PT_LOAD")
        return offsets.pop()

    require(dynamic is not None, "missing PT_DYNAMIC")
    addr, offset, size = dynamic
    require(mapped(addr, size) == offset, "inconsistent dynamic segment")
    strings, names = {}, []
    for pos in range(offset, offset + size, 16):
        tag, value = unpack_from("<qQ", data, pos)
        if tag == 0:
            break
        if tag in (5, 10):  # DT_STRTAB, DT_STRSZ
            require(tag not in strings, "duplicate dynamic string table tag")
            strings[tag] = value
        elif tag in (1, 14):  # DT_NEEDED, DT_SONAME
            names.append((tag, value))
    else:
        raise ValueError(f"{path.name}: unterminated PT_DYNAMIC")

    require(5 in strings and strings.get(10, 0) > 0, "missing dynamic string table")
    start = mapped(strings[5], strings[10])
    end = start + strings[10]
    require(data[start] == data[end - 1] == 0, "invalid dynamic string table")
    runtime = path.name == _OLD.decode()
    patches = set()
    for tag, index in names:
        require(index < strings[10], "invalid dynamic name offset")
        pos = start + index
        if data.startswith(_OLD + b"\0", pos, end):
            require(index > 0 and data[pos - 1] == 0, "runtime name aliases a longer string")
            require((tag == 14) == runtime, "unexpected C++ runtime identity")
            patches.add(pos)
    require(not runtime or patches, "C++ runtime lacks the expected SONAME")
    # A separate version dependency or literal dlopen name needs explicit review.
    # Never rewrite arbitrary strings in code, debug information or read-only data.
    require(data.count(_OLD + b"\0") == len(patches), "unaccounted C++ runtime reference")
    if not patches:
        return path.name, data
    result = bytearray(data)
    for pos in patches:
        result[pos:pos + len(_OLD)] = _NEW
    return (_NEW.decode() if runtime else path.name), bytes(result)
