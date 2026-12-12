#include "native_frame_store.h"
#include "color_scan.h"

#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstring>
#include <fstream>

#include <opencv2/imgcodecs.hpp>
#include <opencv2/imgproc.hpp>

namespace {

bool normalizeRegion(const cv::Mat &frame, int *x, int *y, int *width, int *height) {
    if (*x < 0 || *y < 0 || *x >= frame.cols || *y >= frame.rows) {
        return false;
    }
    if (*width <= 0) {
        *width = frame.cols - *x;
    }
    if (*height <= 0) {
        *height = frame.rows - *y;
    }
    *width = std::min(*width, frame.cols - *x);
    *height = std::min(*height, frame.rows - *y);
    return *width > 0 && *height > 0;
}

cv::Mat toRgba(const cv::Mat &input) {
    cv::Mat rgba;
    switch (input.channels()) {
        case 1:
            cv::cvtColor(input, rgba, cv::COLOR_GRAY2RGBA);
            break;
        case 3:
            cv::cvtColor(input, rgba, cv::COLOR_BGR2RGBA);
            break;
        case 4:
            cv::cvtColor(input, rgba, cv::COLOR_BGRA2RGBA);
            break;
        default:
            break;
    }
    return rgba;
}

std::string normalizedFormat(std::string format) {
    if (!format.empty() && format.front() == '.') {
        format.erase(format.begin());
    }
    std::transform(format.begin(), format.end(), format.begin(),
                   [](unsigned char ch) { return static_cast<char>(std::tolower(ch)); });
    if (format == "jpeg") {
        format = "jpg";
    }
    return format;
}

bool encodeFrame(const cv::Mat &rgba, const std::string &requestedFormat, int quality,
                 std::vector<uint8_t> *bytes, std::string *error) {
    const std::string format = normalizedFormat(requestedFormat.empty() ? "png" : requestedFormat);
    if (format != "png" && format != "jpg" && format != "webp") {
        if (error != nullptr) {
            *error = "Unsupported image format: " + format;
        }
        return false;
    }
    cv::Mat writable;
    if (format == "jpg") {
        cv::cvtColor(rgba, writable, cv::COLOR_RGBA2BGR);
    } else {
        cv::cvtColor(rgba, writable, cv::COLOR_RGBA2BGRA);
    }
    quality = std::max(0, std::min(100, quality));
    std::vector<int> params;
    if (format == "jpg") {
        params = {cv::IMWRITE_JPEG_QUALITY, quality};
    } else if (format == "webp") {
        params = {cv::IMWRITE_WEBP_QUALITY, quality};
    } else {
        const int compression = 9 - static_cast<int>(std::lround(quality * 9.0 / 100.0));
        params = {cv::IMWRITE_PNG_COMPRESSION, compression};
    }
    try {
        if (!cv::imencode("." + format, writable, *bytes, params)) {
            if (error != nullptr) {
                *error = "OpenCV failed to encode image";
            }
            return false;
        }
    } catch (const cv::Exception &exception) {
        if (error != nullptr) {
            *error = exception.what();
        }
        return false;
    }
    return true;
}

// An explicit pyramid level trades an exhaustive ranking for a candidate scored at full resolution.
// A weak or missing refined candidate leaves the caller's existing full-resolution search in place.
bool matchPyramidCandidate(const cv::Mat &source, const cv::Mat &templ, const cv::Mat &mask,
                           int level, double threshold, NativeFramePoint *point) {
    if (level == 0) return false;
    const int maxLevels = level < 0 ? 6 : level;
    const int minDimension = std::min(templ.cols, templ.rows);
    int scale = 1;
    for (int i = 0; i < maxLevels && minDimension / (scale * 2) >= 16; ++i) scale *= 2;
    if (scale == 1) return false;

    const cv::Size coarseSize((source.cols - 1) / scale + 1, (source.rows - 1) / scale + 1);
    const cv::Size coarseTemplateSize((templ.cols - 1) / scale + 1, (templ.rows - 1) / scale + 1);
    cv::Mat coarseSource, coarseTemplate, coarseMask, scores;
    cv::resize(source, coarseSource, coarseSize, 0, 0, cv::INTER_AREA);
    cv::resize(templ, coarseTemplate, coarseTemplateSize, 0, 0, cv::INTER_AREA);
    const int method = mask.empty() ? cv::TM_CCOEFF_NORMED : cv::TM_CCORR_NORMED;
    if (!mask.empty()) cv::resize(mask, coarseMask, coarseTemplateSize, 0, 0, cv::INTER_NEAREST);
    cv::matchTemplate(coarseSource, coarseTemplate, scores, method, coarseMask);
    double score;
    cv::Point position;
    cv::minMaxLoc(scores, nullptr, &score, nullptr, &position);
    if (!std::isfinite(score)) return false;

    const int predictedX = static_cast<int>(std::lround(position.x * double(source.cols) / coarseSize.width));
    const int predictedY = static_cast<int>(std::lround(position.y * double(source.rows) / coarseSize.height));
    const int margin = scale * 2;
    const int maxX = source.cols - templ.cols;
    const int maxY = source.rows - templ.rows;
    const int x = std::clamp(predictedX - margin, 0, maxX);
    const int y = std::clamp(predictedY - margin, 0, maxY);
    const int right = std::clamp(predictedX + margin, x, maxX);
    const int bottom = std::clamp(predictedY + margin, y, maxY);
    const cv::Rect refineRegion(x, y, right - x + templ.cols, bottom - y + templ.rows);
    cv::matchTemplate(source(refineRegion), templ, scores, method, mask);
    cv::minMaxLoc(scores, nullptr, &score, nullptr, &position);
    if (!std::isfinite(score) || score < threshold) return false;
    *point = {x + position.x, y + position.y, score};
    return true;
}

}  // namespace

