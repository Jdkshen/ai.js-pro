#include "compat.hpp"
#include <opencv2/dnn.hpp>
#include <opencv2/imgproc.hpp>
#include "goturn5.hpp"
#include <sstream>
#include <sys/stat.h>

namespace aijs {
namespace {
void check(bool ok, const char* reason) {
    if (!ok) throw std::invalid_argument(reason);
}

struct CaffeNetwork {
    cv::dnn::Net net;
    std::vector<cv::Mat> results;
    bool hasInput = false;
};

struct Goturn {
    cv::Ptr<cv::TrackerGOTURN> tracker;
    cv::Size frameSize;
};

void checkFile(const std::string& path) {
    struct stat s{};
    if (path.empty() || stat(path.c_str(), &s) || !S_ISREG(s.st_mode) || s.st_size<=0)
        throw std::invalid_argument("Caffe file missing or empty: "+path);
}

cv::dnn::Net load(const cv::FileNode& a) {
    auto txt = a["txt"].string(), bin = a["bin"].string();
    checkFile(txt);
    if (!bin.empty()) checkFile(bin);
    auto net = cv::dnn::readNetFromCaffe(txt,bin);
    check(!net.empty(),"Caffe: network is empty");
    net.setPreferableBackend(cv::dnn::DNN_BACKEND_OPENCV);
    net.setPreferableTarget(cv::dnn::DNN_TARGET_CPU);
    return net;
}

void setInput(CaffeNetwork& state, Call& c) {
    auto data = c.mat(0);
    check(!data.empty() && (data.type()==CV_32FC1 || data.type()==CV_8UC1),
        "Caffe: expected a float or byte blob");
    auto shape = c.args["shape"];
    check(shape.isSeq() && shape.size()>=2 && shape.size()<=16,"Caffe: invalid input shape");
    std::vector<int> dims;
    size_t left = data.total();
    for (auto dim : shape) {
        int n = dim;
        check(dim.isInt() && n>0 && left%n==0,"Caffe: invalid input size");
        left /= n;
        dims.push_back(n);
    }
    check(left==1,"Caffe: input byte count mismatch");
    state.results.clear();
    state.net.setInput(data.reshape(1,dims),c.args["name"].string());
    state.hasInput = true;
}

std::string forward(CaffeNetwork& state, const cv::FileNode& args) {
    check(state.hasInput,"Caffe: setInput must precede forward");
    state.results.clear();
    auto names=args["names"];
    std::vector<cv::Mat> result;
    if (names.isSeq()) {
        check(names.size()>0 && names.size()<=256,"Caffe: expected 1 to 256 output names");
        std::vector<cv::String> layers;
        for (auto layer:names) {
            auto id=layer.string();
            check(!id.empty(),"Caffe: empty output name");
            layers.push_back(id);
        }
        state.net.forward(result,layers);
    } else {
        result.push_back(state.net.forward(args["name"].string()));
    }
    // Keep the shape separately. Pull each result through a flat buffer
    // so output count is independent of the four JNI return slots.
    std::ostringstream json;
    json << '[';
    size_t bytesLeft=64u<<20;
    for (size_t i=0; i<result.size(); ++i) {
        const auto& m=result[i];
        check(!m.empty() && m.channels()==1 && m.depth()<=CV_64F &&
                m.dims>=2 && m.dims<=16,"Caffe: unsupported output blob");
        check(m.total()<=bytesLeft/m.elemSize(),"Caffe: outputs exceed 64 MiB");
        bytesLeft-=m.total()*m.elemSize();
        if (i) json<<',';
        json<<'[';
        for (int d=0; d<m.dims; ++d) {
            if (d) json<<',';
            json<<m.size[d];
        }
        json<<']';
    }
    state.results=std::move(result);
    return json.str()+"]";
}

cv::Mat frameBgr(cv::Mat image) {
    check(!image.empty() && image.depth()==CV_8U && image.channels()!=2 &&
        image.cols<=8192 && image.rows<=8192 && image.total()<=4096u*2160,
        "GOTURN: expected 8-bit gray, BGR or BGRA frame at most 4096x2160 pixels");
    if (image.channels()==3) return image;
    cv::Mat bgr;
    cv::cvtColor(image,bgr,image.channels()==1?cv::COLOR_GRAY2BGR:cv::COLOR_BGRA2BGR);
    return bgr;
}

std::string initTracker(Call& c) {
    auto frame=frameBgr(c.mat(0));
    auto a=c.args;
    cv::Rect box{int(a["x"]),int(a["y"]),int(a["w"]),int(a["h"])};
    check(box.x>=0 && box.y>=0 && box.width>0 && box.height>0 &&
          box.width<=frame.cols-box.x && box.height<=frame.rows-box.y,
          "GOTURN: bounding box outside frame");
    auto net=load(a);
    // OpenCV's GOTURN code indexes four floats directly from layer "scale".
    // Reject a network with the wrong interface before entering that path.
    const int sizes[]={1,3,227,227};
    cv::Mat zero=cv::Mat::zeros(4,sizes,CV_32F);
    net.setInput(zero,"data1");
    net.setInput(zero,"data2");
    auto prediction=net.forward("scale");
    check(prediction.type()==CV_32FC1 && prediction.total()==4 && cv::checkRange(prediction),
        "GOTURN: expected four scale coordinates");
    auto state=std::make_shared<Goturn>();
    state->tracker=cv::TrackerGOTURN::create(net);
    state->tracker->init(frame,box);
    state->frameSize=frame.size();
    c.set(state);
    return "true";
}
} // namespace

std::string caffe(Call& c) {
    if (c.op=="caffe.load") {
        auto state=std::make_shared<CaffeNetwork>();
        state->net=load(c.args);
        c.set(state);
    } else if (c.op=="caffe.input") {
        setInput(*c.get<CaffeNetwork>(),c);
    } else if (c.op=="caffe.forward") {
        return forward(*c.get<CaffeNetwork>(),c.args);
    } else if (c.op=="caffe.output") {
        auto state=c.get<CaffeNetwork>();
        size_t i=static_cast<int>(c.args["index"]);
        auto& m=state->results.at(i);
        check(!m.empty(),"Caffe: output already consumed");
        c.out(0,(m.isContinuous()?m:m.clone()).reshape(1,1));
        m.release();
    } else if (c.op=="caffe.trackInit") {
        return initTracker(c);
    } else if (c.op=="caffe.trackUpdate") {
        auto state=c.get<Goturn>();
        check(!state->tracker.empty(),"GOTURN: target lost; initialize again");
        check(c.mat(0).size()==state->frameSize,"GOTURN: frame size changed");
        auto image=frameBgr(c.mat(0));
        cv::Rect box;
        if (!state->tracker->update(image,box) || box.empty()) {
            state->tracker.release();
            throw std::runtime_error("GOTURN: target lost");
        }
        return "["+std::to_string(box.x)+","+std::to_string(box.y)+","+
            std::to_string(box.width)+","+std::to_string(box.height)+"]";
    } else throw std::invalid_argument("Unknown Caffe operation");
    return "null";
}
} // namespace aijs
