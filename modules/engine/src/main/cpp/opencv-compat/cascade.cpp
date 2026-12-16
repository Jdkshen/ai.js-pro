#include "compat.hpp"
#include "detectors5.hpp"
#include <cmath>
#include <iomanip>
#include <locale>
#include <sstream>

namespace aijs {
namespace {
cv::Size limit(cv::FileNode n) {
    int w=n[0],h=n[1];
    if (w<0 || w>65535 || h<0 || h>65535) throw std::invalid_argument("Invalid cascade size");
    return {w,h};
}
template<class T> void list(std::ostream& out,const std::vector<T>& values) {
    out << ",[";
    for (size_t i=0;i<values.size();i++) {
        if (!std::isfinite(values[i])) throw std::runtime_error("Invalid detection weight");
        if (i) out << ',';
        out << values[i];
    }
    out << ']';
}
}
std::string detect(Call& c) {
    auto a=c.args;
    if (c.op=="cascade.load") {
        auto model=std::make_shared<cv::CascadeClassifier>();
        if (!model->load(a["path"].string()) || model->empty() ||
            model->getOriginalWindowSize().width<=0 || model->getOriginalWindowSize().height<=0)
            throw std::invalid_argument("Cascade XML cannot be loaded");
        c.set(model);
        return "null";
    }
    bool reject=c.op=="cascade.reject";
    if (!reject && c.op!="cascade.detect") throw std::invalid_argument("Invalid cascade action");
    auto m=c.get<cv::CascadeClassifier>();
    auto img=c.mat(0);
    double scale=a["scale"];
    int neighbors=a["neighbors"], flags=a["flags"];
    auto lo=limit(a["min"]),hi=limit(a["max"]);
    if (img.empty() || img.depth()!=CV_8U || img.channels()==2 || img.total()>(16u<<20) ||
            !(scale>=1.01 && scale<=100) || neighbors<0 || neighbors>10000 ||
            (hi.width && hi.width<lo.width) || (hi.height && hi.height<lo.height))
        throw std::invalid_argument("Cascade requires an 8-bit gray/BGR/BGRA image and valid scale, neighbors and sizes");
    // The integral pyramid grows as 1 + 1/scale^2 + ... . A small step on
    // a phone screenshot can otherwise allocate over a GiB in detectMultiScale.
    if (img.rows>16384 || img.cols>16384 || img.total()/(1.-1./(scale*scale)) > (24u<<20))
        throw std::invalid_argument("Cascade pyramid too large: increase scaleFactor or resize the input");
    std::vector<cv::Rect> boxes;
    std::vector<int> counts;
    std::vector<double> weights;
    if (reject) m->detectMultiScale(img,boxes,counts,weights,scale,neighbors,flags,lo,hi,true);
    else m->detectMultiScale(img,boxes,counts,scale,neighbors,flags,lo,hi);
    std::ostringstream out;
    out.imbue(std::locale::classic());
    out << std::setprecision(17) << "[[";
    for (size_t i=0;i<boxes.size();i++) {
        const auto& b=boxes[i];
        if (i) out << ',';
        out << '[' << b.x << ',' << b.y << ',' << b.width << ',' << b.height << ']';
    }
    out << ']';
    list(out,counts);
    if (reject) list(out,weights);
    return out.str()+"]";
}
}