int64_t NativeFrameStore::createFromRgba(const uint8_t *data, int width, int height,
                                         int rowStride, int pixelStride, int targetShortEdge,
                                         int64_t projectionFrame) {
    if (data == nullptr || width <= 0 || height <= 0 || pixelStride != 4 ||
        rowStride / pixelStride < width) {
        return 0;
    }
    cv::Mat view(height, width, CV_8UC4, const_cast<uint8_t *>(data),
                 static_cast<size_t>(rowStride));
    int outputWidth = width;
    int outputHeight = height;
    const int shortEdge = std::min(width, height);
    if (targetShortEdge > 0 && targetShortEdge < shortEdge) {
        const double scale = static_cast<double>(targetShortEdge) / shortEdge;
        outputWidth = std::max(1, static_cast<int>(std::lround(width * scale)));
        outputHeight = std::max(1, static_cast<int>(std::lround(height * scale)));
    }

    if (projectionFrame > 0) clearProjectionFrame();
    const size_t rowBytes = static_cast<size_t>(outputWidth) * pixelStride;
    const bool preserveStride = projectionFrame > 0 && outputWidth == width &&
            outputHeight == height && rowStride > width * pixelStride && rowStride % pixelStride == 0;
    const size_t outputStride = preserveStride ? static_cast<size_t>(rowStride) : rowBytes;
    cv::Mat owned = takeReusable(outputWidth, outputHeight, CV_8UC4, outputStride);
    if (owned.empty()) {
        if (preserveStride) {
            cv::Mat storage(outputHeight, rowStride / pixelStride, CV_8UC4);
            owned = storage(cv::Rect(0, 0, outputWidth, outputHeight));
        } else {
            owned.create(outputHeight, outputWidth, CV_8UC4);
        }
    }
    if (outputWidth != width || outputHeight != height) {
        // INTER_AREA is high quality but disproportionately slow for non-integer ratios on
        // several Android CPUs (1280 -> 720 was slower than copying the full frame). A capture
        // frame is immediately consumed by color/template/DNN operations, where bilinear quality
        // is sufficient and its stable latency matters more.
        cv::resize(view, owned, cv::Size(outputWidth, outputHeight), 0.0, 0.0, cv::INTER_LINEAR);
    } else if (outputStride == static_cast<size_t>(rowStride)) {
        // ImageReader need only provide the visible bytes in the last row.
        std::memcpy(owned.data, data, outputStride * (height - 1) + rowBytes);
    } else {
        for (int row = 0; row < height; ++row) {
            std::memcpy(owned.ptr(row), data + static_cast<size_t>(row) * rowStride, rowBytes);
        }
    }
    if (projectionFrame <= 0) return insert(std::move(owned), width, height);
    std::lock_guard<std::mutex> lock(mutex_);
    projectionFrame_ = std::make_shared<cv::Mat>(std::move(owned));
    projectionInfo_ = {outputWidth, outputHeight, width, height};
    projectionVersion_ = projectionFrame;
    projectionTargetShortEdge_ = targetShortEdge;
    ++createCount_;
    return insertHandleLocked(projectionFrame_, projectionInfo_);
}

