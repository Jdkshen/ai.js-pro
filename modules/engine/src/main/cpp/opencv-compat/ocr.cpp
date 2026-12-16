#include "compat.hpp"
#include <opencv2/text/ocr.hpp>
#include <opencv2/imgproc.hpp>
#include <cmath>
#include <iomanip>
#include <locale>
#include <sstream>

namespace aijs {
namespace {
using cv::Mat;
using cv::text::OCRHMMDecoder;
using Classifier = OCRHMMDecoder::ClassifierCallback;

void require(bool valid, const char* message) {
    if (!valid) throw std::invalid_argument(message);
}

std::string alphabet(cv::FileNode a) {
    // This decoder indexes std::string by byte and recreates a 62 x 62
    // emission matrix between observations.
    std::string s = a["vocabulary"].string();
    require(!s.empty() && s.size() <= 62, "OCRHMM expects 1 to 62 vocabulary symbols");
    for (size_t i = 0; i < s.size(); ++i)
        require(s[i] >= 32 && s[i] <= 126 && s.find(s[i]) == i,
                "OCRHMM vocabulary needs unique printable ASCII characters");
    return s;
}

Mat transitions(cv::FileNode a, const std::string& s) {
    std::vector<cv::String> words;
    auto lex = a["lexicon"];
    require(lex.isSeq() && lex.size() && lex.size() <= 100000, "OCRHMM invalid lexicon size");
    for (auto word : lex) {
        auto w = word.string();
        // Upstream uses size()-1 on an unsigned length, so reject empty words.
        require(!w.empty() && w.find_first_not_of(s) == std::string::npos,
                "OCRHMM lexicon contains an empty word or unknown symbol");
        words.push_back(w);
    }
    auto table = cv::text::createOCRHMMTransitionsTable(s, words);
    // Missing outgoing pairs lead to 0/0. A symbol occurring only at
    // the end of a word has zero outgoing probabilities.
    for (int i=0; i<table.rows; ++i)
        if (!cv::checkRange(table.row(i))) table.row(i).setTo(0);
    return table;
}

Mat probability(const Mat& m, int n) {
    require(m.size() == cv::Size(n,n) && m.channels() == 1 &&
            (m.depth() == CV_64F || m.depth() == CV_32F) && cv::checkRange(m,true,nullptr,0,1.000001),
            "OCRHMM probability table must be vocabulary-sized with values in [0,1]");
    Mat result;
    m.convertTo(result,CV_64F);
    return result;
}

struct Model {
    cv::Ptr<Classifier> classifier;
    int classes;
};

// The upstream loaders check only for non-empty matrices. Their evaluators
// use unchecked at<float>/at<double> reads and a fixed 62-element KNN buffer.
std::shared_ptr<Model> load(const std::string& path, bool cnn) {
    cv::FileStorage fs(path, cv::FileStorage::READ);
    require(fs.isOpened(), "OCRHMM cannot open model");
    auto read = [&](const char* name, int rows, int cols, int type) {
        auto field=fs[name];
        const int r=field["rows"], k=field["cols"];
        require(field.isMap() && r>0 && r<=60000 && k>0 && k<=18432 &&
                int64_t(r)*k<=12000000 && (!rows || rows==r) && (!cols || cols==k) &&
                field["dt"].string()==(type==CV_64F ? "d" : "f"),
                "OCRHMM invalid model matrix header");
        Mat m;
        field >> m;
        require(!m.empty() && m.dims == 2 && m.type() == type &&
                (!rows || m.rows == rows) && (!cols || m.cols == cols) && cv::checkRange(m),
                "OCRHMM missing or malformed model matrix");
        return m;
    };
    int classes = 62;
    if (cnn) {
        auto kernels = read("kernels",0,64,CV_64F);
        require(kernels.rows <= 2048, "OCRHMM kernel bank too large");
        int features = 9 * kernels.rows;
        read("M",1,64,CV_64F);
        read("P",64,64,CV_64F);
        auto weights = read("weights",features,0,CV_32F);
        classes = weights.cols;
        require(classes <= 62, "OCRHMM too many output classes");
        auto low = read("feature_min",1,features,CV_64F);
        auto high = read("feature_max",1,features,CV_64F);
        require(cv::countNonZero(high <= low) == 0, "OCRHMM invalid feature ranges");
    } else {
        auto hus = read("hus",0,200,CV_32F);
        auto labels = read("labels",hus.rows,1,CV_32F);
        require(hus.rows <= 60000, "OCRHMM KNN model too large");
        for (int i=0; i<labels.rows; ++i) {
            float v = labels.at<float>(i,0);
            require(v >= -1 && v < 62 && v == std::floor(v), "OCRHMM invalid KNN label");
        }
    }
    fs.release();
    auto model = std::make_shared<Model>();
    model->classes = classes;
    model->classifier = cv::text::loadOCRHMMClassifier(path, cnn ? cv::text::OCR_CNN_CLASSIFIER
                                                              : cv::text::OCR_KNN_CLASSIFIER);
    require(!model->classifier.empty(), "OCRHMM model loading failed");
    return model;
}

struct Checked final : Classifier {
    std::shared_ptr<Model> model;
    bool decoding;
    Checked(std::shared_ptr<Model> p, bool d): model(std::move(p)), decoding(d) {}
    void eval(cv::InputArray image, std::vector<int>& labels, std::vector<double>& scores) override {
        model->classifier->eval(image, labels, scores);
        require(!decoding || !labels.empty(), "OCRHMM could not classify character");
        require(labels.size() == scores.size(), "OCRHMM inconsistent scores");
        for (size_t i=0; i<labels.size(); ++i)
            require(labels[i]>=0 && labels[i]<model->classes && std::isfinite(scores[i]),
                    "OCRHMM invalid class or confidence");
    }
};

Mat gray(Mat m) {
    require(!m.empty() && m.total() <= (2u<<20) && m.depth()==CV_8U && m.channels()!=2,
            "OCRHMM requires an 8-bit grayscale/BGR/BGRA image up to 2 megapixels");
    if (m.channels()!=1) cv::cvtColor(m,m,cv::COLOR_BGR2GRAY);
    return m;
}
} // namespace

std::string ocr(Call& c) {
    auto a = c.args;
    if (c.op == "ocr.transitions") {
        c.out(0,transitions(a,alphabet(a)));
        return "null";
    }
    if (c.op == "ocr.loadNM" || c.op == "ocr.loadCNN") {
        c.set(load(a["path"].string(), c.op=="ocr.loadCNN"));
        return "null";
    }
    auto model = c.get<Model>();
    std::ostringstream out;
    out.imbue(std::locale::classic());
    out << std::setprecision(17);
    if (c.op == "ocr.eval") {
        std::vector<int> labels;
        std::vector<double> scores;
        Checked(model,false).eval(gray(c.mat(0)),labels,scores);
        out << '[';
        for (size_t i=0; i<labels.size(); ++i) {
            if (i) out << ',';
            out << '[' << labels[i] << ',' << scores[i] << ']';
        }
        return out.str()+"]";
    }
    require(c.op == "ocr.config" || c.op == "ocr.run", "Unknown OCRHMM action");
    auto s = alphabet(a);
    require(s.size() == size_t(model->classes), "OCRHMM vocabulary does not match model class count");
    Mat t = probability(c.mat(0),model->classes);
    Mat e = probability(c.mat(1),model->classes);
    if (c.op == "ocr.config") return "null";
    auto img = gray(c.mat(2));
    auto mask = c.mat(3);
    bool masked = static_cast<int>(a["masked"]) == 1;
    require(!masked || (mask.type() == CV_8UC1 && mask.size()==img.size()),
            "OCRHMM mask must be single channel and match image dimensions");
    const Mat& line = masked ? mask : img;
    // Old Viterbi code reads observations[0] unconditionally on empty input.
    if (cv::countNonZero(line)==0) return "[\"\",[]]";
    Mat components;
    require(cv::connectedComponents(line,components) <= 257, "OCRHMM expects a single short text line");
    auto decoder = OCRHMMDecoder::create(cv::makePtr<Checked>(model,true),s,t,e,cv::text::OCR_DECODER_VITERBI);
    std::string text;
    std::vector<cv::Rect> rects;
    std::vector<std::string> words;
    std::vector<float> scores;
    if (masked) decoder->run(img,mask,text,&rects,&words,&scores);
    else decoder->run(img,text,&rects,&words,&scores);
    require(rects.size()==words.size() && words.size()==scores.size(), "OCRHMM inconsistent word data");
    out << '[' << std::quoted(text) << ",[";
    for (size_t i=0; i<words.size(); ++i) {
        auto r=rects[i];
        require(std::isfinite(scores[i]), "OCRHMM nonfinite confidence");
        if (i) out << ',';
        out << '[' << r.x << ',' << r.y << ',' << r.width << ',' << r.height
            << ',' << std::quoted(words[i]) << ',' << scores[i] << ']';
    }
    return out.str()+"]]";
}
}
