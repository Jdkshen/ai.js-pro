"""Build the ARM64 API extensions against the app's OpenCV 5.0.0 shared modules.

The old opencv + contrib checkouts supply *algorithm sources* and model data only.
No SDK, headers from the old core, or prebuilt OpenCV archives are used.
"""
import argparse
import concurrent.futures
import gzip
import os
from pathlib import Path
import shutil
import subprocess

engine = Path(__file__).resolve().parents[1] / 'modules/engine/src/main'
parser = argparse.ArgumentParser(description=__doc__)
for key in ('llvm', 'opencv5', 'build', 'opencv', 'contrib', 'work'):
    parser.add_argument('--' + key, type=Path, required=True)
args = parser.parse_args()
obj = args.work.resolve()
obj.mkdir(parents=True, exist_ok=True)
abi = 'arm64-v8a'
lib = 'libopencv_compat.so'
suffix = '.exe' if os.name == 'nt' else ''
clang = args.llvm / ('clang++' + suffix)
src5, build5, src4, contrib = args.opencv5, args.build, args.opencv, args.contrib
src = engine / 'cpp/opencv-compat'
common = [clang, '--target=aarch64-linux-android26', '-std=c++17', '-DNDEBUG', '-O2', '-ffunction-sections',
          '-fdata-sections', '-fvisibility=hidden', '-fPIC']
for inc in sorted((src5 / 'modules').glob('*/include')) + [build5, src]:
    common.extend(['-I', inc])


def write(path, data):
    if not path.exists() or path.read_text(encoding='utf8') != data:
        path.write_text(data, encoding='utf8')


def patch(text, before, after, count=1):
    if text.count(before) != count:
        raise ValueError('Expected 4.12.0 algorithm source: ' + before)
    return text.replace(before, after)


def extensions():
    work = obj / 'port'
    work.mkdir(exist_ok=True)
    modules = contrib / 'modules'
    ml = src4 / 'modules/ml'
    tracking = modules / 'tracking'
    ximg = modules / 'ximgproc'
    face = modules / 'face'
    flags = common + ['-I', work, '-D__OPENCV_BUILD']
    for mod in (ml, tracking, ximg, face, modules / 'text'):
        flags.extend(['-I', mod / 'include'])
    sources = [src / (name + '.cpp') for name in ('svm', 'jni', 'trackers', 'faces', 'superpixels', 'ocr')]
    def stage(folder, name, data):
        dest = work / folder / name
        dest.parent.mkdir(exist_ok=True)
        write(dest, data)
        if name.endswith('.cpp'):
            sources.append(dest)

    for name in ('svm.cpp', 'knearest.cpp', 'inner_functions.cpp', 'data.cpp', 'kdtree.cpp', 'kdtree.hpp', 'precomp.hpp'):
        data = (ml / 'src' / name).read_text(encoding='utf8')
        if name == 'precomp.hpp':
            data = patch(data, '#include "opencv2/core/core_c.h"', '')
        if name == 'svm.cpp':
            data = patch(data, 'CV_TERMCRIT_ITER+CV_TERMCRIT_EPS', 'TermCriteria::COUNT | TermCriteria::EPS')
            data = patch(data, 'cvError( cv::Error::StsBadArg, "SVM::getDefaultGrid", ', 'cv::error( cv::Error::StsBadArg, ')
            data = patch(data, 'GAMMA et al.)", __FILE__', 'GAMMA et al.)", "SVM::getDefaultGrid", __FILE__')
        # 5.0 creates a rank-one Mat from a std::vector. Keep old class
        # label / category shapes, including those serialized in trained models.
        if name in ('data.cpp', 'svm.cpp'):
            vectors = {'temp_class_labels': 'CV_32S'} if name == 'svm.cpp' else {
                'labels': 'CV_32S', 'counters': 'CV_32S', 'tempCatOfs': 'CV_32SC2',
                'tempCatMap': 'CV_32S', 'vtypes': 'CV_8U', 'vsymbolflags': 'CV_8U'}
            for v, element in vectors.items():
                data = patch(data, f'Mat({v})', f'Mat((int){v}.size(), 1, {element}, {v}.data())')
        stage('ml', name, data)

    # Only expose the recognizer declarations; unused facemark training needs a separate cascade header.
    api = (face / 'include/opencv2/face.hpp').read_text(encoding='utf8')
    api = api[:api.index('#include "opencv2/face/facemark.hpp"')].replace('"face/predict_collector.hpp"', '"opencv2/face/predict_collector.hpp"')
    stage('opencv2', 'face.hpp', api + '#endif\n')


    for name in ('eigen_faces', 'fisher_faces', 'lbph_faces', 'face_basic', 'facerec', 'predict_collector'):
        sources.append(face / 'src' / (name + '.cpp'))
    stage('ximg', 'precomp.hpp', """#include <opencv2/core.hpp>
#include <opencv2/imgproc.hpp>
#include <opencv2/ximgproc/slic.hpp>
#include <opencv2/ximgproc/seeds.hpp>
#include <opencv2/ximgproc/lsc.hpp>
#include <algorithm>
#include <map>
#include <vector>
#include <opencv2/core/private.hpp>
""")
    for name in ('slic.cpp', 'seeds.cpp', 'lsc.cpp'):
        stage('ximg', name, (ximg / 'src' / name).read_text(encoding='utf8'))

    # NM models use -1 for rejected glyphs. Never index a negative label or an empty sequence.
    stage('ocr', 'precomp.hpp', '#include <opencv2/text.hpp>\n#include <opencv2/geometry.hpp>\n')
    decoder = (modules / 'text/src/ocr_hmm_decoder.cpp').read_text(encoding='utf8')
    top = 'out_class.push_back((int)predictions.at<float>(0,0));'
    viterbi = 'Mat V = Mat::zeros((int)observations.size()'
    decoder = patch(decoder, top, 'if (predictions.at<float>(0,0) < 0) return;\n    ' + top)
    decoder = patch(decoder, viterbi, 'if (obs.empty()) continue;\n            ' + viterbi, 2)
    stage('ocr', 'ocr_hmm_decoder.cpp', decoder)

    names = """tracker feature featureColorName trackerKCF trackerMedianFlow onlineBoosting
trackerBoosting trackerBoostingModel trackerFeature trackerFeatureSet trackerSampler
trackerSamplerAlgorithm trackerStateEstimator tldDataset tldDetector tldEnsembleClassifier
tldModel tldTracker tldUtils tracking_utils""".split()
    # KCF/TLD use the CPU path. Their private OpenCL kernels aren't part of the 5.0 SDK.
    write(work / 'opencl_kernels_tracking.hpp', '// No private OpenCL kernels\n')
    write(work / 'tracking-config.hpp', '#include <cvconfig.h>\n#undef HAVE_OPENCL\n')
    flags.extend(['-I', tracking / 'src'])
    for name in names + ['TrackingFunctionPF.hpp']:
        file = name if name.endswith('.hpp') else name + '.cpp'
        code = (tracking / 'src' / file).read_text(encoding='utf8')
        if name in ('trackerBoostingModel', 'trackerFeature', 'trackerStateEstimator'):
            code = patch(code, 'CV_Error( -1,', 'CV_Error( cv::Error::StsError,')
        if file.endswith('.hpp'):
            code = patch(code, 'opencv2/imgproc/imgproc_c.h', 'opencv2/imgproc.hpp')
        stage('track', file, code)

    write(work / 'compiler.flags', '\n'.join(str(v) for v in flags))
    dependencies = [src / 'compat.hpp', Path(__file__), work / 'compiler.flags', build5 / 'cvconfig.h',
                    src5 / 'modules/core/include/opencv2/core/version.hpp', *work.rglob('*.hpp')]
    changed = max(dep.stat().st_mtime_ns for dep in dependencies)

    def compile_one(path):
        target = work / (path.parent.name + '_' + path.stem + '.o')
        log = target.with_suffix('.log')
        if not target.exists() or target.stat().st_mtime_ns < max(changed, path.stat().st_mtime_ns):
            with log.open('wb') as stderr:
                extra = ['-include', work / 'tracking-config.hpp'] if path.parent.name == 'track' else []
                res = subprocess.run(flags + extra + ['-c', path, '-o', target], stderr=stderr)
            if res.returncode:
                raise RuntimeError(str(log) + '\n' + log.read_text(errors='replace')[:800])
        return target
    with concurrent.futures.ThreadPoolExecutor(6) as pool:
        jobs = [pool.submit(compile_one, p) for p in sources]
        return [job.result() for job in jobs]