int64_t NativeFrameStore::retainProjectionFrame(int64_t projectionFrame, int targetShortEdge) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!projectionFrame_ || projectionVersion_ != projectionFrame ||
        projectionTargetShortEdge_ != targetShortEdge) {
        return 0;
    }
    return insertHandleLocked(projectionFrame_, projectionInfo_);
}

void NativeFrameStore::clearProjectionFrame() {
    std::lock_guard<std::mutex> lock(mutex_);
    if (!projectionFrame_) return;
    recycleLocked(projectionFrame_);
    projectionFrame_.reset();
}

int64_t NativeFrameStore::load(const std::string &path, std::string *error) {
    cv::Mat decoded = cv::imread(path, cv::IMREAD_UNCHANGED);
    if (decoded.empty()) {
        if (error != nullptr) {
            *error = "Unable to decode image: " + path;
        }
        return 0;
    }
    cv::Mat rgba = toRgba(decoded);
    if (rgba.empty()) {
        if (error != nullptr) {
            *error = "Unsupported image channel count: " + std::to_string(decoded.channels());
        }
        return 0;
    }
    return insert(std::move(rgba), decoded.cols, decoded.rows);
}

int64_t NativeFrameStore::fromEncoded(const std::vector<uint8_t> &encoded,
                                      std::string *error) {
    cv::Mat encodedMat(static_cast<int>(encoded.size()), 1, CV_8UC1,
                       const_cast<uint8_t *>(encoded.data()));
    cv::Mat decoded = cv::imdecode(encodedMat, cv::IMREAD_UNCHANGED);
    if (decoded.empty()) {
        if (error != nullptr) {
            *error = "Unable to decode image from encoded data";
        }
        return 0;
    }
    cv::Mat rgba = toRgba(decoded);
    if (rgba.empty()) {
        if (error != nullptr) {
            *error = "Unsupported image channel count: " + std::to_string(decoded.channels());
        }
        return 0;
    }
    return insert(std::move(rgba), decoded.cols, decoded.rows);
}

int64_t NativeFrameStore::copy(int64_t handle, std::string *error) {
    const auto frame = get(handle);
    if (frame == nullptr) {
        if (error != nullptr) *error = "NativeFrame has been recycled";
        return 0;
    }
    NativeFrameInfo info;
    getInfo(handle, &info);
    return insert(frame->clone(), info.logicalWidth, info.logicalHeight);
}

int64_t NativeFrameStore::clip(int64_t handle, int x, int y, int width, int height,
                               std::string *error) {
    const auto frame = get(handle);
    if (frame == nullptr) {
        if (error != nullptr) *error = "NativeFrame has been recycled";
        return 0;
    }
    if (x < 0 || y < 0 || width <= 0 || height <= 0 ||
        x + width > frame->cols || y + height > frame->rows) {
        if (error != nullptr) *error = "Clip rectangle is outside the source frame";
        return 0;
    }
    return insert((*frame)(cv::Rect(x, y, width, height)).clone());
}

int64_t NativeFrameStore::resize(int64_t handle, int width, int height, int interpolation,
                                 std::string *error) {
    const auto frame = get(handle);
    if (frame == nullptr) {
        if (error != nullptr) *error = "NativeFrame has been recycled";
        return 0;
    }
    if (width <= 0 || height <= 0 || width > 16384 || height > 16384) {
        if (error != nullptr) *error = "Resize dimensions must be between 1 and 16384";
        return 0;
    }
    static const int modes[] = {
            cv::INTER_NEAREST, cv::INTER_LINEAR, cv::INTER_CUBIC,
            cv::INTER_AREA, cv::INTER_LANCZOS4};
    const int mode = interpolation >= 0 && interpolation < 5
                     ? modes[interpolation] : cv::INTER_LINEAR;
    cv::Mat resized;
    cv::resize(*frame, resized, cv::Size(width, height), 0.0, 0.0, mode);
    return insert(std::move(resized));
}

