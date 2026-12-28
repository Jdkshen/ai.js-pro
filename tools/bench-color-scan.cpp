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
        Query q{static_cast<uint32_t>(rng()), {}, iteration % 7 == 0 ? 255 : iteration % 7 == 1 ? 0 : int(rng() % 256),
                x, y, 1 + int(rng() % (f.width - x)), 1 + int(rng() % (f.height - y)), 1 + int(rng() % 100)};
        for (int p = 0, count = rng() % 12; p < count; ++p)
            q.offsets.push_back({int(rng() % 31) - 15, int(rng() % 31) - 15, static_cast<uint32_t>(rng())});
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
void vectorCorrectness() {
    // Every possible 16-lane hit pattern, including adjacent hits and the last
    // lane. Start unaligned, with padding before and after the search region.
    Frame lanes(22, 1, 4, 7);
    for (unsigned bits = 0; bits < 65536; ++bits) {
        for (int x = 0; x < 16; ++x)
            lanes.set(x + 3, 0, ((bits >> x) & 1) ? 0x00ff01fe : 0xffff01ff);
        equal(lanes, {0xffff01fe, {}, 0, 3, 0, 16, 1, 16}, "lane mask");
    }
    for (bool bgra : {false, true}) {
        Frame f(131, 81, 4, 25, bgra);
        for (int y = 0; y < f.height; ++y) {
            for (int x = 0; x < f.width; ++x) f.set(x, y, 0xff00ff00);
            for (int x : {1, 15, 16, 17, 31, 32, 33, 63, 64, 65, 127, 128, 130})
                f.set(x, y, y % 2 ? 0x12fe0102 : 0x00fc0304);
        }
        for (int threshold : {-1, 0, 1, 2, 3, 4, 252, 254, 255, 256}) {
            equal(f, {0xfffe0102, {}, threshold, 1, 1, 130, 80, 12000}, "channel order");
            equal(f, {0xff00ff00, {{1, 0, 0xffff0000}, {0, -1, 0xff00ff00}},
                      threshold, 0, 1, 130, 80, 79}, "rare offset and clamped threshold");
            if (!bgra) {
                const Query query{0xffff0000, {}, threshold, 1, 1, 130, 80, 12000};
                if (aijs_color::countRgba(f.data(), f.stride, query.color, threshold, 1, 1, 130, 80)
                        != reference(f, query).size() / 2) throw std::runtime_error("channel count");
            }
        }
    }
    std::cout << "vector correctness: 65536 hit masks, RGBA/BGRA, thresholds and anchor swaps PASS\n";
}
void premultipliedCorrectness() {
    std::vector<uint8_t> straight(256 * 256);
    for (int alpha = 1; alpha <= 255; ++alpha) {
        for (int value = 0; value <= alpha; ++value) {
            straight[alpha * 256 + value] = (value * 255 + alpha / 2) / alpha;
        }
    }
    Frame raw(97, 83, 4, 13), decoded(97, 83, 4, 13);
    auto setPremultiplied = [&](int x, int y, uint32_t color) {
        raw.set(x, y, color);
        const auto* bytes = raw.pixel(x, y);
        const auto* lookup = straight.data() + bytes[3] * 256;
        decoded.set(x, y, (uint32_t(lookup[bytes[0]]) << 16)
                            | (uint32_t(lookup[bytes[1]]) << 8) | lookup[bytes[2]]);
    };
    for (int y = 0; y < raw.height; ++y) {
        for (int x = 0; x < raw.width; ++x) {
            setPremultiplied(x, y, x < 32 || x >= 64 ? 0xff102030 : 0x80102030);
        }
    }
    setPremultiplied(35, 1, 0x800d2244);
    setPremultiplied(33, 81, 0x800d2244);
    setPremultiplied(96, 82, 0x00000000);

    auto scan = [&](const Query& q) {
        std::vector<int> out;
        bool valid = aijs_color::scan<true>(raw.data(), raw.width, raw.height, raw.stride, 4, 0, 2,
            q.color, q.offsets, q.threshold, q.x, q.y, q.width, q.height, [&](int x, int y) {
                out.push_back(x); out.push_back(y); return out.size() / 2 < size_t(q.max);
            }, straight.data());
        return std::make_pair(valid, out);
    };
    auto compare = [&](const Query& q) {
        const auto [valid, out] = scan(q);
        if (!valid || out != reference(decoded, q)) {
            throw std::runtime_error("premultiplied scan mismatch");
        }
    };

    // Opaque SIMD lanes, mixed blocks, row padding, and scalar tails.
    compare({0xff102030, {}, 0, 0, 0, 97, 83, 10000});
    compare({0xff204060, {}, 1, 3, 1, 94, 82, 10000});
    compare({0, {}, 0, 64, 75, 33, 8, 1});
    // Positive and negative offsets crossing the ROI and alpha boundaries.
    compare({0xff102030, {{5, 0, 0x1a4487}}, 0, 0, 0, 90, 83, 10000});
    compare({0xff1a4487, {{-4, 0, 0xff102030}}, 0, 32, 1, 5, 1, 10000});
    compare({0xff1a4487, {}, 0, 0, 0, 97, 83, 1});

    raw.set(63, 32, 0x20500000);
    if (scan({0xff010203, {}, 0, 0, 0, 97, 83, 10000}).first) {
        throw std::runtime_error("invalid premultiplied anchor was not rejected");
    }
    if (scan({0xff204060, {{1, 0, 0xff000000}}, 0, 62, 32, 1, 1, 1}).first) {
        throw std::runtime_error("invalid premultiplied offset was not rejected");
    }
    // A later invalid block cannot affect a result which has already been returned.
    const auto [valid, out] = scan({0xff102030, {}, 0, 0, 0, 97, 83, 1});
    if (!valid || out != std::vector<int>{0, 0}) {
        throw std::runtime_error("early opaque result was lost");
    }
    std::cout << "premultiplied correctness: opaque/mixed ROI, offsets, tails and invalid bytes PASS\n";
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
    bench("exact-first-near-end", dense, {0xff102030, {}, 0,0,0,1280,720,1});
    bench("exact-miss", dense, {0xff102031, {}, 0,0,0,1280,720,1});
    bench("dense-prefix-rare-offset", dense, {0xffaabbcc, {{2,0,0xff102030},{0,-1,0xffaabbcc}}, 4,0,0,1280,720,20000});
    bench("dense-first-near-end", dense, {0xffaabbcc, {{2,0,0xff102030}},4,0,0,1280,720,1});
    bench("pure-color-max-20000", dense, {0xffaabbcc, {},4,0,0,1280,720,20000});
    bench("small-roi-negative-offset", dense, {0xffaabbcc, {{-3,-1,0xffaabbcc}},0,100,100,60,50,20000});
}
int main() { correctness(); vectorCorrectness(); premultipliedCorrectness(); benchmark(); return 0; }
