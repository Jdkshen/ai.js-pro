"""Build Caffe model import and GOTURN on the OpenCV 5 DNN/Mat ABI.

The 5.0 source tree ships the Caffe protocol and readers, but no graph
importer or tracker. Port those two algorithms from 4.12 *source only*.
Do not include 4.x module headers or link a second OpenCV runtime.
"""
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import subprocess


def _stage(path, text):
    if not path.is_file() or path.read_text(encoding="utf-8") != text:
        path.write_text(text, encoding="utf-8")


def build(src5, build5, src4, contrib, out, common, engine):
    out.mkdir(parents=True, exist_ok=True)
    dnn = src5 / "modules/dnn"
    protobuf = build5 / "3rdparty/lib/arm64-v8a/liblibprotobuf.a"
    if not protobuf.is_file():
        raise FileNotFoundError(f"Build the OpenCV 5 bundled protobuf target first: {protobuf}")

    # Declare only the removed GOTURN class. The base tracker, layer API,
    # cv::Mat and cv::Ptr come from the same 5.0 headers as the host.
    video = src4 / "modules/video"
    header = (video / "include/opencv2/video/tracking.hpp").read_text(encoding="utf-8")
    start = header.index("class CV_EXPORTS_W TrackerGOTURN : public Tracker")
    end = header.index("\n};", start) + 3
    _stage(out / "goturn5.hpp", """// Derived from OpenCV modules/video/include/opencv2/video/tracking.hpp.
// See LICENSE in the OpenCV source distribution.
#pragma once
#include <opencv2/core/version.hpp>
#if CV_VERSION_MAJOR != 5
#error "GOTURN must use OpenCV 5"
#endif
#include <opencv2/dnn.hpp>
#include <opencv2/imgproc.hpp>
#include <opencv2/video/tracking.hpp>
namespace cv {
namespace dnn {
CV__DNN_INLINE_NS_BEGIN
Net readNetFromCaffe(const String&, const String&);
CV__DNN_INLINE_NS_END
}
""" + header[start:end] + "\n}\n")
    includes = """#include <opencv2/core.hpp>
#include <opencv2/core/utils/trace.hpp>
#include <opencv2/dnn.hpp>
#include <opencv2/dnn/shape_utils.hpp>
#include <iostream>
#include <sstream>
#include <algorithm>
"""
    sources = [engine / "cpp/opencv-compat/caffe.cpp", dnn / "misc/caffe/opencv-caffe.pb.cc"]
    for src, prefix in [
        (dnn / "src/caffe/caffe_io.cpp", includes),
        (src4 / "modules/dnn/src/caffe/caffe_importer.cpp", includes),
        (video / "src/tracking/tracker_goturn.cpp", '#include "goturn5.hpp"'),
    ]:
        code = src.read_text(encoding="utf-8")
        pch = '#include "../precomp.hpp"'
        if code.count(pch) != 1:
            raise ValueError(f"Unexpected upstream file: {src}")
        code = code.replace(pch, prefix)
        if src.name == "tracker_goturn.cpp":
            # The tracker reads four floats directly. A data-dependent model
            # can pass the initial zero-image probe and later change its output.
            pred = 'Mat resMat = net.forward("scale").reshape(1, 1);'
            if code.count(pred) != 1:
                raise ValueError(f"Unexpected GOTURN prediction code: {src}")
            code = code.replace(pred, """Mat resMat = net.forward("scale");
    if (resMat.type() != CV_32FC1 || resMat.total() != 4 || !checkRange(resMat))
        CV_Error(Error::StsBadArg, "GOTURN: expected four finite scale coordinates");
    resMat = resMat.reshape(1, 1);""")
        dest = out / src.name
        _stage(dest, code)
        sources.append(dest)

    args = [*common, "-DHAVE_PROTOBUF=1", "-DNDEBUG", "-I", out,
            "-I", dnn / "src/caffe", "-I", dnn / "misc/caffe",
            "-isystem", src5 / "3rdparty/protobuf/src"]
    _stage(out / "caffe.flags", "\n".join(map(str, args)))
    latest = max(p.stat().st_mtime_ns for p in (
        Path(__file__), out / "caffe.flags", out / "goturn5.hpp",
        engine / "cpp/opencv-compat/compat.hpp", dnn / "misc/caffe/opencv-caffe.pb.h",
        dnn / "src/caffe/caffe_io.hpp", dnn / "src/caffe/glog_emulator.hpp", protobuf,
    ))

    def compile_one(source):
        obj = out / (source.name + ".o")
        if not obj.exists() or obj.stat().st_mtime_ns < max(latest, source.stat().st_mtime_ns):
            subprocess.run([*args, "-c", source, "-o", obj], check=True)
        return obj

    with ThreadPoolExecutor(max_workers=3) as pool:
        return [*pool.map(compile_one, sources), protobuf]