int64_t NativeFrameStore::concat(int64_t firstHandle, int64_t secondHandle, int direction,
                                 std::string *error) {
    const auto first = get(firstHandle);
    if (first == nullptr) {
        if (error != nullptr) *error = "First NativeFrame has been recycled";
        return 0;
    }
    const auto second = get(secondHandle);
    if (second == nullptr) {
        if (error != nullptr) *error = "Second NativeFrame has been recycled";
        return 0;
    }
    cv::Mat combined;
    if (direction == 0) {
        if (first->rows != second->rows) {
            if (error != nullptr) *error = "Frames must have equal height for horizontal concat";
            return 0;
        }
        cv::hconcat(*first, *second, combined);
    } else {
        if (first->cols != second->cols) {
            if (error != nullptr) *error = "Frames must have equal width for vertical concat";
            return 0;
        }
        cv::vconcat(*first, *second, combined);
    }
    if (combined.empty()) {
        if (error != nullptr) *error = "Unable to concat frames";
        return 0;
    }
    return insert(std::move(combined), combined.cols, combined.rows);
}

int64_t NativeFrameStore::grayscale(int64_t handle, std::string *error) {
    const auto frame = get(handle);
    if (frame == nullptr) {
        if (error != nullptr) *error = "NativeFrame has been recycled";
        return 0;
    }
    cv::Mat gray;
    cv::Mat rgba;
    cv::cvtColor(*frame, gray, cv::COLOR_RGBA2GRAY);
    cv::cvtColor(gray, rgba, cv::COLOR_GRAY2RGBA);
    NativeFrameInfo info;
    getInfo(handle, &info);
    return insert(std::move(rgba), info.logicalWidth, info.logicalHeight);
}

int64_t NativeFrameStore::cvtColor(int64_t handle, const std::string &requestedCode,
                                   std::string *error) {
    std::string code = requestedCode;
    std::transform(code.begin(), code.end(), code.begin(),
                   [](unsigned char ch) { return static_cast<char>(std::toupper(ch)); });
    if (code.rfind("COLOR_", 0) == 0) {
        code.erase(0, 6);
    }
    if (code == "RGBA2GRAY" || code == "RGB2GRAY" || code == "BGR2GRAY" ||
        code == "BGRA2GRAY" || code == "GRAY") {
        return grayscale(handle, error);
    }
    const auto frame = get(handle);
    if (frame == nullptr) {
        if (error != nullptr) *error = "NativeFrame has been recycled";
        return 0;
    }
    if (code == "RGBA2BGR" || code == "RGBA2BGRA" || code == "RGB2BGR" ||
        code == "BGR2RGB" || code == "BGRA2RGBA") {
        cv::Mat swapped;
        cv::cvtColor(*frame, swapped, cv::COLOR_RGBA2BGRA);
        NativeFrameInfo info;
        getInfo(handle, &info);
        return insert(std::move(swapped), info.logicalWidth, info.logicalHeight);
    }
    if (code == "RGBA2RGB" || code == "RGB2RGBA" || code == "BGRA2BGR" ||
        code == "BGR2BGRA" || code == "RGBA") {
        NativeFrameInfo info;
        getInfo(handle, &info);
        return insert(frame->clone(), info.logicalWidth, info.logicalHeight);
    }
    if (error != nullptr) {
        *error = "Unsupported cvtColor code: " + requestedCode;
    }
    return 0;
}

int64_t NativeFrameStore::rotate(int64_t handle, int angle, std::string *error) {
    const auto frame = get(handle);
    if (frame == nullptr) {
        if (error != nullptr) *error = "NativeFrame has been recycled";
        return 0;
    }
    int code;
    switch (angle) {
        case 90:  code = cv::ROTATE_90_CLOCKWISE; break;
        case 180: code = cv::ROTATE_180; break;
        case 270: code = cv::ROTATE_90_COUNTERCLOCKWISE; break;
        default:
            if (error != nullptr) *error = "rotate angle must be 90, 180, or 270";
            return 0;
    }
    cv::Mat rotated;
    cv::rotate(*frame, rotated, code);
    NativeFrameInfo info;
    getInfo(handle, &info);
    // 90/270 swap width/height
    int lw = (angle == 90 || angle == 270) ? info.logicalHeight : info.logicalWidth;
    int lh = (angle == 90 || angle == 270) ? info.logicalWidth : info.logicalHeight;
    return insert(std::move(rotated), lw, lh);
}

