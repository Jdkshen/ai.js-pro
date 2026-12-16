#include "compat.hpp"
#include <opencv2/ml.hpp>
#include <array>
#include <cfloat>
#include <climits>
#include <cmath>
#include <iomanip>
#include <locale>
#include <sstream>
#include <stdexcept>
#include <vector>

namespace aijs {
namespace {
using cv::ml::SVM;
using cv::ml::ParamGrid;
using cv::ml::TrainData;
using cv::Mat;
using cv::FileNode;

struct Machine {
    cv::Ptr<SVM> model = SVM::create();
};

void require(bool ok, const char* message) {
    if (!ok) throw std::invalid_argument(message);
}

std::string scalar(double x) {
    if (!std::isfinite(x)) throw std::runtime_error("SVM: non-finite result");
    std::ostringstream stream;
    stream.imbue(std::locale::classic());
    stream << std::setprecision(17) << x;
    return stream.str();
}

Mat floats(Mat m) {
    require(m.dims == 2 && !m.empty() && m.channels() == 1,
            "SVM: expected nonempty single-channel Mat");
    Mat f;
    m.convertTo(f, CV_32F);
    require(cv::checkRange(f), "SVM: invalid numeric data");
    return f;
}

template<typename T>
Mat vectorArg(FileNode a, int maxCount, double bound) {
    if (a.empty() || a.size() == 0) return {};
    require(a.isSeq() && a.size() <= static_cast<size_t>(maxCount), "TrainData: invalid vector length");
    std::vector<T> v;
    for (auto n : a) {
        double x = static_cast<double>(n);
        require(x >= 0 && x < bound && (bound == FLT_MAX || std::floor(x) == x),
                "TrainData: invalid vector value or index");
        v.push_back(static_cast<T>(x));
    }
    // Mat(vector) is rank 1 on OpenCV 5. The public TrainData contract
    // and the imported ML implementation use explicit N x 1 columns.
    return Mat(static_cast<int>(v.size()), 1, cv::traits::Type<T>::value, v.data()).clone();
}

cv::Ptr<TrainData> trainingData(Call& c) {
    FileNode a = c.args;
    int layout = static_cast<int>(a["layout"]);
    require(layout == cv::ml::ROW_SAMPLE || layout == cv::ml::COL_SAMPLE, "TrainData: invalid layout");
    Mat x = floats(c.mat(0)), y = c.mat(1);
    int count = layout == cv::ml::ROW_SAMPLE ? x.rows : x.cols;
    int vars = layout == cv::ml::ROW_SAMPLE ? x.cols : x.rows;
    require(y.checkVector(1, -1, false) == count && (y.type() == CV_32F || y.type() == CV_32S)
            && cv::checkRange(y), "TrainData: expected one CV_32S or CV_32F response per sample");
    Mat vi = vectorArg<int>(a["varIdx"], vars, vars);
    Mat si = vectorArg<int>(a["sampleIdx"], count, count);
    Mat weights = vectorArg<float>(a["sampleWeights"], count, FLT_MAX);
    Mat types = vectorArg<unsigned char>(a["varType"], vars + 1, 2);
    require(weights.empty() || weights.rows == count, "TrainData: invalid sampleWeights length");
    require(types.empty() || types.rows == vars + 1, "TrainData: invalid varType length");
    // OpenCV applies sampleIdx to response rows even for COL_SAMPLE and
    // single-row labels. Store one response per row for both layouts.
    return TrainData::create(x, layout, y.clone().reshape(1, count), vi, si, weights, types);
}

cv::Ptr<SVM> configured(Call& c, const cv::Ptr<SVM>& old) {
    auto model = SVM::create();
    auto value = [&](const char* key, double fallback) {
        auto arg = c.args[key];
        auto x = arg.empty() ? fallback : static_cast<double>(arg);
        require(std::isfinite(x), "SVM: invalid parameter");
        return x;
    };
    int kernel = static_cast<int>(value("kernelType", old->getKernelType()));
    int type = static_cast<int>(value("svmType", old->getType()));
    require(kernel >= SVM::LINEAR && kernel <= SVM::INTER, "SVM: unsupported kernel");
    require(type >= SVM::C_SVC && type <= SVM::NU_SVR, "SVM: unsupported type");
    model->setType(type);
    model->setKernel(kernel);
    model->setC(value("c", old->getC()));
    model->setCoef0(value("coef0", old->getCoef0()));
    model->setDegree(value("degree", old->getDegree()));
    model->setGamma(value("gamma", old->getGamma()));
    model->setNu(value("nu", old->getNu()));
    model->setP(value("p", old->getP()));
    model->setTermCriteria(old->getTermCriteria());
    Mat w = c.args["weights"].empty() ? old->getClassWeights() : c.mat(0);
    if (!w.empty()) {
        w = floats(w);
        require(type == SVM::C_SVC && w.checkVector(1) > 0 && cv::checkRange(w, true, nullptr, 0),
                "SVM: classWeights must be a nonnegative vector for C_SVC");
        model->setClassWeights(w);
    }
    return model;
}

bool autoTrain(const cv::Ptr<SVM>& model, const cv::Ptr<TrainData>& data, FileNode a) {
    int folds = static_cast<int>(a["folds"]);
    require(folds >= 2 && folds <= data->getNTrainSamples(), "SVM: kFold must be in 2..training sample count");
    require(int64_t(folds) * data->getNTrainSamples() <= INT_MAX, "SVM: cross-validation index overflow");
    // OpenCV advances one-value grids with x + 1; that must change the double.
    for (double x : {model->getC(), model->getGamma(), model->getP(), model->getNu(),
                     model->getCoef0(), model->getDegree()})
        require(x + 1 > x, "SVM: parameter too large for trainAuto");
    std::array<ParamGrid, 6> grids;
    size_t trials = 1;
    for (int i = 0; i < 6; ++i) {
        auto g = a["grid" + std::to_string(i)];
        if (g.empty()) {
            grids[i] = SVM::getDefaultGrid(i);
        } else {
            require(g.isSeq() && g.size() == 3, "SVM: invalid grid");
            grids[i] = ParamGrid(double(g[0]), double(g[1]), double(g[2]));
        }
        const auto& grid = grids[i];
        if (grid.logStep <= 1) continue; // OpenCV freezes this parameter.
        require(grid.minVal >= DBL_EPSILON && grid.minVal <= grid.maxVal &&
                grid.minVal + 1 > grid.minVal && std::isfinite(grid.maxVal) &&
                grid.logStep >= 1.0 + FLT_EPSILON, "SVM: invalid search grid");
        int kernel = model->getKernelType(), type = model->getType();
        if ((i == SVM::GAMMA && kernel == SVM::LINEAR) ||
            (i == SVM::P && type != SVM::EPS_SVR) ||
            (i == SVM::NU && type != SVM::NU_SVC && type != SVM::NU_SVR) ||
            (i == SVM::C && type == SVM::NU_SVC) ||
            (i == SVM::COEF && kernel != SVM::POLY && kernel != SVM::SIGMOID) ||
            (i == SVM::DEGREE && kernel != SVM::POLY)) continue;
        // OpenCV allocates the Cartesian product before training.
        size_t n = 1;
        for (double p = grid.minVal * grid.logStep; p < grid.maxVal; p *= grid.logStep)
            require(++n * trials <= 65536, "SVM: parameter grid too large");
        trials *= n;
    }
    return model->trainAuto(data, folds, grids[0], grids[1], grids[2], grids[3],
                            grids[4], grids[5], int(a["balanced"]) != 0);
}
} // namespace

std::string svm(Call& c) {
    auto a = c.args;
    if (c.op == "svm.grid") {
        int id = int(a["id"]);
        require(id >= SVM::C && id <= SVM::DEGREE, "ParamGrid: invalid id");
        auto g = SVM::getDefaultGrid(id);
        return "[" + scalar(g.minVal) + "," + scalar(g.maxVal) + "," + scalar(g.logStep) + "]";
    }
    if (c.op == "svm.init") c.set(std::make_shared<Machine>());
    auto state = c.get<Machine>();
    auto& m = state->model;
    if (c.op == "svm.init" || c.op == "svm.set") {
        m = configured(c, m);
        return "null";
    }
    if (c.op == "svm.info") {
        return "{\"c\":" + scalar(m->getC()) + ",\"coef0\":" + scalar(m->getCoef0()) +
               ",\"degree\":" + scalar(m->getDegree()) + ",\"gamma\":" + scalar(m->getGamma()) +
               ",\"nu\":" + scalar(m->getNu()) + ",\"p\":" + scalar(m->getP()) +
               ",\"kernelType\":" + scalar(m->getKernelType()) + ",\"svmType\":" + scalar(m->getType()) +
               ",\"varCount\":" + scalar(m->isTrained() ? m->getVarCount() : 0) +
               ",\"isTrained\":" + (m->isTrained() ? "true}" : "false}");
    }
    if (c.op == "svm.weights") {
        if (!m->getClassWeights().empty()) c.out(0, m->getClassWeights());
        return "null";
    }
    if (c.op == "svm.load") {
        auto loaded = SVM::load(a["path"].string());
        require(loaded && loaded->isTrained(), "SVM: not a trained model");
        m = loaded;
        return "null";
    }
    if (c.op == "svm.train" || c.op == "svm.trainAuto") {
        auto data = trainingData(c);
        auto fresh = configured(c, m);
        if (m->getType() == SVM::C_SVC || m->getType() == SVM::NU_SVC) {
            auto labels = data->getClassLabels();
            require(labels.total() >= 2, "SVM: use CV_32S labels for two or more classes");
            auto cat = data->getTrainNormCatResponses();
            require(!cat.empty(), "SVM: missing categorical responses");
            std::vector<int> counts(labels.total());
            for (int v : cv::Mat_<int>(cat)) ++counts.at(v);
            for (int n : counts) require(n > 0, "SVM: training subset omits a class");
            require(m->getClassWeights().empty() || m->getClassWeights().total() == labels.total(),
                    "SVM: expected one class weight per class");
        } else if (m->getType() != SVM::ONE_CLASS) {
            require(data->getResponses().type() == CV_32F, "SVM: use CV_32F for regression responses");
        }
        bool ok = c.op == "svm.train" ? fresh->train(data, 0) : autoTrain(fresh, data, a);
        if (!ok || !fresh->isTrained()) return "false";
        m = fresh;
        return "true";
    }
    require(m->isTrained(), "SVM: train or load a model first");
    if (c.op == "svm.save") {
        cv::FileStorage file(a["path"].string(), cv::FileStorage::WRITE);
        if (!file.isOpened()) throw std::runtime_error("SVM: cannot open model output");
        file << m->getDefaultName() << "{";
        m->write(file);
        file << "}";
        file.release();
        return "null";
    }
    if (c.op == "svm.support") {
        c.out(0, m->getSupportVectors());
        return "null";
    }
    if (c.op == "svm.function") {
        Mat alpha, indices;
        double rho = m->getDecisionFunction(int(a["index"]), alpha, indices);
        c.out(0, alpha);
        c.out(1, indices);
        return scalar(rho);
    }
    if (c.op == "svm.error") {
        auto data = trainingData(c);
        auto x = data->getTrainSamples();
        require(x.cols == m->getVarCount(), "SVM: wrong number of features");
        auto reduced = TrainData::create(x, cv::ml::ROW_SAMPLE, data->getTrainResponses(),
                                         cv::noArray(), cv::noArray(), data->getTrainSampleWeights());
        Mat responses;
        double error = m->calcError(reduced, int(a["test"]) != 0, responses);
        c.out(0, responses);
        return scalar(error);
    }
    if (c.op == "svm.predict") {
        auto x = floats(c.mat(0));
        require(x.cols == m->getVarCount(), "SVM: wrong number of features");
        Mat result;
        m->predict(x, result, int(a["flags"]));
        std::string json("[");
        for (int i = 0; i < x.rows; ++i) {
            if (i) json += ",";
            json += scalar(result.at<float>(i));
        }
        return json + "]";
    }
    throw std::invalid_argument("Unknown SVM operation");
}
} // namespace aijs
