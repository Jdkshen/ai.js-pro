import hashlib
from importlib.util import module_from_spec, spec_from_file_location
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import zipfile


spec = spec_from_file_location("vm_desktop", Path(__file__).resolve().parents[1] / "package-android-vm-desktop.py")
vm = module_from_spec(spec)
spec.loader.exec_module(vm)


def sha(data):
    return hashlib.sha256(data).hexdigest()


class DesktopPackageTest(unittest.TestCase):
    def setUp(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.base = Path(scratch.name)
        self.source = self.base / "original.zip"
        self.output = self.base / "desktop.zip"
        self.page = (b" " * (vm.EDIT - 3) + b"    setprop ro.config.low_ram true\n"
                     b"    setprop ro.hw_timeout_multiplier 50\n"
                     b"    setprop ro.setupwizard.mode DISABLED\n").ljust(vm.PAGE_SIZE, b"\0")
        self.after = self.page.replace(b" setprop ro.config.low_ram", b"#setprop ro.config.low_ram")
        prefix = b"abc" * 33
        self.disk = prefix + self.page + b"tail" * 300
        self.items = {
            "LineageOS_on_arm64.utm/Data/efi_vars.fd": b"vars",
            vm.SYSTEM_DISK: self.disk,
            "LineageOS_on_arm64.utm/Data/vdb.qcow2": b"data",
            "LineageOS_on_arm64.utm/config.plist": b"plist",
        }
        with zipfile.ZipFile(self.source, "w", compression=zipfile.ZIP_DEFLATED) as z:
            for name, payload in self.items.items():
                z.writestr(name, payload)
        self.initial = self.source.read_bytes()
        mocks = patch.multiple(vm, SOURCE_SHA256=sha(self.initial), PAGE_OFFSET=len(prefix),
                               BEFORE=sha(self.page), AFTER=sha(self.after), CHUNK=27)
        mocks.start()
        self.addCleanup(mocks.stop)

    def test_deterministic_only_one_byte_changed_and_local_header_sizes(self):
        digest = vm.package(self.source, self.output)
        other = self.base / "other.zip"
        self.assertEqual(digest, vm.package(self.source, other))
        self.assertEqual(digest, sha(self.output.read_bytes()))
        self.assertEqual(self.output.read_bytes(), other.read_bytes())
        self.assertEqual(self.source.read_bytes(), self.initial)
        with zipfile.ZipFile(self.output) as z:
            self.assertEqual(z.namelist(), list(self.items))
            for info in z.infolist():
                offset = info.header_offset
                header = self.output.read_bytes()[offset:offset + 30]
                self.assertEqual(header[:4], b"PK\x03\x04")
                self.assertFalse(int.from_bytes(header[6:8], "little") & 8)
                self.assertEqual(int.from_bytes(header[22:26], "little"), info.file_size)
                expected = self.items[info.filename]
                result = z.read(info)
                if info.filename == vm.SYSTEM_DISK:
                    self.assertEqual(result, expected.replace(self.page, self.after))
                    self.assertEqual(sum(a != b for a, b in zip(result, expected)), 1)
                else:
                    self.assertEqual(result, expected)

    def test_large_disk_keeps_zip64_sizes_in_local_header(self):
        # Simulate the real >2 GiB member without allocating a large fixture.
        with patch.object(zipfile, "ZIP64_LIMIT", 4096):
            vm.package(self.source, self.output)
        with zipfile.ZipFile(self.output) as z:
            member = z.getinfo(vm.SYSTEM_DISK)
            raw = self.output.read_bytes()[member.header_offset:]
            self.assertFalse(int.from_bytes(raw[6:8], "little") & 8)
            self.assertEqual(raw[18:26], b"\xff" * 8)
            start = 30 + int.from_bytes(raw[26:28], "little")
            self.assertEqual(raw[start:start + 4], b"\x01\x00\x10\x00")
            self.assertEqual(int.from_bytes(raw[start + 4:start + 12], "little"), len(self.disk))
            self.assertEqual(int.from_bytes(raw[start + 12:start + 20], "little"), member.compress_size)
            self.assertEqual(z.read(member), self.disk.replace(self.page, self.after))

    def test_wrong_source_or_page_is_rejected(self):
        for key in ("SOURCE_SHA256", "BEFORE", "AFTER"):
            with self.subTest(key=key), patch.object(vm, key, "0" * 64):
                with self.assertRaises(ValueError):
                    vm.package(self.source, self.output)
                self.assertEqual(list(self.base.iterdir()), [self.source])

    def test_truncated_disk(self):
        with patch.object(vm, "PAGE_OFFSET", len(self.disk) + 1):
            with self.assertRaisesRegex(ValueError, "Truncated"):
                vm.package(self.source, self.output)
        self.assertEqual(list(self.base.iterdir()), [self.source])

    def test_write_readback_and_link_errors_clean_temporary_files(self):
        for obj, name in ((vm, "copy_member"), (vm, "verify"), (vm.os, "link")):
            with self.subTest(name=name), patch.object(obj, name, side_effect=OSError("disk")):
                with self.assertRaises(OSError):
                    vm.package(self.source, self.output)
                self.assertEqual(list(self.base.iterdir()), [self.source])
                self.assertEqual(self.source.read_bytes(), self.initial)

    def test_existing_or_concurrently_created_output_is_untouched(self):
        with self.assertRaises(FileExistsError):
            vm.package(self.source, self.source)
        original = vm.verify

        def race(*args):
            original(*args)
            self.output.write_bytes(b"owner")

        with patch.object(vm, "verify", race), self.assertRaises(FileExistsError):
            vm.package(self.source, self.output)
        with self.assertRaises(FileExistsError):
            vm.package(self.source, self.output)
        self.assertEqual(self.output.read_bytes(), b"owner")
        self.assertEqual(self.source.read_bytes(), self.initial)
        self.assertCountEqual(self.base.iterdir(), [self.source, self.output])


if __name__ == "__main__":
    unittest.main()