int64_t NativeFrameStore::threshold(int64_t handle, double thresh, double maxValue,
                                    int type, std::string *error) {
    const auto frame = get(handle);
    if (frame == nullptr) {
        if (error != nullptr) *error = "NativeFrame has been recycled";
        return 0;
    }
    // Convert RGBA to grayscale for thresholding
    cv::Mat gray;
    cv::cvtColor(*frame, gray, cv::COLOR_RGBA2GRAY);
    cv::Mat binary;
    cv::threshold(gray, binary, thresh, maxValue, type);
    // Convert back to RGBA for consistent NativeFrame format
    cv::Mat rgba;
    cv::cvtColor(binary, rgba, cv::COLOR_GRAY2RGBA);
    NativeFrameInfo info;
    getInfo(handle, &info);
    return insert(std::move(rgba), info.logicalWidth, info.logicalHeight);
}

int64_t NativeFrameStore::blur(int64_t handle, int ksize, std::string *error) {
    const auto frame = get(handle);
    if (frame == nullptr) {
        if (error != nullptr) *error = "NativeFrame has been recycled";
        return 0;
    }
    if (ksize < 1 || ksize > 100) {
        if (error != nullptr) *error = "blur kernel size must be between 1 and 100";
        return 0;
    }
    // Ensure odd kernel size
    if (ksize % 2 == 0) ksize++;
    cv::Mat blurred;
    cv::GaussianBlur(*frame, blurred, cv::Size(ksize, ksize), 0);
    NativeFrameInfo info;
    getInfo(handle, &info);
    return insert(std::move(blurred), info.logicalWidth, info.logicalHeight);
}

bool NativeFrameStore::compress(int64_t handle, const std::string &format, int quality,
                                std::vector<uint8_t> *bytes, std::string *error) const {
    const auto frame = get(handle);
    if (frame == nullptr) {
        if (error != nullptr) *error = "NativeFrame has been recycled";
        return false;
    }
    return encodeFrame(*frame, format, quality, bytes, error);
}

bool NativeFrameStore::save(int64_t handle, const std::string &path, const std::string &format,
                            int quality, std::string *error) const {
    std::vector<uint8_t> bytes;
    if (!compress(handle, format, quality, &bytes, error)) {
        return false;
    }
    std::ofstream output(path, std::ios::binary | std::ios::trunc);
    if (!output) {
        if (error != nullptr) *error = "Unable to open image output: " + path;
        return false;
    }
    output.write(reinterpret_cast<const char *>(bytes.data()),
                 static_cast<std::streamsize>(bytes.size()));
    if (!output.good()) {
        if (error != nullptr) *error = "Unable to write image output: " + path;
        return false;
    }
    return true;
}

int64_t NativeFrameStore::insert(cv::Mat frame, int logicalWidth, int logicalHeight) {
    if (frame.empty()) {
        return 0;
    }
    std::lock_guard<std::mutex> lock(mutex_);
    const int pixelWidth = frame.cols;
    const int pixelHeight = frame.rows;
    ++createCount_;
    return insertHandleLocked(std::make_shared<cv::Mat>(std::move(frame)), {
            pixelWidth, pixelHeight,
            logicalWidth > 0 ? logicalWidth : pixelWidth,
            logicalHeight > 0 ? logicalHeight : pixelHeight});
}

int64_t NativeFrameStore::insertHandleLocked(const std::shared_ptr<cv::Mat> &frame,
                                            const NativeFrameInfo &info) {
    const int64_t handle = nextHandle_++;
    frames_.emplace(handle, frame);
    frameInfo_.emplace(handle, info);
    return handle;
}

cv::Mat NativeFrameStore::takeReusable(int width, int height, int type, size_t rowStride) {
    std::lock_guard<std::mutex> lock(mutex_);
    for (auto it = reusableFrames_.begin(); it != reusableFrames_.end(); ++it) {
        if (it->cols == width && it->rows == height && it->type() == type && it->step[0] == rowStride) {
            cv::Mat result = std::move(*it);
            poolBytes_ -= static_cast<int64_t>(result.step[0]) * result.rows;
            reusableFrames_.erase(it);
            ++reuseCount_;
            return result;
        }
    }
    ++rejectCount_;
    return {};
}

