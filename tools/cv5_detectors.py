"""Port selected detector sources to the Android OpenCV 5 build, with no second OpenCV ABI."""
import concurrent.futures
from pathlib import Path
import re
import subprocess


def _declarations(header, names):
    declarations = []
    for name in names:
        block = re.search(r'^class CV_EXPORTS_W ' + name + r' : public Feature2D\n\{.*?^\};', header, re.M | re.S)
        if not block:
            raise ValueError('Unexpected detector header for ' + name)
        declarations.append(block.group())
    return '\n'.join(declarations)


def _write(path, text):
    path.parent.mkdir(exist_ok=True, parents=True)
    data = text.encode('utf-8')
    if not path.exists() or path.read_bytes() != data:
        path.write_bytes(data)


def build(src5, build5, src4, contrib, out, common, engine):
    feature = src4 / 'modules/features2d'
    obj = src4 / 'modules/objdetect'
    surf = contrib / 'modules/xfeatures2d'
    compat = engine / 'cpp/opencv-compat'
    out.mkdir(parents=True, exist_ok=True)
    # Import only the missing feature declarations. Use 5.0's base classes and MSER.
    f = (feature / 'include/opencv2/features2d.hpp').read_text(encoding='utf8')
    agast = re.findall(r'^CV_EXPORTS void AGAST\(.*?\);', f, re.M | re.S)
    if len(agast) != 2:
        raise ValueError('Expected two AGAST overloads')
    o = (obj / 'include/opencv2/objdetect.hpp').read_text(encoding='utf8')
    group = o.index('class CV_EXPORTS SimilarRects')
    hog = o.index('struct CV_EXPORTS_W HOGDescriptor', group)
    end = o.index('\n};', hog) + 3
    _write(out / 'detectors5.hpp', '''#pragma once
#include <opencv2/features.hpp>
static_assert(CV_VERSION_MAJOR == 5, "Detector adapters require the OpenCV 5 ABI");
#include <opencv2/imgproc.hpp>
#include <opencv2/geometry.hpp>
#include <opencv2/xfeatures2d/nonfree.hpp>
struct CvHaarClassifierCascade;
namespace cv {
''' + _declarations(f, ['BRISK', 'AgastFeatureDetector', 'KAZE', 'AKAZE']) +
           '\n' + '\n'.join(agast) + '\n' + o[group:end] + '\n}\n')
    _write(out / 'precomp.hpp', '''#pragma once
#include "detectors5.hpp"
#include <opencv2/core/utility.hpp>
#ifndef __OPENCV_BUILD
#define __OPENCV_BUILD
#endif
#include <opencv2/core/private.hpp>
#include <opencv2/core/ocl.hpp>
#include <opencv2/core/opencl/ocl_defs.hpp>
#include <opencv2/core/hal/hal.hpp>
#include <algorithm>
#include <array>
#include <numeric>
#include <vector>
''')
    _write(out / 'cvconfig.h', '// These CPU kernels use the host OpenCV 5 ABI.\n')
    _write(out / 'opencl_kernels_features2d.hpp', '// CPU only\n')
    _write(out / 'opencl_kernels_objdetect.hpp', '// CPU only\n')
    sources = [compat / 'features.cpp', compat / 'cascade.cpp']
    files = [(feature / 'src', x) for x in
             ('agast.cpp', 'agast_score.cpp', 'agast_score.hpp', 'brisk.cpp', 'akaze.cpp', 'kaze.cpp')]
    files += [(feature / 'src', 'kaze/' + x.name) for x in sorted((feature / 'src/kaze').iterdir())
              if x.suffix in ('.h', '.cpp')]
    files += [(obj / 'src', x) for x in
              ('hog.cpp', 'cascadedetect.hpp', 'cascadedetect.cpp', 'cascadedetect_convert.cpp')]
    files += [(surf / 'src', 'surf.cpp'), (surf / 'src', 'surf.hpp'),
              (surf / 'include', 'opencv2/xfeatures2d/nonfree.hpp')]
    headers = [out / 'detectors5.hpp', out / 'precomp.hpp', compat / 'compat.hpp', Path(__file__)]
    for directory, name in files:
        body = (directory / name).read_text(encoding='utf8')
        body = body.replace('opencv2/features2d.hpp', 'opencv2/features.hpp')
        target = out / name
        _write(target, body)
        (sources if name.endswith('.cpp') else headers).append(target)
    flags = [common[0], '-I', out, *common[1:]]
    # Rebuild if the toolchain, flags, or target OpenCV tree changed between runs.
    stamp = out / 'compiler.txt'
    _write(stamp, '\n'.join(str(v) for v in flags))
    headers.extend([stamp, out / 'cvconfig.h', src5 / 'modules/core/include/opencv2/core/version.hpp',
                    build5 / 'opencv2/opencv_modules.hpp'])
    latest = max(p.stat().st_mtime_ns for p in headers)

    def compile_one(path):
        target = out / (path.stem + '.o')
        if target.exists() and target.stat().st_mtime_ns > max(latest, path.stat().st_mtime_ns):
            return target
        extra = ['-DOPENCV_ENABLE_NONFREE'] if path.name == 'surf.cpp' else []
        proc = subprocess.run(flags + extra + ['-c', path, '-o', target], capture_output=True)
        if proc.returncode:
            print(proc.stderr.decode('utf8', errors='replace'))
        return target if not proc.returncode else None

    with concurrent.futures.ThreadPoolExecutor(5) as pool:
        objects = list(pool.map(compile_one, sources))
    if None in objects:
        raise RuntimeError('OpenCV 5 detector compilation failed')
    return objects
