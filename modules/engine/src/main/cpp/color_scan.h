#pragma once

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <vector>
#if defined(__ARM_NEON)
#include <arm_neon.h>
#elif defined(__SSE2__)
#include <emmintrin.h>
#endif

// Shared by QuickJS NativeFrames and the Rhino/Node JNI bulk pixel path.
// No image conversion, frame cache, JNI calls, or output allocation in the scan.
namespace aijs_color {
struct Offset { int x, y; uint32_t color; };
struct Range {
    uint8_t low[4], high[4];
    Range(uint32_t color, int threshold, int red, int blue) {
        std::fill(low, low + 4, 0); std::fill(high, high + 4, 255);
        const int indices[] = {red, 1, blue};
        for (int c = 0; c < 3; ++c) {
            const int value = (color >> (16 - c * 8)) & 255;
            low[indices[c]] = static_cast<uint8_t>(std::max(0, value - threshold));
            high[indices[c]] = static_cast<uint8_t>(std::min(255, value + threshold));
        }
    }
    bool matches(const uint8_t* pixel, int red, int blue) const {
        return pixel[red] >= low[red] && pixel[red] <= high[red]
            && pixel[1] >= low[1] && pixel[1] <= high[1]
            && pixel[blue] >= low[blue] && pixel[blue] <= high[blue];
    }
};
struct Probe {
    std::ptrdiff_t delta;
    Range range;
};

#if defined(__ARM_NEON)
struct NeonRgbaRange {
    uint8x16_t low[3], high[3];

    explicit NeonRgbaRange(const Range& range) {
        for (int channel = 0; channel < 3; ++channel) {
            low[channel] = vdupq_n_u8(range.low[channel]);
            high[channel] = vdupq_n_u8(range.high[channel]);
        }
    }

    uint8x16_t matches(const uint8x16x4_t& pixels) const {
        auto hits = vandq_u8(vcgeq_u8(pixels.val[0], low[0]), vcleq_u8(pixels.val[0], high[0]));
        for (int channel = 1; channel < 3; ++channel) {
            hits = vandq_u8(hits, vandq_u8(vcgeq_u8(pixels.val[channel], low[channel]),
                                           vcleq_u8(pixels.val[channel], high[channel])));
        }
        return hits;
    }

    uint8x16_t matches(const uint8_t* data) const {
        return matches(vld4q_u8(data));
    }
};
#endif

// Count only, so a dense match does not have to emit a coordinate for each lane.
inline size_t countRgba(const uint8_t* data, std::ptrdiff_t rowStride, uint32_t color,
                        int threshold, int x, int y, int width, int height) {
    threshold = std::clamp(threshold, 0, 255);
    if (threshold == 255) return size_t(width) * height;
    const Range range(color, threshold, 0, 2);
#if defined(__ARM_NEON)
    const NeonRgbaRange vectorRange(range);
#endif
    size_t count = 0;
    for (int row = 0; row < height; ++row) {
        const auto* pixel = data + (std::ptrdiff_t(y) + row) * rowStride + std::ptrdiff_t(x) * 4;
        int col = 0;
#if defined(__ARM_NEON)
        for (; col + 16 <= width; col += 16, pixel += 64) {
            const auto hits = vshrq_n_u8(vectorRange.matches(pixel), 7);
#if defined(__aarch64__)
            count += vaddvq_u8(hits);
#else
            const auto pairs = vpaddlq_u8(hits);
            const auto quads = vpaddlq_u16(pairs);
            const auto halves = vpaddlq_u32(quads);
            count += vgetq_lane_u64(halves, 0) + vgetq_lane_u64(halves, 1);
#endif
        }
#endif
        for (; col < width; ++col, pixel += 4) count += range.matches(pixel, 0, 2);
    }
    return count;
}

#if defined(__ARM_NEON) && defined(__aarch64__)
// Each interval covers every raw byte in the alpha bucket that could match.
// A lane inside the interval still needs the exact conversion-table check.
struct AlphaBuckets {
    uint8x16_t low[3], high[3];