void NativeFrameStore::recycleLocked(const std::shared_ptr<cv::Mat> &frame) {
    if (frame.use_count() == 1 && reusableFrames_.size() < MAX_POOL_COUNT) {
        int64_t matBytes = static_cast<int64_t>(frame->step[0]) * frame->rows;
        if (poolBytes_ + matBytes <= MAX_POOL_BYTES) {
            poolBytes_ += matBytes;
            reusableFrames_.push_back(std::move(*frame));
        } else {
            ++rejectCount_;
        }
    } else {
        ++rejectCount_;
    }
}

bool NativeFrameStore::release(int64_t handle) {
    std::lock_guard<std::mutex> lock(mutex_);
    const auto it = frames_.find(handle);
    if (it == frames_.end()) return false;
    if (it->second != projectionFrame_) recycleLocked(it->second);
    frames_.erase(it);
    frameInfo_.erase(handle);
    if (matchingSource_.handle == handle) matchingSource_ = {};
    if (matchingTemplate_.handle == handle) matchingTemplate_ = {};
    return true;
}

bool NativeFrameStore::getInfo(int64_t handle, NativeFrameInfo *info) const {
    if (info == nullptr) return false;
    std::lock_guard<std::mutex> lock(mutex_);
    const auto it = frameInfo_.find(handle);
    if (it == frameInfo_.end()) return false;
    *info = it->second;
    return true;
}

std::shared_ptr<const cv::Mat> NativeFrameStore::get(int64_t handle) const {
    std::lock_guard<std::mutex> lock(mutex_);
    const auto it = frames_.find(handle);
    return it == frames_.end() ? nullptr : it->second;
}

void NativeFrameStore::clear() {
    std::lock_guard<std::mutex> lock(mutex_);
    frames_.clear();
    frameInfo_.clear();
    projectionFrame_.reset();
    reusableFrames_.clear();
    poolBytes_ = 0;
    matchingSource_ = {};
    matchingTemplate_ = {};
}

NativeFrameStore::Stats NativeFrameStore::stats() const {
    std::lock_guard<std::mutex> lock(mutex_);
    Stats s;
    s.activeFrames = static_cast<int>(frames_.size());
    s.activeHandles = static_cast<int64_t>(frameInfo_.size());
    s.poolCount = static_cast<int>(reusableFrames_.size());
    s.poolBytes = poolBytes_;
    s.createCount = createCount_;
    s.reuseCount = reuseCount_;
    s.rejectCount = rejectCount_;
    return s;
}

bool NativeFrameStore::pixel(int64_t handle, int x, int y, uint32_t *argb) const {
    const auto frame = get(handle);
    if (frame == nullptr || x < 0 || y < 0 || x >= frame->cols || y >= frame->rows) {
        return false;
    }
    const cv::Vec4b rgba = frame->at<cv::Vec4b>(y, x);
    *argb = (static_cast<uint32_t>(rgba[3]) << 24U) |
            (static_cast<uint32_t>(rgba[0]) << 16U) |
            (static_cast<uint32_t>(rgba[1]) << 8U) |
            static_cast<uint32_t>(rgba[2]);
    return true;
}

bool NativeFrameStore::findColor(int64_t handle, uint32_t argb, int threshold,
                                 int x, int y, int width, int height,
                                 NativeFramePoint *point) const {
    return findMultiColors(handle, argb, {}, threshold, x, y, width, height, point);
}

bool NativeFrameStore::findAllPointsForColor(int64_t handle, uint32_t argb, int threshold,
                                             int x, int y, int width, int height,
                                             size_t maxPoints,
                                             std::vector<NativeFramePoint> *points) const {
    if (points != nullptr) points->clear();
    return findMultiColorsAll(handle, argb, {}, threshold, x, y, width, height, maxPoints, points);
}

bool NativeFrameStore::countColor(int64_t handle, uint32_t argb, int threshold,
                                  int x, int y, int width, int height, size_t *count) const {
    if (count == nullptr) {
        return false;
    }
    *count = 0;
    const auto frame = get(handle);
    if (frame == nullptr || !normalizeRegion(*frame, &x, &y, &width, &height)) {
        return false;
    }
    *count = aijs_color::countRgba(frame->data, frame->step[0], argb, threshold, x, y, width, height);
    return true;
}

