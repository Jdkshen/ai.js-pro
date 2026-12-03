// SPDX-License-Identifier: Apache-2.0
#include "../src/main/cpp/shell_decoder.h"
#include <cassert>
#include <algorithm>
#include <functional>
#include <iostream>
#include <string>
using Decoder = aijspro::ShellDecoder;
using Bytes = Decoder::Bytes;
Bytes frame(uint8_t id, const Bytes& data) {
    Bytes output{id};
    for (int i = 0; i < 4; ++i) output.push_back(uint8_t(data.size() >> (8 * i)));
    output.insert(output.end(), data.begin(), data.end()); return output;
}
void expectError(const char* code, const std::function<void()>& work) {
    try { work(); }
    catch (const std::runtime_error& error) { assert(std::string(error.what()) == code); return; }
    throw std::runtime_error("expected error was not raised");
}
int main() {
    Bytes stream = frame(1, Bytes{'o','k','\n'});
    Bytes err = frame(2, Bytes{'w','a','r','n'}), exit = frame(3, Bytes{7});
    stream.insert(stream.end(), err.begin(), err.end()); stream.insert(stream.end(), exit.begin(), exit.end());
    // Transport WRTE packets can split every header/payload position, including 32-bit lengths.
    for (size_t chunk = 1; chunk <= stream.size(); ++chunk) {
        Decoder decoder;
        for (size_t start = 0; start < stream.size(); start += chunk)
            decoder.feed(Bytes(stream.begin() + start, stream.begin() + std::min(stream.size(), start + chunk)));
        decoder.finish();
        assert(decoder.out == Bytes({'o','k','\n'}) && decoder.err == Bytes({'w','a','r','n'}) && decoder.exit == 7);
    }
    expectError("ADB_SHELL_EXIT_MISSING", [] { Decoder d; d.feed(frame(1, {})); d.finish(); });
    expectError("ADB_SHELL_EXIT_MISSING", [] { Decoder d; d.feed(Bytes{3,1,0,0,0}); d.finish(); });
    expectError("ADB_SHELL_PROTOCOL_ERROR", [] { Decoder d; d.feed(frame(3, {0})); d.feed(frame(1, {'x'})); });
    expectError("ADB_SHELL_PROTOCOL_ERROR", [] { Decoder d; d.feed(frame(3, {0,0,0,0})); });
    expectError("ADB_SHELL_PROTOCOL_ERROR", [] { Decoder d; d.feed(frame(99, {})); });
    expectError("ADB_OUTPUT_LIMIT", [] { Decoder d(8); d.feed(frame(1, Bytes(9, 0))); });
    expectError("ADB_OUTPUT_LIMIT", [] { Decoder d(8); d.feed(frame(1, Bytes(5, 0))); d.feed(frame(2, Bytes(4, 0))); });
    expectError("ADB_OUTPUT_LIMIT", [] { Decoder d; d.feed(Bytes{1,255,255,255,255}); });
    Decoder maximum(8);
    Bytes largest = frame(1, Bytes(8, 42));
    maximum.feed(Bytes(largest.begin(), largest.end() - 1));
    Bytes tail{largest.back()}; tail.insert(tail.end(), exit.begin(), exit.end());
    maximum.feed(tail); maximum.finish(); assert(maximum.out.size() == 8 && maximum.exit == 7);
    std::cout << "shell_v2 fragmentation and malformed/limit checks passed\n";
}
