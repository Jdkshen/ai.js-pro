#!/usr/bin/env python3
"""Compile real component sources and run loopback update regressions, without Gradle or a phone.

Usage from repository root:
  python tools/components/verify/verify-auto-update.py --java-home <JDK17> \
      --android-jar <SDK/platforms/android-35/android.jar> --json-jar <org.json jar>

Only Android boundary fixtures are replaced at runtime. Downloader/Installer/Registry/AutoProvisioner
are compiled unchanged from production source. No prebuilt engine classes, external server or network
downloads are used. Each invocation creates a fresh artifact folder; it never deletes old test evidence.
"""
from pathlib import Path
import argparse
import datetime
import os
import subprocess
import sys
import tempfile


def main():
    if hasattr(sys.stdout, 'reconfigure'):
        sys.stdout.reconfigure(encoding='utf-8', errors='replace')
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java-home', type=Path, required=True)
    parser.add_argument('--android-jar', type=Path, required=True)
    parser.add_argument('--json-jar', type=Path, required=True)
    args = parser.parse_args()
    repo = Path(__file__).resolve().parents[3]
    verify = repo / 'tools/components/verify'
    suffix = '.exe' if os.name == 'nt' else ''
    javac, java = [args.java_home / 'bin' / (tool + suffix) for tool in ('javac', 'java')]
    for required in (javac, java, args.android_jar, args.json_jar):
        if not required.is_file():
            parser.error('missing tool or dependency: ' + str(required))
    parent = repo / '.artifacts/component-auto-update'
    parent.mkdir(parents=True, exist_ok=True)
    out = Path(tempfile.mkdtemp(prefix=datetime.datetime.now().strftime('%Y%m%d-%H%M%S-'), dir=parent))
    production, fixtures, harness = [out / name for name in ('production', 'fixtures', 'harness')]
    for folder in (production, fixtures, harness):
        folder.mkdir()
    print('Evidence: ' + str(out), flush=True)
    sdk_cp = os.pathsep.join(map(str, (args.json_jar, args.android_jar)))
    sources = sorted((repo / 'modules/engine/src/main/java/com/stardust/autojs/components').glob('*.java'))

    def run(name, command):
        result = subprocess.run(list(map(str, command)), cwd=repo, capture_output=True,
                                text=True, encoding='utf-8', errors='replace', timeout=90)
        text = result.stdout + result.stderr
        (out / (name + '.log')).write_text(text, encoding='utf-8')
        print(text, end='', flush=True)
        if result.returncode:
            raise SystemExit(result.returncode)

    # Compile production against the actual SDK API, never the fake Context implementation.
    run('compile-production', [javac, '-J-Dfile.encoding=UTF-8', '-encoding', 'UTF-8', '-cp', sdk_cp,
                               '-d', production, *sources])
    run('compile-fixtures', [javac, '-J-Dfile.encoding=UTF-8', '-encoding', 'UTF-8', '-d', fixtures,
                            *sorted((verify / 'fixtures/auto-update').rglob('*.java'))])
    runtime_cp = os.pathsep.join(map(str, (fixtures, production, args.json_jar, args.android_jar, harness)))
    run('compile-harness', [javac, '-J-Dfile.encoding=UTF-8', '-encoding', 'UTF-8', '--add-modules', 'jdk.httpserver',
                           '-cp', runtime_cp, '-d', harness, verify / 'ComponentAutoUpdateCheck.java'])
    run('auto-update', [java, '-Dfile.encoding=UTF-8', '--add-modules', 'jdk.httpserver',
                        '-cp', runtime_cp, 'com.stardust.autojs.components.ComponentAutoUpdateCheck', out / 'work'])
    print('AUTO_UPDATE_REGRESSION_PASSED evidence=' + str(out), flush=True)
    return 0


if __name__ == '__main__':
    sys.exit(main())