bool NativeFrameStore::findMultiColors(
        int64_t handle, uint32_t firstColor,
        const std::vector<NativeFrameColorOffset> &offsets, int threshold,
        int x, int y, int width, int height, NativeFramePoint *point) const {
    const auto frame = get(handle);
    if (frame == nullptr || !normalizeRegion(*frame, &x, &y, &width, &height)) {
        return false;
    }
    std::vector<aijs_color::Offset> pattern;
    pattern.reserve(offsets.size());
    for (const auto &p : offsets) pattern.push_back({p.x, p.y, p.argb});
    bool found = false;
    aijs_color::scan(frame->data, frame->cols, frame->rows, frame->step[0], 4, 0, 2,
            firstColor, pattern, threshold, x, y, width, height, [&](int px, int py) {
                point->x = px; point->y = py; point->similarity = 1.0; found = true; return false;
            });
    return found;
}

bool NativeFrameStore::findMultiColorsAll(int64_t handle, uint32_t firstColor,
        const std::vector<NativeFrameColorOffset> &offsets, int threshold,
        int x, int y, int width, int height, size_t maxPoints,
        std::vector<NativeFramePoint> *points) const {
    const auto frame = get(handle);
    if (!points || !frame || !normalizeRegion(*frame, &x, &y, &width, &height)) return false;
    points->clear();
    if (!maxPoints) return true;
    std::vector<aijs_color::Offset> pattern;
    pattern.reserve(offsets.size());
    for (const auto &p : offsets) pattern.push_back({p.x, p.y, p.argb});
    aijs_color::scan(frame->data, frame->cols, frame->rows, frame->step[0], 4, 0, 2,
            firstColor, pattern, threshold, x, y, width, height, [&](int px, int py) {
                points->push_back({px, py, 1.0}); return points->size() < maxPoints;
            });
    return true;
}

cv::Mat NativeFrameStore::matchingRgb(int64_t handle, const cv::Mat& frame,
                                     const cv::Rect& region, bool isTemplate) const {
    auto& cache = isTemplate ? matchingTemplate_ : matchingSource_;
    {
        std::lock_guard<std::mutex> lock(mutex_);
        if (cache.handle == handle && cache.region == region) return cache.rgb;
    }
    cv::Mat rgb;
    cv::cvtColor(frame(region), rgb, cv::COLOR_RGBA2RGB);
    if (rgb.total() <= (isTemplate ? 256 * 1024u : 2304 * 1024u)) {
        std::lock_guard<std::mutex> lock(mutex_);
        if (frames_.find(handle) != frames_.end() && (cache.handle != handle || cache.region != region)) {
            cache = {handle, region, rgb, {}};
        }
    }
    return rgb;
}

cv::Mat NativeFrameStore::matchingMask(int64_t handle, const cv::Mat& frame) const {
    {
        std::lock_guard<std::mutex> lock(mutex_);
        if (matchingTemplate_.handle == handle && !matchingTemplate_.mask.empty()) {
            return matchingTemplate_.mask;
        }
    }
    cv::Mat mask;
    cv::extractChannel(frame, mask, 3);
    cv::threshold(mask, mask, 127, 1.0, cv::THRESH_BINARY);
    {
        std::lock_guard<std::mutex> lock(mutex_);
        if (matchingTemplate_.handle == handle) matchingTemplate_.mask = mask;
    }
    return mask;
}

bool NativeFrameStore::findImage(int64_t sourceHandle, int64_t templateHandle, double threshold,
                                 int x, int y, int width, int height,
                                 NativeFramePoint *point, std::string *error, int level) const {
    const auto source = get(sourceHandle);
    const auto templ = get(templateHandle);
    if (source == nullptr || templ == nullptr) {
        if (error != nullptr) {
            *error = "NativeFrame has been recycled";
        }
        return false;
    }
    if (!normalizeRegion(*source, &x, &y, &width, &height)) {
        if (error != nullptr) {
            *error = "Search region is outside the source frame";
        }
        return false;
    }
    if (templ->cols > width || templ->rows > height) {
        // 模板比搜索区域大：报错（与 Rhino 引擎同文案；反汇编 Pro 9 旧实现确认该路径同样抛异常，
        // 不是「返回未找到」——9/12 改成 null 是一次误改）。
        if (error != nullptr) {
            *error = "Template " + std::to_string(templ->cols) + "x" + std::to_string(templ->rows) +
                     " is larger than source/search region " + std::to_string(width) + "x" +
                     std::to_string(height);
        }
        return false;
    }

    try {
        const cv::Mat sourceRgb = matchingRgb(sourceHandle, *source, cv::Rect(x, y, width, height), false);
        const cv::Mat templateRgb = matchingRgb(templateHandle, *templ, cv::Rect(0, 0, templ->cols, templ->rows), true);
        threshold = std::clamp(threshold, 0.0, 1.0);
        if (matchPyramidCandidate(sourceRgb, templateRgb, {}, level, threshold, point)) {
            point->x += x;
            point->y += y;
            return true;
        }
        cv::Mat scores;
        cv::matchTemplate(sourceRgb, templateRgb, scores, cv::TM_CCOEFF_NORMED);
        double maxScore = 0.0;
        cv::Point maxLocation;
        cv::minMaxLoc(scores, nullptr, &maxScore, nullptr, &maxLocation);
        point->x = x + maxLocation.x;
        point->y = y + maxLocation.y;
        point->similarity = maxScore;
        return std::isfinite(maxScore) && maxScore >= threshold;
    } catch (const cv::Exception &exception) {
        if (error != nullptr) *error = std::string("Template matching failed: ") + exception.what();
        return false;
    }
}

