"""Build the Mat accounting module against the exact OpenCV 5 used by the app."""
import argparse
from pathlib import Path
import os
import subprocess

p = argparse.ArgumentParser(description=__doc__)
for key in ('llvm','opencv5','build','work'):
    p.add_argument('--' + key, type=Path, required=True)
a = p.parse_args()
a.work.mkdir(parents=True, exist_ok=True)
engine = Path(__file__).resolve().parents[1] / 'modules/engine/src/main'
lib = 'libopencv_metrics.so'
abi = 'arm64-v8a'
symbols = a.work / 'metrics.map'
symbols.write_text('{ global: Java_com_stardust_autojs_runtime_api_OpenCvMatMetricsJs_*; local: *; };\n')
subprocess.run([a.llvm / ('clang++.exe' if os.name == 'nt' else 'clang++'),
    '--target=aarch64-linux-android26', '-O2', '-std=c++17', '-shared', '-fPIC', '-fvisibility=hidden',
    '-static-libstdc++', '-Wl,--exclude-libs,ALL,-z,max-page-size=16384,-z,defs,--gc-sections,-soname,'+lib,
    '-Wl,--version-script='+str(symbols), '-Wl,-s', '-I', a.opencv5 / 'modules/core/include', '-I', a.build,
    engine / 'cpp/opencv-metrics/allocator.cpp', a.build / 'lib' / abi / 'libopencv_core.so',
    '-o', engine / 'jniLibs' / abi / lib], check=True)
