"""Read-only regression checks for tools/api_surfaces.py. Run via python -B."""
from pathlib import Path
import unittest

import api_surfaces as api


class IndexTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.root = Path(__file__).resolve().parents[1]
        cls.rows = api.inventory(cls.root)
        cls.by_key = {(r["engine"], r["access"], r["name"]): r for r in cls.rows}

    def test_shared_device_fields(self):
        fields = ("width height buildId buildDisplay product board brand device model bootloader "
                  "hardware fingerprint sdkInt incremental release baseOS securityPatch codename serial")
        for engine in ("rhino", "quickjs", "nodejs"):
            for field in fields.split():
                self.assertIn((engine, "global", "device." + field), self.by_key)
        self.assertNotIn(("rhino", "global", "events.gestureName"), self.by_key)

    def test_sources_and_keys(self):
        self.assertEqual(len(self.rows), len(self.by_key))
        self.assertEqual(list(self.by_key), sorted(self.by_key))
        for source in {r["source"] for r in self.rows}:
            self.assertTrue(source.startswith("modules/"), source)
            self.assertTrue((self.root / source).is_file(), source)
        for key, r in self.by_key.items():
            self.assertTrue(r["name"] and "__" not in r["name"], key)
            self.assertNotIn(".__ajs", r["name"])
            self.assertFalse(r["signature"] and not r["signature"].startswith(r["name"] + "("), key)
            if r["kind"] == "alias":
                self.assertNotEqual(r["name"], r["aliasOf"], key)

    def test_engines_and_image_bindings(self):
        for engine in ("nodejs", "quickjs", "rhino"):
            for name in ("images.findMultiColors", "images.captureScreen", "engines.startFloatingController"):
                self.assertTrue(self.by_key[engine, "global", name]["signature"], (engine, name))
            self.assertEqual(self.by_key[engine, "global", "images.read"]["signature"], "images.read(path)")
            self.assertIn("path", self.by_key[engine, "global", "files.read"]["signature"])
        self.assertEqual(self.by_key["rhino", "global", "$images"]["aliasOf"], "images")
        self.assertNotIn(("nodejs", "global", "$images"), self.by_key)
        self.assertNotIn(("quickjs", "global", "device.batteryPluggedTypes"), self.by_key)
        self.assertIn(("nodejs", "global", "device.batteryPluggedTypes"), self.by_key)
        self.assertIn(("nodejs", "require", "images.findMultiColors"), self.by_key)
        self.assertIn(("nodejs", "require", "ui.layout"), self.by_key)
        self.assertNotIn(("nodejs", "global", "ui.layout"), self.by_key)
        self.assertEqual(self.by_key["nodejs", "require", "image.readImage"]["signature"],
                         "image.readImage(path)")

    def test_same_length_registration_and_io(self):
        self.assertNotIn(("quickjs", "require", "toast.Color"), self.by_key)
        self.assertIn(("quickjs", "require", "toast.showToast"), self.by_key)
        self.assertEqual("io", self.by_key["rhino", "global", "$io"]["aliasOf"])
        self.assertIn(("nodejs", "global", "opencv.Mat.prototype.transformAsync"), self.by_key)

    def test_shared_opencv(self):
        for engine in ("rhino", "quickjs", "nodejs"):
            for name in ("HAAR_EYE", "cvtColor", "cvtColorAsync", "Mat.prototype.release",
                         "matchKnnBruteForce", "accumulateSquareAsync"):
                self.assertIn((engine, "global", "opencv." + name), self.by_key)
            self.assertNotIn((engine, "global", "opencv.Mat.prototype.releaseAsync"), self.by_key)
            self.assertNotIn((engine, "global", "opencv.HAAR_EYEAsync"), self.by_key)

    def test_lexer(self):
        index = api._Index(self.root)
        index.engine, index.path, index.functions = "test", "test.js", {}
        index.text = (
            "var x = { /*" + "doc" * 100 + "*/ run: function (a,b) {return {inner: 1}}, "
            "read(name) {}, hidden: 'x.spoof = 1' }; // x.fake = 3\n"
            "x._internal = function () {}; x.save = async path => {};"
        )
        index.code = api._mask(index.text)
        index.variable("x")
        self.assertEqual({k[2] for k in index.rows}, {"x.run", "x.read", "x.hidden", "x.save"})
        self.assertEqual(index.rows["test", "global", "x.run"]["signature"], "x.run(a, b)")
        self.assertEqual(index.rows["test", "global", "x.save"]["signature"], "x.save(path)")


if __name__ == "__main__":
    unittest.main()
