#include "compat.hpp"
#include <opencv2/imgproc.hpp>
#include "detectors5.hpp"
#include <cmath>
#include <iomanip>
#include <locale>
#include <sstream>
#include <stdexcept>

namespace aijs {
namespace {
using cv::FileNode;
using cv::Size;
struct FeatureState {
    cv::Ptr<cv::Feature2D> detector;
    cv::Ptr<cv::MSER> mser;
    double colorDiversity = 0;
    cv::HOGDescriptor hog;
    std::vector<cv::KeyPoint> keys;
    Size imageSize;
    int octaves = 0;
    int layers = 0;
    int minDimension = 3;
};

void require(bool ok, const char* error) {
    if (!ok) throw std::invalid_argument(error);
}

double number(FileNode v, double lo = -1e12, double hi = 1e12) {
    require((v.isReal() || v.isInt()) && double(v) >= lo && double(v) <= hi, "Invalid feature parameter");
    return double(v);
}

int integer(FileNode v, int lo, int hi) {
    const double x = number(v, lo, hi);
    require(x == std::floor(x), "Expected an integer feature parameter");
    return static_cast<int>(x);
}

Size sizeArg(FileNode n, int lo = 1, int hi = 512) {
    require(n.isSeq() && n.size() == 2, "Expected [width,height]");
    return {integer(n[0],lo,hi),integer(n[1],lo,hi)};
}

template<class V, class Emit>
void array(std::ostream& out, const std::vector<V>& values, Emit emit) {
    out << '[';
    bool first = true;
    for (const auto& v : values) {
        if (!first) out << ',';
        first = false;
        emit(out, v);
    }
    out << ']';
}

template<class T>
void numbers(std::ostream& out, const std::vector<T>& values) {
    array(out, values, [](std::ostream& o, T v) {
        require(std::isfinite(v), "Non-finite HOG result");
        o << v;
    });
}

void point(std::ostream& out, cv::Point p) {
    out << '[' << p.x << ',' << p.y << ']';
}

void box(std::ostream& out, cv::Rect r) {
    out << '[' << r.x << ',' << r.y << ',' << r.width << ',' << r.height << ']';
}

void configureHog(cv::HOGDescriptor& h, FileNode a) {
    const auto w = sizeArg(a["winSize"]), b = sizeArg(a["blockSize"],1,128);
    const auto s = sizeArg(a["blockStride"],1,128), cell = sizeArg(a["cellSize"],1,128);
    const int bins = integer(a["nbins"],1,128);
    require(w.width >= b.width && w.height >= b.height &&
            !(b.width % cell.width) && !(b.height % cell.height) &&
            !((w.width - b.width) % s.width) && !((w.height - b.height) % s.height),
            "HOG block, stride, cell and window sizes do not match");
    const int block = (b.width / cell.width) * (b.height / cell.height) * bins;
    require(block >= 4 && block <= 4096 && 1LL * block * ((w.width-b.width)/s.width+1) *
        ((w.height-b.height)/s.height+1) <= 131072, "Unsupported HOG descriptor size");
    const double sigma = number(a["winSigma"],-1,1e5);
    h = cv::HOGDescriptor(w,b,s,cell,bins,integer(a["derivAperture"],1,31), sigma,
        static_cast<cv::HOGDescriptor::HistogramNormType>(integer(a["histogramNormType"],0,0)),
        number(a["L2HysThreshold"],0,1e5),integer(a["gammaCorrection"],0,1),
        integer(a["nlevels"],1,128),!a["signedGradient"].empty() && integer(a["signedGradient"],0,1));
}

void configureDetector(FeatureState& state, const std::string& type, FileNode a) {
    if (type == "HOG") {
        configureHog(state.hog,a);
    } else if (type == "AGAST") {
        state.minDimension = 7;
        state.detector = cv::AgastFeatureDetector::create(integer(a["threshold"],0,255),
            integer(a["nonmaxSuppression"],0,1),
            static_cast<cv::AgastFeatureDetector::DetectorType>(integer(a["type"],0,3)));
    } else if (type == "BRISK") {
        const int octaves = integer(a["octaves"],0,6);
        state.minDimension = 6 << octaves;
        state.detector = cv::BRISK::create(integer(a["thresh"],0,255), octaves,
                                           number(a["patternScale"],0.25,4));
    } else if (type == "SURF") {
        int oct = state.octaves = integer(a["nOctaves"],1,6);
        int layers = state.layers = integer(a["nOctaveLayers"],1,8);
        state.minDimension = std::max(16, 2 << oct);
        state.detector = cv::xfeatures2d::SURF::create(number(a["hessianThreshold"],0,1e12),
            oct,layers,integer(a["extended"],0,1),integer(a["upright"],0,1));
    } else if (type == "MSER") {
        const int minArea = integer(a["minArea"],1,16000000);
        const int blur = integer(a["edgeBlurSize"],0,31);
        require(!blur || (blur % 2), "MSER edgeBlurSize must be zero or odd");
        state.mser = cv::MSER::create(integer(a["delta"],1,255),minArea,
            integer(a["maxArea"],minArea,16000000),number(a["maxVariation"],0,100),
            number(a["minDiversity"],0,1),integer(a["maxEvolution"],1,10000),
            number(a["areaThreshold"],1,100),number(a["minMargin"],0,100),blur);
        state.colorDiversity = state.mser->getMinDiversity();
        state.detector = state.mser;
    } else if (type == "KAZE" || type == "AKAZE") {
        const int oct = state.octaves = integer(a["nOctaves"],1,6);
        const int layers = state.layers = integer(a["nOctaveLayers"],1,8);
        state.minDimension = 16;
        const auto diff = static_cast<cv::KAZE::DiffusivityType>(integer(a["diffusivity"],0,3));
        const auto threshold = number(a["threshold"],0,1e6);
        if (type == "KAZE") {
            state.detector = cv::KAZE::create(integer(a["extended"],0,1),integer(a["upright"],0,1),
                                                threshold,oct,layers,diff);
        } else {
            const int channels = integer(a["descriptorChannels"],1,3);
            const int bits = integer(a["descriptorSize"],0,162*channels);
            // OpenCV's M-LDB subset generator writes three channels per comparison.
            require(!bits || channels == 3,"AKAZE subsampling requires three descriptor channels");
            state.detector = cv::AKAZE::create(static_cast<cv::AKAZE::DescriptorType>(
                integer(a["descriptorType"],2,5)),bits,channels,threshold,oct,layers,diff);
        }
    } else throw std::invalid_argument("Unknown feature detector");
}

void runDetector(Call& c, FeatureState& state, cv::Mat img, std::ostream& out) {
    if (!state.mser && img.channels() == 3) {
        cv::Mat gray;
        cv::cvtColor(img,gray,cv::COLOR_BGR2GRAY);
        img = gray;
    }
    require(img.total()*state.octaves*state.layers <= 16000000, "Detector scale space too large");
    require(img.cols >= state.minDimension && img.rows >= state.minDimension,
            "Image too small for selected detector parameters");
    require(!state.mser || img.total() <= (img.channels() == 1 ? 4194304 : 1048576),
            "MSER image too large, crop or resize first");
    // In 5.0 the gray MSER pass also rejects var < minDiversity. The legacy
    // contract only applies this option to color images. An instance may
    // process alternating gray and color frames, so choose on every call.
    if (state.mser)
        state.mser->setMinDiversity(img.channels() == 1 ? 0.0 : state.colorDiversity);
    if (c.op == "feature.detect") {
        std::vector<cv::KeyPoint> keys;
        state.detector->detect(img,keys);
        require(keys.size() <= 32768, "Too many keypoints, increase threshold or crop image");
        array(out,keys,[](std::ostream& o, const cv::KeyPoint& k) {
            o << '[' << k.pt.x << ',' << k.pt.y << ',' << k.size << ',' << k.angle
              << ',' << k.response << ',' << k.octave << ',' << k.class_id << ']';
        });
        state.keys.swap(keys);
        state.imageSize = img.size();
    } else if (c.op == "feature.compute") {
        // KAZE indexes the octave pyramid by class_id. Use only native points
        // produced by detect on this instance, with the same image dimensions.
        const auto ids = c.args["ids"];
        require(ids.isSeq() && ids.size() <= 32768 && img.size() == state.imageSize,
                "Use keypoints from detect with the same image size");
        std::vector<cv::KeyPoint> keys;
        for (auto v : ids) keys.push_back(state.keys.at(integer(v,0,int(state.keys.size())-1)));
        cv::Mat desc;
        if (!keys.empty()) state.detector->compute(img,keys,desc);
        c.out(0,desc);
        out << "null";
    } else if (c.op == "feature.regions" && state.mser) {
        std::vector<std::vector<cv::Point>> regions;
        std::vector<cv::Rect> boxes;
        state.mser->detectRegions(img,regions,boxes);
        size_t total = 0;
        for (auto& r : regions) total += r.size();
        require(total <= 300000, "Too many MSER region points, crop image or adjust area");
        out << '[';
        array(out,regions,[](std::ostream& o, const std::vector<cv::Point>& pts) {array(o,pts,point);});
        out << ',';
        array(out,boxes,box);
        out << ']';
    } else throw std::invalid_argument("Unsupported detector method");
}

void setWeights(cv::HOGDescriptor& h, FileNode weights) {
    const size_t size = h.getDescriptorSize();
    require(weights.isSeq() && (weights.size() == size || weights.size() == size+1),
            "HOG SVM detector size mismatch");
    std::vector<float> values;
    for (auto v : weights) values.push_back(number(v));
    h.setSVMDetector(values);
}

std::vector<cv::Point> locations(FileNode a) {
    require(a.isSeq() && a.size() <= 100000, "Invalid HOG search locations");
    std::vector<cv::Point> pts;
    for (auto p : a) {
        auto s = sizeArg(p,-65536,65536);
        pts.emplace_back(s.width,s.height);
    }
    return pts;
}

void group(cv::HOGDescriptor& h, FileNode a, std::ostream& out) {
    auto rects = a["rects"], weights = a["weights"];
    require(rects.isSeq() && rects.size() <= 4096 && weights.isSeq() &&
        weights.size() == rects.size(),"Expected equally many rectangles and weights");
    std::vector<cv::Rect> boxes;
    std::vector<double> scores;
    for (auto v : rects) {
        require(v.isSeq() && v.size()==4,"Expected [x,y,width,height]");
        boxes.emplace_back(integer(v[0],-1000000,1000000),integer(v[1],-1000000,1000000),
                           integer(v[2],1,1000000),integer(v[3],1,1000000));
    }
    for (auto v : weights) scores.push_back(number(v));
    h.groupRectangles(boxes,scores,integer(a["group"],0,65535),number(a["eps"],0,100));
    array(out,boxes,box);
}

void multiscaleROI(cv::HOGDescriptor& h, const cv::Mat& img, FileNode a, double hit, std::ostream& out) {
    // The legacy signature has no ROI argument. Generate valid window origins
    // for each pyramid level in ascending scale order (required by OpenCV).
    std::vector<cv::DetectionROI> rois;
    double scale = 1.0;
    size_t windows = 0;
    for (int i = 0; i < h.nlevels; ++i, scale *= 1.05) {
        const int xmax = cvRound(img.cols/scale) - h.winSize.width;
        const int ymax = cvRound(img.rows/scale) - h.winSize.height;
        if (xmax < 0 || ymax < 0) break;
        windows += size_t(xmax/h.blockStride.width+1) * (ymax/h.blockStride.height+1);
        require(windows <= 250000, "Too many HOG detection windows");
        rois.emplace_back();
        auto& r = rois.back();
        r.scale = scale;
        for (int y = 0; y <= ymax; y += h.blockStride.height)
            for (int x = 0; x <= xmax; x += h.blockStride.width)
                r.locations.emplace_back(x,y);
    }
    std::vector<cv::Rect> found;
    if (!rois.empty()) h.detectMultiScaleROI(img,found,rois,hit,integer(a["group"],0,65535));
    array(out,found,box);
}

int alignment(int x, int y) {
    while (y) {
        int z = x % y;
        x = y;
        y = z;
    }
    require((x & (x-1)) == 0,"OpenCV HOG cache alignment must be a power of two");
    return x;
}

void hogImage(Call& c, cv::HOGDescriptor& h, const cv::Mat& img, std::ostream& out) {
    const auto a = c.args;
    const auto pad = sizeArg(a["padding"],0,256);
    if (c.op == "feature.gradient") {
        cv::Mat grad, angle;
        h.computeGradient(img,grad,angle,pad,sizeArg(a["paddingBR"],0,256));
        c.out(0,grad);
        c.out(1,angle);
        out << "null";
        return;
    }
    const bool multi = c.op == "feature.multi";
    auto stride = a["stride"].empty() ? (multi ? h.blockStride : h.cellSize) : sizeArg(a["stride"]);
    const int ax = alignment(stride.width,h.blockStride.width);
    const int ay = alignment(stride.height,h.blockStride.height);
    const int w = img.cols + 2*((pad.width+ax-1)/ax*ax);
    const int ht = img.rows + 2*((pad.height+ay-1)/ay*ay);
    const int block = h.blockSize.area()/h.cellSize.area()*h.nbins;
    require(1LL*(w/ax+1)*(h.winSize.height/ay+1)*block <= 8000000, "HOG cache too large");
    require(w >= h.winSize.width && ht >= h.winSize.height,"Image smaller than HOG window");
    const size_t windows = size_t((w-h.winSize.width)/stride.width+1) *
                           ((ht-h.winSize.height)/stride.height+1);
    const auto pts = locations(a["locations"]);
    if (c.op == "feature.hogCompute") {
        require((pts.empty() ? windows : pts.size()) * h.getDescriptorSize() <= 500000,
                "Too many HOG descriptors, increase winStride or specify locations");
        std::vector<float> descriptors;
        h.compute(img,descriptors,stride,pad,pts);
        numbers(out,descriptors);
        return;
    }
    require(!h.svmDetector.empty() && h.checkDetectorSize(), "Use setSVMDetector before HOG detection");
    require(windows <= 250000 || !pts.empty(),"Too many HOG detection windows");
    const auto hit = number(a["hit"]);
    std::vector<double> scores;
    if (c.op == "feature.multiROI") {
        multiscaleROI(h,img,a,hit,out);
        return;
    }
    out << '[';
    if (multi) {
        std::vector<cv::Rect> found;
        h.detectMultiScale(img,found,scores,hit,stride,pad,number(a["scale"],1,100),
                           number(a["group"],0,65535),integer(a["mean"],0,1));
        array(out,found,box);
    } else {
        std::vector<cv::Point> found;
        if (c.op == "feature.roi") h.detectROI(img,pts,found,scores,hit,stride,pad);
        else if (c.op == "feature.hogDetect") h.detect(img,found,scores,hit,stride,pad,pts);
        else throw std::invalid_argument("Unknown HOG operation");
        array(out,found,point);
    }
    out << ',';
    numbers(out,scores);
    out << ']';
}

void loadHog(cv::HOGDescriptor& h, const std::string& path, std::ostream& out) {
    cv::FileStorage fs(path,cv::FileStorage::READ);
    require(fs.isOpened(),"Cannot open HOG model");
    const auto node = fs.getFirstTopLevelNode();
    cv::HOGDescriptor candidate;
    configureHog(candidate,node);
    if (!node["SVMDetector"].empty()) setWeights(candidate,node["SVMDetector"]);
    candidate.copyTo(h);
    out << '[' << h.winSize.width << ',' << h.winSize.height << ','
        << h.blockSize.width << ',' << h.blockSize.height << ','
        << h.blockStride.width << ',' << h.blockStride.height << ','
        << h.cellSize.width << ',' << h.cellSize.height << ','
        << h.nbins << ',' << h.derivAperture << ',' << h.winSigma << ',' << int(h.histogramNormType)
        << ',' << h.L2HysThreshold << ',' << h.gammaCorrection << ',' << h.nlevels << ','
        << h.signedGradient << ']';
}
} // namespace

std::string features(Call& c) {
    const auto a = c.args;
    if (c.op == "feature.create") {
        auto state = std::make_shared<FeatureState>();
        configureDetector(*state,std::string(a["kind"]),a);
        c.set(state);
        return "null";
    }
    auto state = c.get<FeatureState>();
    auto& h = state->hog;
    std::ostringstream out;
    out.imbue(std::locale::classic());
    out << std::setprecision(10);
    if (c.op == "feature.defaultPeople") numbers(out,h.getDefaultPeopleDetector());
    else if (c.op == "feature.daimlerPeople") numbers(out,h.getDaimlerPeopleDetector());
    else if (c.op == "feature.check") return h.checkDetectorSize() ? "true" : "false";
    else if (c.op == "feature.setWeights") {
        setWeights(h,a["weights"]);
        return "null";
    } else if (c.op == "feature.load") loadHog(h,std::string(a["path"]),out);
    else if (c.op == "feature.save") {
        cv::FileStorage fs(std::string(a["path"]),cv::FileStorage::WRITE);
        require(fs.isOpened(),"Cannot create HOG model");
        h.write(fs,"hog");
        fs.release();
        return "null";
    } else if (c.op == "feature.group") group(h,a,out);
    else {
        cv::Mat img = c.mat(0);
        require(!img.empty() && img.dims == 2 && img.depth() == CV_8U &&
            (img.channels() == 1 || img.channels() == 3 || img.channels() == 4),
            "Expected CV_8UC1, CV_8UC3 or CV_8UC4");
        require(img.rows >= 3 && img.cols >= 3 && img.rows <= 16384 && img.cols <= 10000 &&
            img.total() <= 8388608, "Unsupported feature image dimensions");
        if (img.channels() == 4) {
            cv::Mat bgr;
            cv::cvtColor(img,bgr,cv::COLOR_BGRA2BGR);
            img = bgr;
        }
        if (state->detector) runDetector(c,*state,img,out);
        else hogImage(c,h,img,out);
    }
    return out.str();
}
} // namespace aijs
