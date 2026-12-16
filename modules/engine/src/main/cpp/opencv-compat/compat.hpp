#pragma once

#include <opencv2/core.hpp>
#include <any>
#include <array>
#include <memory>
#include <stdexcept>
#include <string>

namespace aijs {
struct Call {
    std::string op;
    cv::FileNode args;
    std::any& state;
    std::array<cv::Mat,8> input;
    std::array<cv::Mat,4> output;

    cv::Mat mat(size_t i) const { return input.at(i); }
    void out(size_t i, const cv::Mat& m) {
        if (m.dims > 2 || m.depth() > CV_64F || m.total()*m.elemSize() > (64u<<20))
            throw std::invalid_argument("Unsupported output matrix shape");
        output.at(i) = m.clone();
    }
    template<class T> std::shared_ptr<T> get() {
        auto p = std::any_cast<std::shared_ptr<T>>(&state);
        if (!p || !*p) throw std::logic_error("OpenCV object not initialized");
        return *p;
    }
    template<class T> void set(std::shared_ptr<T> p) { state = std::move(p); }
};
std::string features(Call&);
std::string svm(Call&);
std::string detect(Call&);
std::string trackers(Call&);
std::string superpixels(Call&);
std::string faces(Call&);
std::string ocr(Call&);
std::string caffe(Call&);
}
