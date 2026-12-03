#!/usr/bin/env python3
"""Verify built component contract and host-test the real streaming shell_v2 decoder; no phone."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import urllib.request

ROOT = Path(__file__).resolve().parents[4]
SOURCE = ROOT / "tools/components/privilege-adb"

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", default=str(ROOT / ".artifacts/privilege-adb-component"))
    parser.add_argument("--jdk", default="C:/Program Files/Microsoft/jdk-17.0.19.10-hotspot")
    parser.add_argument("--sdk", default="C:/Android")
    parser.add_argument("--cxx", default="C:/msys64/mingw64/bin/g++.exe")
    args = parser.parse_args()
    output = Path(args.out).resolve()
    work = output / "host-tests"
    work.mkdir(parents=True, exist_ok=True)
    jar = work / "json-test.jar"
    digest = "85d4c1ab192d3117fd02c7fff1ec0fe63ade45cf56def7fe950ef060cf06e99f"
    if not jar.exists():
        with urllib.request.urlopen("https://repo.maven.apache.org/maven2/org/json/json/20250107/json-20250107.jar", timeout=30) as response:
            jar.write_bytes(response.read())
    if hashlib.sha256(jar.read_bytes()).hexdigest() != digest:
        raise SystemExit("Host-only JSON test dependency hash mismatch")
    suffix = ".exe" if os.name == "nt" else ""
    native_test = work / ("shell_decoder_test" + suffix)
    subprocess.run([args.cxx, "-std=c++17", "-O2", "-Wall", "-Wextra", "-Werror", "-static",
                    str(SOURCE / "tests/shell_decoder_test.cpp"), "-o", str(native_test)], check=True)
    native_output = subprocess.check_output([str(native_test)], text=True)
    classes = work / "classes"
    classes.mkdir(exist_ok=True)
    cp = os.pathsep.join(map(str, (output / "build/classes.jar", jar, Path(args.sdk) / "platforms/android-35/android.jar")))
    subprocess.run([str(Path(args.jdk) / ("bin/javac" + suffix)), "--release", "8", "-encoding", "UTF-8",
                    "-cp", cp, "-d", str(classes), str(SOURCE / "tests/AdbComponentContractTest.java")], check=True)
    version = json.loads((SOURCE / "component.json").read_text(encoding="utf-8"))["version"]
    java_output = subprocess.check_output([str(Path(args.jdk) / ("bin/java" + suffix)), "-cp", str(classes) + os.pathsep + cp,
                                           "AdbComponentContractTest", version], text=True)
    # Use the same ZIP, manifest, DEX and ELF validator as the host's other file components.
    probe = r'''import fs from 'node:fs';
import {createHash} from 'node:crypto';
import {validateManifest,readZip,elfInfo,dexInfo} from './tools/components/lib/component-format.mjs';
const dir=process.argv[1], template=JSON.parse(fs.readFileSync('tools/components/privilege-adb/component.json','utf8'));
const zip=fs.readFileSync(dir+'/privilege-adb-'+template.version+'-arm64-v8a.zip');
const archive=readZip(zip), elf=elfInfo(fs.readFileSync(dir+'/build/libadb.so')), dex=dexInfo(fs.readFileSync(dir+'/build/dex/classes.dex'));
const manifest=JSON.parse(archive.entries.find(e=>e.name==='component.json').data.toString('utf8'));
function verifyFiles(entries,files) {
  const payload=entries.filter(e=>e.name!=='component.json');
  if(!files||JSON.stringify(Object.keys(files).sort())!==JSON.stringify(payload.map(e=>e.name).sort())) throw Error('file inventory mismatch');
  for(const entry of payload) {
    if(!/^[a-f0-9]{64}$/.test(files[entry.name])||createHash('sha256').update(entry.data).digest('hex')!==files[entry.name]) throw Error('file SHA mismatch');
  }
}
verifyFiles(archive.entries,manifest.files);
function rejected(work) { let failed=false;try{work();}catch{failed=true;}if(!failed)throw Error('tampering accepted'); }
const first=Object.keys(manifest.files)[0];
rejected(()=>verifyFiles(archive.entries,{...manifest.files,[first]:'0'.repeat(64)}));
rejected(()=>{const omitted={...manifest.files};delete omitted[first];verifyFiles(archive.entries,omitted);});
rejected(()=>verifyFiles(archive.entries,{...manifest.files,'component.json':'0'.repeat(64)}));
rejected(()=>verifyFiles([...archive.entries,{name:'unlisted.txt',data:Buffer.from('x')}],manifest.files));
if(!elf.isElf||!elf.is64||elf.machine!==183||elf.minLoadAlign<16384||!dex.isDex||archive.entries.length<8) throw Error('component structure invalid');
console.log(JSON.stringify({manifest:validateManifest(manifest),elf,dex,zipEntries:archive.entries.length,fileHashes:Object.keys(manifest.files).length,integrityNegativeChecks:4}));'''
    probe_output = subprocess.check_output(["node", "--input-type=module", "-e", probe, str(output)], cwd=ROOT, text=True)
    report = {"native": native_output.strip(), "publicApi": java_output.strip(), "component": json.loads(probe_output),
              "phoneTested": False, "pairingTested": False, "keystoreTested": False}
    (output / "host-test-report.json").write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(native_output + java_output + "ZIP/manifest/DEX/arm64/16KB validation passed; phone pairing remains untested")

if __name__ == "__main__":
    main()
