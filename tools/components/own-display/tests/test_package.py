"""Exercise the real offline compiler, archive and repository verifier."""

import hashlib
import json
import os
import runpy
import shutil
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
import zipfile


BASE = Path(__file__).resolve().parents[1]
ROOT = BASE.parents[2]
BUILD = BASE.parent / "build-own-display.py"
VERIFY = BASE.parent / "verify-component.mjs"


class OwnDisplayPackageTest(unittest.TestCase):
    def test_component_contract_and_frame_pixels(self):
        sdk = runpy.run_path(str(BUILD))["sdk_directory"]()
        self.assertTrue(sdk, "Android SDK required")
        android = Path(sdk) / "platforms/android-35/android.jar"
        javac = Path(os.environ["JAVA_HOME"]) / "bin/javac" if os.environ.get("JAVA_HOME") else Path(shutil.which("javac"))
        java = javac.with_name("java" + javac.suffix)
        work = ROOT / ".artifacts/own-display-package-test"
        work.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=work, prefix="jvm ") as output:
            sources = sorted((BASE / "src").rglob("*.java"))
            subprocess.run([javac, "-source", "8", "-target", "8", "-encoding", "UTF-8", "-proc:none",
                            "-bootclasspath", android, "-d", output, *sources], check=True)
            subprocess.run([java, "-cp", os.pathsep.join([output, str(android)]),
                            "com.jdkshen.aijspro.owndisplay.component.OwnDisplayComponentTest"], check=True)

    def test_offline_package(self):
        work = ROOT / ".artifacts/own-display-package-test"
        work.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=work, prefix="contract ") as temporary:
            output = Path(temporary)
            zip_path = output / "own-display-1.0.0.zip"
            command = [sys.executable, BUILD, "--out-dir", output]
            report = json.loads(subprocess.check_output(command, cwd=ROOT))
            self.assertEqual(list(output.iterdir()), [zip_path])
            archive = zip_path.read_bytes()
            digest = hashlib.sha256(archive).hexdigest()
            self.assertEqual(report, {"file": str(zip_path.resolve()), "bytes": len(archive), "sha256": digest})
            with zipfile.ZipFile(zip_path) as package:
                self.assertEqual(package.namelist(), ["component.json", "dex/classes.dex"])
                manifest = json.loads(package.read("component.json"))
                dex = package.read("dex/classes.dex")
            self.assertTrue(dex.startswith(b"dex\n"))
            self.assertEqual(manifest.pop("files"), {"dex/classes.dex": hashlib.sha256(dex).hexdigest()})
            self.assertEqual(manifest, json.loads((BASE / "component.json").read_text(encoding="utf-8")))
            self.assertEqual((manifest["versionCode"], manifest["minAppVersion"], manifest["minSdk"]),
                             (1, 1857, 26))
            self.assertEqual(manifest["native"], {"load": "none", "libraries": []})
            self.assertEqual(manifest["entry"], {
                "dex": "dex/classes.dex",
                "class": "com.jdkshen.aijspro.owndisplay.component.OwnDisplayComponent",
                "method": "loadDefault", "ping": "ping",
            })
            subprocess.run(["node", VERIFY, zip_path, "--id", "own-display", "--version", "1.0.0",
                            "--expect-sha256", digest, "--selftest"], cwd=ROOT, check=True)
            subprocess.check_output(command, cwd=ROOT)
            self.assertEqual(zip_path.read_bytes(), archive)


if __name__ == "__main__":
    unittest.main()
