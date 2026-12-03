#include "../modules/engine/src/main/cpp/color_scan.h"
#include <chrono>
#include <cmath>
#include <iostream>
#include <limits>
#include <random>
#include <stdexcept>
#include <string>

struct Frame {
    int width, height, stride, pixelStride, red, blue;
    std::vector<uint8_t> bytes;
    Frame(int w, int h, int ps = 4, int padding = 0, bool bgra = false)
        : width(w), height(h), stride(w * ps + padding), pixelStride(ps), red(bgra ? 2 : 0), blue(bgra ? 0 : 2),
          bytes(static_cast<size_t>(stride) * h + 7, 0xee) { }
    uint8_t* pixel(int x, int y) { return bytes.data() + 7 + y * stride + x * pixelStride; }
    const uint8_t* data() const { return bytes.data() + 7; }
    void set(int x, int y, uint32_t color) {
        auto* p = pixel(x, y); p[red] = color >> 16; p[1] = color >> 8; p[blue] = color;
        if (pixelStride >= 4) p[3] = color >> 24;
    }
};
struct Query {
    uint32_t color; std::vector<aijs_color::Offset> offsets;
    int threshold, x, y, width, height, max;
};
std::vector<int> reference(const Frame& f, const Query& q) {
    std::vector<int> out;
    const int t = std::max(0, std::min(255, q.threshold));
    auto match = [&](const uint8_t* p, uint32_t c) {
        return std::abs(int(p[f.red]) - int((c >> 16) & 255)) <= t
            && std::abs(int(p[1]) - int((c >> 8) & 255)) <= t
            && std::abs(int(p[f.blue]) - int(c & 255)) <= t;
    };
    for (int y = q.y; y < q.y + q.height; ++y) for (int x = q.x; x < q.x + q.width; ++x) {
        if (!match(f.data() + y * f.stride + x * f.pixelStride, q.color)) continue;
        bool hit = true;
        for (const auto& p : q.offsets) {
            int64_t px = int64_t(x) + p.x, py = int64_t(y) + p.y;
            if (px < 0 || py < 0 || px >= f.width || py >= f.height
                || !match(f.data() + py * f.stride + px * f.pixelStride, p.color)) { hit = false; break; }
        }
        if (hit) { out.push_back(x); out.push_back(y); if (out.size() / 2 >= size_t(q.max)) return out; }
    }
    return out;
}
std::vector<int> optimized(const Frame& f, const Query& q) {
    std::vector<int> out;
    aijs_color::scan(f.data(), f.width, f.height, f.stride, f.pixelStride, f.red, f.blue,
        q.color, q.offsets, q.threshold, q.x, q.y, q.width, q.height, [&](int x, int y) {
            out.push_back(x); out.push_back(y); return out.size() / 2 < size_t(q.max);
        });
    return out;
}
void equal(const Frame& f, const Query& q, const std::string& name) {
    const auto actual = optimized(f, q), expected = reference(f, q);
    if (actual != expected) throw std::runtime_error(name + ": row-major result mismatch");
    Query first = q; first.max = 1;
    const auto head = optimized(f, first);
    if ((!actual.empty() && (head.size() != 2 || head[0] != actual[0] || head[1] != actual[1]))
        || (actual.empty() && !head.empty())) throw std::runtime_error(name + ": first/all mismatch");
}
void correctness() {
    std::mt19937 rng(0x41a175);
    for (int iteration = 0; iteration < 3000; ++iteration) {
        Frame f(1 + rng() % 79, 1 + rng() % 61, iteration % 3 == 0 ? 3 : iteration % 3 == 1 ? 4 : 8,
                rng() % 19, iteration % 2 != 0);
        for (int y = 0; y < f.height; ++y) for (int x = 0; x < f.width; ++x) f.set(x, y, rng());
        int x = rng() % f.width, y = rng() % f.height;
        Query q{rng(), {}, iteration % 7 == 0 ? 255 : iteration % 7 == 1 ? 0 : int(rng() % 256),
                x, y, 1 + int(rng() % (f.width - x)), 1 + int(rng() % (f.height - y)), 1 + int(rng() % 100)};
        for (int p = 0, count = rng() % 12; p < count; ++p)
            q.offsets.push_back({int(rng() % 31) - 15, int(rng() % 31) - 15, rng()});
        if (iteration % 23 == 0) q.offsets.push_back({std::numeric_limits<int>::min(), 0, 0});
        if (iteration % 29 == 0) q.offsets.push_back({0, std::numeric_limits<int>::max(), 0});
        equal(f, q, "fuzz " + std::to_string(iteration));
        if (f.pixelStride == 4 && f.red == 0) {
            q.offsets.clear();
            q.max = f.width * f.height;
            const auto expected = reference(f, q).size() / 2;
            const auto counted = aijs_color::countRgba(f.data(), f.stride, q.color, q.threshold,
                                                      q.x, q.y, q.width, q.height);
            if (counted != expected) throw std::runtime_error("count with padded ROI mismatch");
        }
    }
    // Explicit ROI halo, negative offsets, ignored alpha, threshold edges, dense truncation.
    Frame f(80, 70, 4, 13); for (int y = 0; y < f.height; ++y) for (int x = 0; x < f.width; ++x) f.set(x, y, 0x00112233);
    f.set(9, 10, 0xffaabbcc); f.set(29, 30, 0x55aabbcc);
    equal(f, {0xff112233, {{-1, 0, 0x00aabbcc}}, 0, 10, 10, 40, 40, 20000}, "negative outside ROI");
    equal(f, {0xff102030, {}, 4, 0, 0, 80, 70, 37}, "threshold and max");
    Frame rotated(f.height, f.width, 4, 7);
    for (int y = 0; y < f.height; ++y) for (int x = 0; x < f.width; ++x) {
        const auto* p = f.data() + y * f.stride + x * f.pixelStride;
        rotated.set(f.height - 1 - y, x, (uint32_t(p[f.red]) << 16) | (uint32_t(p[1]) << 8) | p[f.blue]);
    }
    equal(rotated, {0xff112233, {{0, -1, 0xffaabbcc}}, 0, 0, 0, rotated.width, rotated.height, 20000}, "90-degree frame");
    std::cout << "correctness: 3000 seeded frames + ROI/alpha/stride/rotation/extreme-offset cases PASS\n";
}
volatile uint64_t checksum = 0;
template<class Run> std::pair<double, double> timing(Run run) {
    for (int i = 0; i < 5; ++i) checksum += run().size();
    std::vector<double> samples;
    for (int i = 0; i < 31; ++i) {
        auto start = std::chrono::steady_clock::now();
        auto result = run(); checksum += result.size();
        samples.push_back(std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() - start).count());
    }
    std::sort(samples.begin(), samples.end()); return {samples[15], samples[29]};
}
void benchmark() {
    std::mt19937 rng(928341);
    Frame random(1280, 720, 4, 32), dense(1280, 720, 4, 32);
    for (int y = 0; y < random.height; ++y) for (int x = 0; x < random.width; ++x) {
        random.set(x, y, rng()); dense.set(x, y, 0xffaabbcc);
    }
    dense.set(1200, 700, 0xff102030);
    auto bench = [&](const char* name, const Frame& frame, Query query) {
        equal(frame, query, name);
        const auto before = timing([&] { return reference(frame, query); });
        const auto after = timing([&] { return optimized(frame, query); });
        std::cout << name << " scalar_median_ms=" << before.first << " scalar_p95_ms=" << before.second
            << " native_median_ms=" << after.first << " native_p95_ms=" << after.second
            << " speedup=" << before.first / after.first << " matches=" << optimized(frame, query).size() / 2 << '\n';
    };
    bench("random-miss-8-offsets", random, {0xffaabbcc, {{1,0,1},{2,0,2},{3,0,3},{4,0,4},{5,0,5},{6,0,6},{7,0,7},{8,0,8}}, 4, 0,0,1280,720,20000});
    bench("dense-prefix-rare-offset", dense, {0xffaabbcc, {{2,0,0xff102030},{0,-1,0xffaabbcc}}, 4,0,0,1280,720,20000});
    bench("dense-first-near-end", dense, {0xffaabbcc, {{2,0,0xff102030}},4,0,0,1280,720,1});
    bench("pure-color-max-20000", dense, {0xffaabbcc, {},4,0,0,1280,720,20000});
    bench("small-roi-negative-offset", dense, {0xffaabbcc, {{-3,-1,0xffaabbcc}},0,100,100,60,50,20000});
}
int main() { correctness(); benchmark(); return 0; }