objects = extensions()
from cv5_caffe import build as caffe
from cv5_detectors import build as detectors
for name, build in [('caffe5', caffe), ('detectors5', detectors)]:
    out = obj / name
    out.mkdir(exist_ok=True)
    objects.extend(build(src5, build5, src4, contrib, out, common.copy(), engine))
symbols = obj / 'jni.map'
write(symbols, '{ global: Java_com_stardust_autojs_runtime_api_OpenCvLegacyJs_*; local: *; };\n')
modules = [build5 / 'lib' / abi / ('libopencv_' + key + '.so') for key in
           ('video', 'dnn', 'objdetect', 'features', 'imgcodecs', 'imgproc', 'geometry', 'flann', 'core')]
subprocess.run(common + ['-shared', '-static-libstdc++', '-Wl,-soname,' + lib,
               '-Wl,--gc-sections,--exclude-libs,ALL,-z,max-page-size=16384,-z,defs,-Bsymbolic,--as-needed',
               '-Wl,--version-script=' + str(symbols), '-Wl,--start-group', *objects, '-Wl,--end-group', *modules,
               '-lz', '-ldl', '-lm', '-llog', '-landroid', '-latomic', '-o', obj / lib], check=True)
subprocess.run([args.llvm / ('llvm-strip' + suffix), '--strip-unneeded', obj / lib], check=True)
dest = engine / 'jniLibs' / abi
dest.mkdir(parents=True, exist_ok=True)
shutil.copyfile(obj / lib, dest / lib)
models = engine / 'assets/opencv-cascades'
models.mkdir(parents=True, exist_ok=True)
for kind in ('haar', 'lbp'):
    for xml in (src4 / 'data' / (kind + 'cascades')).glob('*.xml'):
        (models / (xml.name + '.gz')).write_bytes(gzip.compress(xml.read_bytes(), mtime=0))
shutil.copyfile(src4 / 'LICENSE', models / 'LICENSE.txt')
print('Published', lib, (dest / lib).stat().st_size, 'bytes, models:', len(list(models.glob('*.gz'))))

