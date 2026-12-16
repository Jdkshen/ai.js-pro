#include "compat.hpp"
#include <opencv2/ximgproc/lsc.hpp>
#include <opencv2/ximgproc/seeds.hpp>
#include <opencv2/ximgproc/slic.hpp>
#include <algorithm>
#include <cmath>

namespace aijs {
namespace {
using namespace cv::ximgproc;

struct Segmentation {
    cv::Ptr<SuperpixelLSC> lsc;
    cv::Ptr<SuperpixelSLIC> slic;
    cv::Ptr<SuperpixelSEEDS> seeds;
    cv::Mat seedsInput;
    bool ready = false;

    int count() const {
        if (slic) return slic->getNumberOfSuperpixels();
        if (lsc) return lsc->getNumberOfSuperpixels();
        return seeds->getNumberOfSuperpixels();
    }

    void iterate(int n) {
        ready = false;
        if (slic) slic->iterate(n);
        else if (lsc) lsc->iterate(n);
        else seeds->iterate(seedsInput,n);
        ready = true;
    }

    cv::Mat snapshot(bool contour) const {
        // SEEDS leaves its labels uninitialized until iterate fills them.
        if (!ready) throw std::logic_error("Call iterate() before reading superpixel results");
        cv::Mat result;
        if (contour) {
            if (slic) slic->getLabelContourMask(result);
            else if (lsc) lsc->getLabelContourMask(result);
            else seeds->getLabelContourMask(result);
        } else {
            if (slic) slic->getLabels(result);
            else if (lsc) lsc->getLabels(result);
            else seeds->getLabels(result);
        }
        return result;
    }
};

double param(cv::FileNode args, const char* name, double lo, double hi, bool isInt = true) {
    auto v = args[name];
    if (v.isReal() || v.isInt()) {
        const double x = double(v);
        if (x >= lo && x <= hi && (!isInt || std::floor(x) == x)) return x;
    }
    throw std::invalid_argument(std::string("Invalid superpixel parameter: ") + name);
}

void checkSeedsGrid(const cv::Mat& image, int count, int levels, int bins) {
    // Match SEEDS' own grid rounding before it allocates the histogram pyramid.
    // Its updateLabels() needs a valid parent level even on very narrow images.
    const int columns = image.cols, rows = image.rows;
    const int h = int(std::sqrt(float(count)*rows/columns));
    const int w = h*columns/rows;
    if (w <= 0 || h <= 0 || w*2 > columns || h*2 > rows)
        throw std::invalid_argument("SEEDS needs two or more grid levels, adjust num_superpixels");
    int scale = 1 << (levels-1);
    while (w*scale > columns || h*scale > rows) scale /= 2;
    const int stepX = int(std::ceil(float(columns)/w/scale));
    const int stepY = int(std::ceil(float(rows)/h/scale));
    int nx = columns/stepX, ny = rows/stepY;
    if (nx < scale || ny < scale)
        throw std::invalid_argument("SEEDS grid too small, reduce num_levels");
    int histogram = 1;
    for (int i=0; i<image.channels(); ++i) histogram *= bins;
    // OpenCV aligns each float histogram to 64 bytes.
    const int stride = (histogram+15) & ~15;
    int64_t cells = 0;
    for (; scale; scale/=2, nx/=2, ny/=2) cells += int64_t(nx)*ny;
    if (cells * stride > (16LL<<20))
        throw std::invalid_argument("SEEDS histograms exceed 64 MiB, reduce bins or levels");
}

std::shared_ptr<Segmentation> create(cv::Mat img, cv::FileNode args) {
    if (img.empty() || img.dims != 2 || img.cols < 4 || img.rows < 4 ||
        img.cols > 8192 || img.rows > 8192 || img.total() > 4194304 ||
        (img.channels() != 1 && img.channels() != 3 && img.channels() != 4) ||
        (img.depth() != CV_8U && img.depth() != CV_16U && img.depth() != CV_32F))
        throw std::invalid_argument("Superpixels require a 1/3/4 channel 8U, 16U or 32F image (4..8192 per side, max 4 MP)");
    const auto kind = args["kind"].string();
    if (img.depth() == CV_32F && !cv::checkRange(img,true,nullptr,0,
            kind == "SEEDS" ? 1.00000001 : 65536.0))
        throw std::invalid_argument("Expected nonnegative float image, SEEDS values must be in [0,1]");
    auto state = std::make_shared<Segmentation>();
    if (kind == "SEEDS") {
        const int count = int(param(args,"num_superpixels",10,131072));
        const int levels = int(param(args,"num_levels",2,12));
        const int bins = int(param(args,"histogramBins",1,32));
        checkSeedsGrid(img,count,levels,bins);
        state->seeds = createSuperpixelSEEDS(img.cols,img.rows,img.channels(),count,levels,
            int(param(args,"prior",0,5)),bins,param(args,"doubleStep",0,1)!=0);
        // The Mat received through the JNI bridge is valid only during this call.
        state->seedsInput = img.clone();
    } else {
        const int region = int(param(args,"regionSize",2,std::min(img.cols,img.rows)));
        const int n = int(img.total()/(region*region));
        if (n > 131072) throw std::invalid_argument("Increase regionSize or crop the image");
        if (kind == "SLIC") {
            const int algorithm = int(param(args,"algorithm",SLIC,MSLIC));
            state->slic = createSuperpixelSLIC(img,algorithm,region,
                                               float(param(args,"ruler",1e-6,1e6,false)));
        } else if (kind == "LSC") {
            const int nx = int(std::sqrt(double(n)*img.cols/img.rows));
            if (nx < 1 || nx > img.cols || n < nx || n/nx > img.rows)
                throw std::invalid_argument("LSC regionSize too large for this aspect ratio");
            // LSC normalizes every color by its global maximum. A uniformly
            // black image has no color contrast, so use a uniform nonzero level.
            if (cv::norm(img,cv::NORM_INF) == 0)
                img = cv::Mat(img.size(),img.type(),cv::Scalar::all(1));
            state->lsc = createSuperpixelLSC(img,region,
                                             float(param(args,"ratio",1e-6,1e3,false)));
        } else throw std::invalid_argument("Unknown superpixel algorithm");
    }
    if (state->count() <= 0) throw std::runtime_error("Empty superpixel grid");
    return state;
}
} // namespace

std::string superpixels(Call& c) {
    if (c.op == "superpixel.create") {
        auto state = create(c.mat(0),c.args);
        c.set(state);
        return std::to_string(state->count());
    }
    auto state = c.get<Segmentation>();
    if (c.op == "superpixel.iterate") {
        state->iterate(int(param(c.args,"iterations",1,100)));
        return std::to_string(state->count());
    }
    if (c.op == "superpixel.labels" || c.op == "superpixel.contour") {
        c.out(0,state->snapshot(c.op == "superpixel.contour"));
        return "null";
    }
    throw std::invalid_argument("Unknown superpixel operation");
}
} // namespace aijs