    void build(const Range& range, const uint8_t* straight) {
        for (int channel = 0; channel < 3; ++channel) {
            uint8_t lower[16], upper[16];
            std::fill(lower, lower + 16, 255);
            std::fill(upper, upper + 16, 0);
            for (int alpha = 0; alpha < 256; ++alpha) {
                const auto* row = straight + alpha * 256;
                const auto* end = row + alpha + 1; // Legal premultiplied bytes are <= alpha.
                const auto* first = std::lower_bound(row, end, range.low[channel]);
                const auto* last = std::upper_bound(first, end, range.high[channel]);
                if (first == last) continue;
                const int bucket = alpha >> 4;
                lower[bucket] = std::min(lower[bucket], static_cast<uint8_t>(first - row));
                upper[bucket] = std::max(upper[bucket], static_cast<uint8_t>(last - row - 1));
            }
            low[channel] = vld1q_u8(lower);
            high[channel] = vld1q_u8(upper);
        }
    }

    uint8x16_t matches(const uint8x16x4_t& pixels) const {
        const auto bucket = vshrq_n_u8(pixels.val[3], 4);
        auto mask = vdupq_n_u8(255);
        for (int channel = 0; channel < 3; ++channel) {
            const auto value = pixels.val[channel];
            mask = vandq_u8(mask, vandq_u8(vcgeq_u8(value, vqtbl1q_u8(low[channel], bucket)),
                                           vcleq_u8(value, vqtbl1q_u8(high[channel], bucket))));
        }
        return mask;
    }
};
#endif

// Anchors stay inside ROI; offset samples may lie outside ROI but inside the frame.
// Every emitted point is the original base coordinate, in row-major order.
// The calibrated premultiplied lookup maps alpha 255 to the original RGB bytes.
// False means raw premultiplied bytes are invalid; the caller must discard partial output.
template<bool Premultiplied = false, class Emit>
bool scan(const uint8_t* data, int frameWidth, int frameHeight,
          std::ptrdiff_t rowStride, int pixelStride, int red, int blue,
          uint32_t firstColor, const std::vector<Offset>& offsets, int threshold,
          int x, int y, int width, int height, Emit emit, const uint8_t* straight = nullptr) {
    if (!data || frameWidth <= 0 || frameHeight <= 0 || pixelStride < 3
        || x < 0 || y < 0 || width <= 0 || height <= 0) return true;
    if constexpr (Premultiplied) {
        if (!straight || pixelStride != 4 || red != 0 || blue != 2) return false;
    }
    threshold = std::max(0, std::min(255, threshold));
    int64_t left = x, top = y;
    int64_t right = std::min<int64_t>(frameWidth, int64_t(x) + width);
    int64_t bottom = std::min<int64_t>(frameHeight, int64_t(y) + height);
    for (const auto& p : offsets) {
        left = std::max(left, -int64_t(p.x));
        top = std::max(top, -int64_t(p.y));
        right = std::min(right, int64_t(frameWidth) - p.x);
        bottom = std::min(bottom, int64_t(frameHeight) - p.y);
    }
    if (left >= right || top >= bottom) return true;
    std::vector<Probe> probes;
    probes.reserve(offsets.size() + 1);
    probes.push_back({0, Range(firstColor, threshold, red, blue)});
    for (const auto& p : offsets) {
        probes.push_back({std::ptrdiff_t(p.y) * rowStride + std::ptrdiff_t(p.x) * pixelStride,
                          Range(p.color, threshold, red, blue)});
    }
    bool valid = true;
    auto matches = [&](const Range& range, const uint8_t* pixel) {
        if constexpr (Premultiplied) {
            const uint8_t alpha = pixel[3];
            if (pixel[0] > alpha || pixel[1] > alpha || pixel[2] > alpha) {
                valid = false;
                return false;
            }
            const auto* row = straight + alpha * 256;
            const uint8_t rgb[] = {row[pixel[0]], row[pixel[1]], row[pixel[2]]};
            return range.matches(rgb, 0, 2);
        }
        return range.matches(pixel, red, blue);
    };
    // Choose a rare test color once, rather than allocating all first-color matches
    // or repeatedly checking a dense background before a distinctive offset color.
    if (probes.size() > 1 && (right - left) * (bottom - top) >= 4096) {
        const int64_t area = (right - left) * (bottom - top);
        size_t best = 0; int bestHits = 65;
        const size_t considered = std::min<size_t>(16, probes.size());
        for (size_t p = 0; p < considered; ++p) {
            int hits = 0;
            for (int s = 0; s < 64; ++s) {
                const int64_t at = area * s / 64;
                const auto* pixel = data + (top + at / (right - left)) * rowStride
                    + (left + at % (right - left)) * pixelStride + probes[p].delta;
                hits += matches(probes[p].range, pixel);
            }
            if (!valid) return false;
            if (hits < bestHits) { bestHits = hits; best = p; }
            if (hits == 0) break;
        }
        if (best != 0) std::swap(probes[0], probes[best]);
    }
    const auto& anchor = probes[0];
    auto check = [&](const uint8_t* base, int col, int row) {
        for (size_t i = 1; i < probes.size(); ++i) {
            if (!matches(probes[i].range, base + probes[i].delta)) return valid;
        }
        return emit(col, row);
    };
#if defined(__ARM_NEON) && defined(__aarch64__)
    AlphaBuckets buckets;
    bool bucketsReady = false;
    const bool useBuckets = (right - left) * (bottom - top) >= 4096;
#endif
#if defined(__ARM_NEON)
    const NeonRgbaRange vectorRange(anchor.range);
#endif
    for (int row = static_cast<int>(top); row < bottom; ++row) {
        int col = static_cast<int>(left);
        const auto* base = data + row * rowStride + col * pixelStride;
#if defined(__ARM_NEON)
        if constexpr (Premultiplied) {
#if defined(__aarch64__)
            for (; col + 16 <= right; col += 16, base += 64) {
                const auto pixels = vld4q_u8(base + anchor.delta);
                const auto alpha = pixels.val[3];
                const bool opaque = vminvq_u8(alpha) == 255;
                uint8x16_t mask;
                if (opaque) {
                    mask = vectorRange.matches(pixels);
                } else {
                    // Keep small mixed regions on the scalar lookup path.
                    if (!useBuckets) break;
                    const auto maxRgb = vmaxq_u8(vmaxq_u8(pixels.val[0], pixels.val[1]), pixels.val[2]);
                    if (vmaxvq_u8(vcgtq_u8(maxRgb, alpha))) return false;
                    if (!bucketsReady) {
                        buckets.build(anchor.range, straight);
                        bucketsReady = true;
                    }
                    mask = buckets.matches(pixels);
                }
                if (!vmaxvq_u8(mask)) continue;
                uint8_t hits[16]; vst1q_u8(hits, mask);
                for (int i = 0; i < 16; ++i) {
                    if (hits[i] && (opaque || matches(anchor.range, base + anchor.delta + i * 4))
                        && !check(base + i * 4, col + i, row)) return valid;
                }
            }
#endif
        } else if (pixelStride == 4) {
            for (; col + 16 <= right; col += 16, base += 64) {
                const auto mask = vectorRange.matches(base + anchor.delta);
#if defined(__aarch64__)
                if (!vmaxvq_u8(mask)) continue;
#endif
                uint8_t hits[16]; vst1q_u8(hits, mask);
                for (int i = 0; i < 16; ++i) if (hits[i] && !check(base + i * 4, col + i, row)) return true;
            }
        }
#elif defined(__SSE2__)
        if (!Premultiplied && pixelStride == 4) {
            uint32_t low, high;
            // memcpy avoids alignment and strict-aliasing assumptions.
            __builtin_memcpy(&low, anchor.range.low, 4); __builtin_memcpy(&high, anchor.range.high, 4);
            const auto lo = _mm_set1_epi32(static_cast<int>(low)), hi = _mm_set1_epi32(static_cast<int>(high));
            for (; col + 4 <= right; col += 4, base += 16) {
                const auto value = _mm_loadu_si128(reinterpret_cast<const __m128i*>(base + anchor.delta));
                const auto mask = _mm_and_si128(_mm_cmpeq_epi8(_mm_max_epu8(value, lo), value),
                                               _mm_cmpeq_epi8(_mm_min_epu8(value, hi), value));
                const unsigned hits = static_cast<unsigned>(_mm_movemask_epi8(mask));
                for (int i = 0; i < 4; ++i) if (((hits >> (i * 4)) & 15) == 15
                    && !check(base + i * 4, col + i, row)) return true;
            }
        }
#endif
        for (; col < right; ++col, base += pixelStride) {
            const bool hit = matches(anchor.range, base + anchor.delta);
            if (!valid) return false;
            if (hit && !check(base, col, row)) return valid;
        }
    }
    return true;
}
} // namespace aijs_color