bool NativeFrameStore::matchTemplate(
        int64_t sourceHandle, int64_t templateHandle, double threshold, int maxMatches,
        int x, int y, int width, int height, bool useTransparentMask,
        std::vector<NativeFramePoint> *matches,
        std::string *error, int level) const {
    const auto source = get(sourceHandle);
    const auto templ = get(templateHandle);
    if (source == nullptr || templ == nullptr) {
        if (error != nullptr) *error = "NativeFrame has been recycled";
        return false;
    }
    if (!normalizeRegion(*source, &x, &y, &width, &height)) {
        if (error != nullptr) *error = "Search region is outside the source frame";
        return false;
    }
    if (templ->cols > width || templ->rows > height) {
        // 同上：与 Rhino 同文案（Pro 该路径同样抛异常）
        if (error != nullptr) {
            *error = "Template " + std::to_string(templ->cols) + "x" + std::to_string(templ->rows) +
                     " is larger than source/search region " + std::to_string(width) + "x" +
                     std::to_string(height);
        }
        return false;
    }
    try {
        threshold = std::max(0.0, std::min(1.0, threshold));
        maxMatches = std::max(1, std::min(1000, maxMatches));
        const cv::Mat sourceRgb = matchingRgb(sourceHandle, *source, cv::Rect(x, y, width, height), false);
        const cv::Mat templateRgb = matchingRgb(templateHandle, *templ, cv::Rect(0, 0, templ->cols, templ->rows), true);
        cv::Mat mask;
        if (useTransparentMask && templ->channels() >= 4) {
            // OpenCV may normalize an 8-bit mask in-place. Keep the cached mask read-only.
            mask = matchingMask(templateHandle, *templ).clone();
        }
        NativeFramePoint point;
        if (maxMatches == 1 && matchPyramidCandidate(sourceRgb, templateRgb, mask, level, threshold, &point)) {
            point.x += x;
            point.y += y;
            matches->push_back(point);
            return true;
        }
        cv::Mat scores;
        const int method = mask.empty() ? cv::TM_CCOEFF_NORMED : cv::TM_CCORR_NORMED;
        cv::matchTemplate(sourceRgb, templateRgb, scores, method, mask);
        for (int index = 0; index < maxMatches; ++index) {
            double maxScore = 0.0;
            cv::Point maxLocation;
            cv::minMaxLoc(scores, nullptr, &maxScore, nullptr, &maxLocation);
            if (!std::isfinite(maxScore) || maxScore < threshold) break;
            matches->push_back({x + maxLocation.x, y + maxLocation.y, maxScore});
            if (index + 1 == maxMatches) break;
            const int left = std::max(0, maxLocation.x - templ->cols / 2);
            const int top = std::max(0, maxLocation.y - templ->rows / 2);
            const int right = std::min(scores.cols, maxLocation.x + (templ->cols + 1) / 2);
            const int bottom = std::min(scores.rows, maxLocation.y + (templ->rows + 1) / 2);
            scores(cv::Rect(left, top, std::max(1, right - left),
                            std::max(1, bottom - top))).setTo(-1.0f);
        }
    } catch (const cv::Exception &exception) {
        if (error != nullptr) *error = std::string("Template matching failed: ") + exception.what();
        return false;
    }
    return true;
}
