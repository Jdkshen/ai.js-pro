#include "compat.hpp"
#include <opencv2/imgproc.hpp>
#include <opencv2/tracking.hpp>
#include <opencv2/tracking/tracking_legacy.hpp>
#include <algorithm>
#include <cmath>
#include <iomanip>
#include <locale>
#include <sstream>

namespace aijs {
namespace {
using cv::legacy::TrackerBoosting;
using cv::legacy::TrackerKCF;
using cv::legacy::TrackerMedianFlow;
using cv::legacy::TrackerTLD;
using cv::FileNode;
using cv::Mat;
using cv::Rect2d;

struct TrackerState {
    cv::Ptr<cv::legacy::Tracker> tracker;
    cv::Size frameSize;
    Rect2d box;
};

void require(bool valid, const char* message) {
    if (!valid) throw std::invalid_argument(message);
}

double number(FileNode n, double lo, double hi) {
    const double v = double(n);
    require((n.isReal() || n.isInt()) && v >= lo && v <= hi, "Tracker: invalid numeric parameter");
    return v;
}

int integer(FileNode n, int lo, int hi) {
    const double v = number(n, lo, hi);
    require(std::floor(v) == v, "Tracker: expected an integer");
    return static_cast<int>(v);
}

std::string defaults(const std::string& name) {
    std::ostringstream out;
    out.imbue(std::locale::classic());
    out << std::setprecision(8) << "[";
    if (name == "KCF") {
        TrackerKCF::Params p;
        out << p.sigma << ',' << p.lambda << ',' << p.interp_factor << ',' << p.output_sigma_factor
            << ',' << p.pca_learning_rate << ',' << p.resize << ',' << p.split_coeff << ','
            << p.wrap_kernel << ',' << p.compress_feature << ',' << p.max_patch_size << ','
            << p.compressed_size << ',' << p.desc_pca << ',' << p.desc_npca << ',' << p.detect_thresh;
    } else if (name == "Boosting") {
        TrackerBoosting::Params p;
        out << p.numClassifiers << ',' << p.samplerOverlap << ',' << p.samplerSearchFactor
            << ',' << p.iterationInit << ',' << p.featureSetNumFeatures;
    } else {
        throw std::invalid_argument("Tracker: no parameter class for this algorithm");
    }
    out << "]";
    return out.str();
}

Mat sample(Mat input) {
    require(!input.empty() && input.depth() == CV_8U && input.dims == 2 &&
            input.total() <= 8388608 && input.cols <= 16384 && input.rows <= 16384,
            "Tracker: expected a nonempty 8-bit frame up to 8 Mi pixels");
    Mat frame;
    if (input.channels() == 1) cv::cvtColor(input, frame, cv::COLOR_GRAY2BGR);
    else if (input.channels() == 4) cv::cvtColor(input, frame, cv::COLOR_BGRA2BGR);
    else if (input.channels() == 3) frame = input.clone();
    else throw std::invalid_argument("Tracker: expected gray, BGR or BGRA");
    // MedianFlow keeps the preceding frame beyond the lifetime of the JNI call.
    return frame;
}

cv::Ptr<cv::legacy::Tracker> kcf(FileNode a, Rect2d box) {
    TrackerKCF::Params p;
    p.sigma = number(a["sigma"], 1e-7, 1e6);
    p.lambda = number(a["lambda"], 0, 1e6);
    p.interp_factor = number(a["interp_factor"], 0, 1);
    p.output_sigma_factor = number(a["output_sigma_factor"], 1e-7, 1e6);
    p.pca_learning_rate = number(a["pca_learning_rate"], 0, 1);
    p.resize = integer(a["resize"], 0, 1) != 0;
    p.split_coeff = integer(a["split_coeff"], 0, 1) != 0;
    p.wrap_kernel = integer(a["wrap_kernel"], 0, 1) != 0;
    p.compress_feature = integer(a["compress_feature"], 0, 1) != 0;
    p.max_patch_size = integer(a["max_patch_size"], 1, 16777216);
    p.compressed_size = integer(a["compressed_size"], 1, 11);
    p.desc_pca = integer(a["desc_pca"], 0, 3);
    p.desc_npca = integer(a["desc_npca"], 0, 3);
    p.detect_thresh = number(a["detect_thresh"], 0, 1);
    require((p.desc_pca | p.desc_npca) != 0, "KCF: select GRAY or CN descriptors");
    // 4.12 selects PCA from desc_pca, not from the old compress_feature flag.
    if (!p.compress_feature) {
        p.desc_npca |= p.desc_pca;
        p.desc_pca = 0;
    }
    int channels = (p.desc_pca & 1) + ((p.desc_pca & 2) ? 10 : 0);
    require(!channels || p.compressed_size <= channels, "KCF: compressed_size exceeds PCA channels");
    // KCF doubles the search rectangle in both axes and allocates many float planes.
    const bool downsample = p.resize && box.area() > p.max_patch_size;
    require(box.area() * (downsample ? 1 : 4) <= 262144, "KCF: search window too large");
    return TrackerKCF::create(p);
}

cv::Ptr<cv::legacy::Tracker> boosting(FileNode a, Rect2d box) {
    TrackerBoosting::Params p;
    p.numClassifiers = integer(a["numClassifiers"], 1, 256);
    p.iterationInit = integer(a["iterationInit"], 1, 256);
    p.samplerOverlap = number(a["samplerOverlap"], 0, 1);
    p.samplerSearchFactor = number(a["samplerSearchFactor"], 1.01, 8);
    p.featureSetNumFeatures = integer(a["featureSetNumFeatures"], 1, 4096);
    // StrongClassifierDirectSelection indexes ten weak features per base
    // classifier plus the initial exchange set, with unchecked array access.
    require(p.featureSetNumFeatures == p.numClassifiers * 10 + p.iterationInit,
            "Boosting: featureSetNumFeatures must equal numClassifiers * 10 + iterationInit");
    auto samples = [&](double size) {
        const double step = std::max(1., std::floor((1.0 - p.samplerOverlap) * size + 0.5));
        return std::ceil((p.samplerSearchFactor - 1.) * size / step) + 1.;
    };
    require(samples(box.width) * samples(box.height) * p.featureSetNumFeatures <= 16777216,
            "Boosting: too many sample features");
    return TrackerBoosting::create(p);
}

void checkTld(cv::Size frame, const Rect2d& box) {
    // TLD 4.12 draws initial negatives from a 20px scan grid until 300
    // examples are accepted. An empty/all-positive grid may never terminate.
    const double scale = 20.0 / std::min(box.width, box.height);
    const int w = static_cast<int>(box.width * 20 / std::min(box.width, box.height));
    const int h = static_cast<int>(box.height * 20 / std::min(box.width, box.height));
    const double zoom = std::max(1.0, scale);
    const int rows = cvRound(frame.height * zoom), cols = cvRound(frame.width * zoom);
    require(h < cols && w < rows && h < rows && w < cols, "TLD: invalid scan grid");
    require(double(rows) * cols / (w * h) <= 4096, "TLD: scan grid too large");
    const Rect2d target(box.x * zoom, box.y * zoom, box.width * zoom, box.height * zoom);
    int negatives = 0;
    for (double x = 0; x + w + 1 <= cols; x += 0.1 * w)
        for (double y = 0; y + h + 1 <= rows; y += 0.1 * h)
            if ((target & Rect2d(x, y, w, h)).empty() && ++negatives >= 300) return;
    throw std::invalid_argument("TLD: insufficient background for negative samples");
}

bool visible(const Rect2d& b, cv::Size size) {
    return std::isfinite(b.x) && std::isfinite(b.y) && std::isfinite(b.width) &&
           std::isfinite(b.height) && b.width >= 1 && b.height >= 1 &&
           b.x < size.width && b.y < size.height && b.x + b.width > 0 && b.y + b.height > 0;
}
} // namespace

std::string trackers(Call& c) {
    auto a = c.args;
    if (c.op == "tracker.defaults") return defaults(a["name"].string());
    if (c.op == "tracker.init") {
        Mat frame = sample(c.mat(0));
        auto state = std::make_shared<TrackerState>();
        auto& b = state->box;
        b.x = integer(a["x"], 0, frame.cols - 1);
        b.y = integer(a["y"], 0, frame.rows - 1);
        b.width = integer(a["width"], 8, frame.cols - static_cast<int>(b.x));
        b.height = integer(a["height"], 8, frame.rows - static_cast<int>(b.y));
        auto name = a["name"].string();
        auto& tracker = state->tracker;
        if (name == "KCF") tracker = kcf(a, b);
        else if (name == "Boosting") tracker = boosting(a, b);
        else if (name == "MedianFlow") {
            TrackerMedianFlow::Params p;
            if (!a["pointsInGrid"].empty()) p.pointsInGrid = integer(a["pointsInGrid"], 2, 32);
            tracker = TrackerMedianFlow::create(p);
        } else if (name == "TLD") {
            checkTld(frame.size(), b);
            tracker = TrackerTLD::create();
        } else throw std::invalid_argument("Unsupported tracker");
        if (!tracker->init(frame, b)) return "false";
        // KCF only learns the initial features on its first update. Use the
        // initialization frame, otherwise frame #2 becomes the template.
        if (name == "KCF" && !tracker->update(frame, b)) return "false";
        state->frameSize = frame.size();
        c.set(state);
        return "true";
    }
    if (c.op == "tracker.update") {
        auto state = c.get<TrackerState>();
        require(c.mat(0).size() == state->frameSize, "Tracker: frame size changed");
        auto frame = sample(c.mat(0));
        Rect2d b = state->box;
        if (!state->tracker->update(frame, b) || !visible(b, frame.size()))
            throw std::runtime_error("Tracker: target lost");
        state->box = b;
        return "[" + std::to_string(b.x) + "," + std::to_string(b.y) + "," +
               std::to_string(b.width) + "," + std::to_string(b.height) + "]";
    }
    throw std::invalid_argument("Unknown tracker operation");
}
} // namespace aijs
