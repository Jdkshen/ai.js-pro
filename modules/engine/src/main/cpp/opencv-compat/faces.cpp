#include "compat.hpp"
#include <opencv2/face.hpp>
#include <opencv2/imgproc.hpp>
#include <cmath>
#include <iomanip>
#include <limits>
#include <locale>
#include <set>
#include <sstream>

namespace aijs {
namespace {
using namespace cv::face;
using cv::Mat;
using cv::FileNode;
using cv::Ptr;

void require(bool ok, const char* message) {
    if (!ok) throw std::invalid_argument(message);
}

struct Faces {
    Ptr<FaceRecognizer> model;
    std::vector<Mat> samples;
    std::vector<int> labels;
    cv::Size trainedSize;
};

constexpr size_t maxSamples = 512;
constexpr size_t maxPixels = 4u << 20;

size_t bins(int radius, int neighbors, int gx, int gy) {
    require(radius >= 1 && radius <= 256 && neighbors >= 1 && neighbors <= 16 &&
            gx >= 1 && gx <= 128 && gy >= 1 && gy <= 128, "LBPH: invalid radius, neighbors or grid");
    size_t n = (size_t(1) << neighbors) * gx * gy;
    require(n <= (1u<<20), "LBPH: histogram too large");
    return n;
}

Ptr<FaceRecognizer> makeModel(const FileNode& a) {
    std::string kind = a["kind"].string();
    double threshold = a["threshold"].empty() ? std::numeric_limits<double>::max() : double(a["threshold"]);
    require(std::isfinite(threshold) && threshold >= 0, "FaceRecognizer: invalid threshold");
    if (kind == "lbph") {
        int r=a["radius"], n=a["neighbors"], x=a["grid_x"], y=a["grid_y"];
        bins(r,n,x,y);
        return LBPHFaceRecognizer::create(r,n,x,y,threshold);
    }
    int count = int(a["num_components"]);
    require(count >= 0, "FaceRecognizer: invalid component count");
    if (kind == "eigen") return EigenFaceRecognizer::create(count,threshold);
    if (kind == "fisher") return FisherFaceRecognizer::create(count,threshold);
    if (kind == "auto") return LBPHFaceRecognizer::create();
    throw std::invalid_argument("Unknown recognizer");
}

Mat sample(const Mat& in, const Ptr<FaceRecognizer>& model) {
    require(!in.empty() && in.depth() == CV_8U && in.channels()!=2 && in.total() <= maxPixels,
            "FaceRecognizer: expected nonempty gray/BGR/BGRA 8-bit sample up to 4 megapixels");
    if (auto lbph = model.dynamicCast<LBPHFaceRecognizer>()) {
        int border = 2 * lbph->getRadius();
        require(in.cols >= border + lbph->getGridX() && in.rows >= border + lbph->getGridY(),
                "LBPH: image too small for radius and grid");
    }
    if (in.channels()==1) return in;
    Mat gray;
    cv::cvtColor(in,gray,cv::COLOR_BGR2GRAY);
    return gray;
}

void checkModel(const Ptr<FaceRecognizer>& model) {
    require(!model->empty() && std::isfinite(model->getThreshold()) && model->getThreshold()>=0,
            "FaceRecognizer: invalid model");
    Mat labels;
    if (auto lbph = model.dynamicCast<LBPHFaceRecognizer>()) {
        size_t n = bins(lbph->getRadius(),lbph->getNeighbors(),lbph->getGridX(),lbph->getGridY());
        labels=lbph->getLabels();
        auto hist=lbph->getHistograms();
        require(hist.size()==labels.total() && n*hist.size()<=(16u<<20), "LBPH: invalid histogram count");
        for (const auto& h : hist)
            require(h.type()==CV_32F && h.rows==1 && h.total()==n && cv::checkRange(h), "LBPH: invalid histogram");
    } else {
        auto basic = model.dynamicCast<BasicFaceRecognizer>();
        labels=basic->getLabels();
        auto basis=basic->getEigenVectors(), mean=basic->getMean();
        auto projections=basic->getProjections();
        require(!basis.empty() && basis.type()==CV_64F && mean.type()==CV_64F &&
                mean.total()==size_t(basis.rows) && mean.total()<=maxPixels && cv::checkRange(basis) &&
                cv::checkRange(mean) && projections.size()==labels.total(), "FaceRecognizer: invalid projection basis");
        for (const auto& p : projections)
            require(p.type()==CV_64F && p.rows==1 && p.cols==basis.cols && cv::checkRange(p),
                    "FaceRecognizer: invalid projection");
    }
    require(labels.type()==CV_32S && labels.checkVector(1)>0 && labels.total()<=maxSamples,
            "FaceRecognizer: invalid labels");
}

Ptr<FaceRecognizer> loadModel(const FileNode& args) {
    cv::FileStorage fs(args["path"].string(),cv::FileStorage::READ);
    require(fs.isOpened(), "FaceRecognizer: cannot open model");
    FileNode root = fs.getFirstTopLevelNode();
    require(!root.empty() && root.isMap(), "FaceRecognizer: invalid file");
    std::string kind=args["kind"].string();
    Ptr<FaceRecognizer> model;
    if (kind=="auto") {
        if (root.name()=="opencv_eigenfaces") model=EigenFaceRecognizer::create();
        else if (root.name()=="opencv_fisherfaces") model=FisherFaceRecognizer::create();
        else if (root.name()=="opencv_lbphfaces") model=LBPHFaceRecognizer::create();
    } else model=makeModel(args);
    require(model && root.name()==model->getDefaultName(), "FaceRecognizer: model type mismatch");
    model->read(root);
    // OpenCV's backwards-compatible reader otherwise resets an explicit zero to DBL_MAX.
    if (!root["threshold"].empty()) model->setThreshold(double(root["threshold"]));
    checkModel(model);
    return model;
}
} // namespace

std::string faces(Call& c) {
    const auto a=c.args;
    if (c.op=="face.create" || c.op=="face.load") {
        auto state=std::make_shared<Faces>();
        state->model=c.op=="face.load" ? loadModel(a) : makeModel(a);
        c.set(state);
        return "null";
    }
    auto state=c.get<Faces>();
    auto& images=state->samples;
    auto& labels=state->labels;
    auto& model=state->model;
    if (c.op=="face.add") {
        auto batch=a["labels"];
        size_t count=batch.size()+images.size();
        require(batch.isSeq() && batch.size()>0 && batch.size()<=c.input.size() && count<=maxSamples,
                "FaceRecognizer: invalid training batch");
        if (auto lbph=model.dynamicCast<LBPHFaceRecognizer>()) {
            auto n=bins(lbph->getRadius(),lbph->getNeighbors(),lbph->getGridX(),lbph->getGridY());
            require(n*count<=(16u<<20), "LBPH: training histograms exceed 64 MiB");
        }
        for (size_t i=0;i<batch.size();++i) {
            Mat gray=sample(c.mat(i),model);
            require(batch[int(i)].isInt(), "FaceRecognizer: labels must be integers");
            require(images.empty() || images.front().size()==gray.size(), "FaceRecognizer: training sizes differ");
            require(count*gray.total()<=maxPixels, "FaceRecognizer: training data exceeds 4 megapixels");
            images.push_back(gray);
            labels.push_back(int(batch[int(i)]));
        }
    } else if (c.op=="face.train") {
        require(!images.empty(), "FaceRecognizer: empty training set");
        if (model.dynamicCast<FisherFaceRecognizer>()) {
            size_t classes=std::set<int>(labels.begin(),labels.end()).size();
            require(classes>=2 && images.size()>classes && images.size()-classes >= classes-1 &&
                    images.front().total()>=classes-1, "FisherFaceRecognizer: need multiple classes and enough samples");
        }
        model->train(images,labels);
        state->trainedSize=images.front().size();
        images.clear();
        labels.clear();
        checkModel(model);
    } else if (c.op=="face.predict") {
        require(!model->empty(), "FaceRecognizer: train or load before prediction");
        auto gray=sample(c.mat(0),model);
        require(state->trainedSize.empty() || state->trainedSize==gray.size(), "FaceRecognizer: wrong image size");
        int label;
        double distance;
        model->predict(gray,label,distance);
        require(std::isfinite(distance), "FaceRecognizer: non-finite prediction");
        std::ostringstream result;
        result.imbue(std::locale::classic());
        result << "{\"label\":" << label << ",\"confidence\":" << std::setprecision(17) << distance << "}";
        return result.str();
    } else if (c.op=="face.save") {
        require(!model->empty(), "FaceRecognizer: train or load before saving");
        model->write(a["path"].string());
    } else throw std::invalid_argument("Unknown face operation");
    return "null";
}
} // namespace aijs
