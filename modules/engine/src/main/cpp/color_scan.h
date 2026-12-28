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
    uint32_t color;
};

#if defined(__ARM_NEON)
struct NeonRgbaRange {
    uint8x16_t target[3], tolerance;

    NeonRgbaRange(uint32_t color, int threshold, int red) {
        target[0] = vdupq_n_u8(red == 0 ? color >> 16 : color);
        target[1] = vdupq_n_u8(color >> 8);
        target[2] = vdupq_n_u8(red == 0 ? color : color >> 16);
        tolerance = vdupq_n_u8(threshold);
    }

    uint8x16_t matches(const uint8x16x4_t& pixels) const {
        // The largest absolute RGB difference is within tolerance iff all three
        // channels are. Unsigned absolute difference cannot wrap at 0 or 255.
        const auto a = vabdq_u8(pixels.val[0], target[0]);
        const auto b = vabdq_u8(pixels.val[1], target[1]);
        const auto c = vabdq_u8(pixels.val[2], target[2]);
        return vcleq_u8(vmaxq_u8(vmaxq_u8(a, b), c), tolerance);
    }

    uint8x16_t matches(const uint8_t* data) const {
        return matches(vld4q_u8(data));
    }
};
#if defined(__aarch64__)
// Narrow pairs of 00/ff flags to two nibbles, one per pixel. On Android's
// little-endian ABIs the least significant nibble represents the leftmost pixel.
inline uint64_t hitNibbles(uint8x16_t mask) {
    return vget_lane_u64(vreinterpret_u64_u8(vshrn_n_u16(vreinterpretq_u16_u8(mask), 4)), 0);
}
inline int nextHit(uint64_t& hits) {
    const int bit = __builtin_ctzll(hits);
    hits ^= uint64_t(15) << bit;
    return bit / 4;
}
#endif
#endif

// Count only, so a dense match does not have to emit a coordinate for each lane.
inline size_t countRgba(const uint8_t* data, std::ptrdiff_t rowStride, uint32_t color,
                        int threshold, int x, int y, int width, int height) {
    threshold = std::clamp(threshold, 0, 255);
    if (threshold == 255) return size_t(width) * height;
    const Range range(color, threshold, 0, 2);
#if defined(__ARM_NEON)
    const NeonRgbaRange vectorRange(color, threshold, 0);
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
    probes.push_back({0, Range(firstColor, threshold, red, blue), firstColor});
    for (const auto& p : offsets) {
        probes.push_back({std::ptrdiff_t(p.y) * rowStride + std::ptrdiff_t(p.x) * pixelStride,
                          Range(p.color, threshold, red, blue), p.color});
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
    const auto anchor = probes[0];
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
    const NeonRgbaRange vectorRange(anchor.color, threshold, red);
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
                auto hits = hitNibbles(mask);
                while (hits) {
                    const int i = nextHit(hits);
                    if ((opaque || matches(anchor.range, base + anchor.delta + i * 4))
                        && !check(base + i * 4, col + i, row)) return valid;
                }
            }
#endif
        } else if (pixelStride == 4) {
            for (; col + 16 <= right; col += 16, base += 64) {
                const auto mask = vectorRange.matches(base + anchor.delta);
#if defined(__aarch64__)
                auto hits = hitNibbles(mask);
                while (hits) {
                    const int i = nextHit(hits);
                    if (!check(base + i * 4, col + i, row)) return true;
                }
#else
                uint8_t hits[16]; vst1q_u8(hits, mask);
                for (int i = 0; i < 16; ++i) if (hits[i] && !check(base + i * 4, col + i, row)) return true;
#endif
            }
        }
#elif defined(__SSE2__)
        if (!Premultiplied && pixelStride == 4) {
            uint32_t low, high;
            // memcpy avoids alignment and strict-aliasing assumptions.
            __builtin_memcpy(&low, anchor.range.low, 4); __builtin_memcpy(&high, anchor.range.high, 4);
            const auto lo = _mm_set1_epi32(static_cast<int>(low));
            const auto span = _mm_sub_epi8(_mm_set1_epi32(static_cast<int>(high)), lo);
            for (; col + 4 <= right; col += 4, base += 16) {
                const auto value = _mm_loadu_si128(reinterpret_cast<const __m128i*>(base + anchor.delta));
                // Bytes below low wrap to values greater than high - low.
                // Alpha's span is 255, so it cannot reject a pixel.
                const auto diff = _mm_sub_epi8(value, lo);
                const auto mask = _mm_cmpeq_epi32(_mm_min_epu8(diff, span), diff);
                unsigned hits = static_cast<unsigned>(_mm_movemask_ps(_mm_castsi128_ps(mask)));
                while (hits) {
                    const int i = __builtin_ctz(hits);
                    hits &= hits - 1;
                    if (!check(base + i * 4, col + i, row)) return true;
                }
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
