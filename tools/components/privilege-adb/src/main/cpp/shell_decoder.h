// SPDX-License-Identifier: Apache-2.0
#pragma once
#include <cstddef>
#include <cstdint>
#include <stdexcept>
#include <vector>

namespace aijspro {
// shell_v2 is a byte stream over arbitrary ADB WRTE packet boundaries.
class ShellDecoder {
public:
    using Bytes = std::vector<uint8_t>;
    Bytes out, err;
    int exit = -1;
    explicit ShellDecoder(size_t limit = 1024 * 1024) : limit_(limit) {}
    void feed(const Bytes& bytes) {
        // A WRTE can finish one maximum-size frame and carry the next frame's header.
        const size_t maxBuffered = 2 * limit_ + 10;
        if (bytes.size() > maxBuffered || pending_.size() > maxBuffered - bytes.size())
            throw std::runtime_error("ADB_OUTPUT_LIMIT");
        pending_.insert(pending_.end(), bytes.begin(), bytes.end());
        size_t offset = 0;
        while (pending_.size() - offset >= 5) {
            uint8_t id = pending_[offset];
            const uint8_t* p = pending_.data() + offset + 1;
            uint32_t length = uint32_t(p[0]) | uint32_t(p[1]) << 8 | uint32_t(p[2]) << 16 | uint32_t(p[3]) << 24;
            if (length > limit_) throw std::runtime_error("ADB_OUTPUT_LIMIT");
            if (pending_.size() - offset - 5 < length) break;
            if (exit >= 0) throw std::runtime_error("ADB_SHELL_PROTOCOL_ERROR");
            if (id == 1 || id == 2) {
                if (out.size() + err.size() + length > limit_) throw std::runtime_error("ADB_OUTPUT_LIMIT");
                Bytes& output = id == 1 ? out : err;
                output.insert(output.end(), pending_.begin() + offset + 5, pending_.begin() + offset + 5 + length);
            } else if (id == 3 && length == 1) exit = pending_[offset + 5];
            else throw std::runtime_error("ADB_SHELL_PROTOCOL_ERROR");
            offset += 5 + length;
        }
        pending_.erase(pending_.begin(), pending_.begin() + offset);
    }
    void finish() const {
        if (!pending_.empty() || exit < 0) throw std::runtime_error("ADB_SHELL_EXIT_MISSING");
    }
private:
    size_t limit_;
    Bytes pending_;
};
} // namespace aijspro
