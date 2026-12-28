"""Build the legacy SDK launcher fixture offline without a Gradle daemon or an Android device."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]


def run(*args):
    subprocess.run([str(arg) for arg in args], check=True)


def build():
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", type=Path, default=ROOT / "output" / "vd-legacy-launcher")
    parser.add_argument("--jdk", type=Path, default=os.getenv("JAVA_HOME") or
                        "C:/Program Files/Microsoft/jdk-17.0.19.10-hotspot")
    parser.add_argument("--sdk", type=Path, default=os.getenv("ANDROID_HOME") or "C:/Android")
    args = parser.parse_args()
    android = args.sdk / "platforms/android-35/android.jar"
    tools = args.sdk / "build-tools/34.0.0"
    java = args.jdk / "bin"
    suffix = ".exe" if os.name == "nt" else ""
    key = Path.home() / ".android/debug.keystore"
    args.out.mkdir(parents=True, exist_ok=True)
    apk = args.out / "vd-legacy-launcher.apk"
    with tempfile.TemporaryDirectory(prefix="launcher-", dir=args.out) as tmp:
        work = Path(tmp)
        classes, dex = work / "classes", work / "dex"
        classes.mkdir()
        dex.mkdir()
        unsigned, aligned = work / "raw.apk", work / "aligned.apk"
        run(tools / ("aapt2" + suffix), "link", "-o", unsigned, "-I", android,
            "--manifest", HERE / "AndroidManifest.xml", "-A", HERE / "assets")
        run(java / ("javac" + suffix), "--release", "8", "-encoding", "UTF-8",
            "-classpath", android, "-d", classes, *sorted((HERE / "src").rglob("*.java")))
        run(java / ("java" + suffix), "-cp", tools / "lib/d8.jar", "com.android.tools.r8.D8",
            "--min-api", "28", "--lib", android, "--output", dex, *sorted(classes.rglob("*.class")))
        with zipfile.ZipFile(unsigned, "a") as archive:
            archive.write(dex / "classes.dex", "classes.dex")
            assert archive.read("assets/plugin/index.js") == (HERE / "assets/plugin/index.js").read_bytes()
        run(tools / ("zipalign" + suffix), "-f", "4", unsigned, aligned)
        signer = (java / ("java" + suffix), "-jar", tools / "lib/apksigner.jar")
        run(*signer, "sign", "--ks", key, "--ks-pass", "pass:android", "--v4-signing-enabled",
            "false", "--out", apk, aligned)
        run(*signer, "verify", apk)
    print(apk.resolve())


if __name__ == "__main__":
    build()
