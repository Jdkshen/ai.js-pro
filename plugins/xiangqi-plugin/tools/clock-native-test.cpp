#include "pikafish_clock.h"
#include <cstdlib>
#include <iostream>
int main() {
    using PikafishBridge::ClockLimits;
    int count = 0;
    auto check = [&](bool ok) { if (!ok) std::exit(1); ++count; };
    ClockLimits c{60000, 50000, 1000, 500, 0, 100};
    check(c.valid());
    check(c.command() == "go wtime 60000 btime 50000 winc 1000 binc 500");
    check(c.defaultTimeout() == 62000);
    c.movesToGo = 20;
    check(c.command() == "go wtime 60000 btime 50000 winc 1000 binc 500 movestogo 20");
    c.wtime = 86400000; check(c.defaultTimeout() == 600000);
    c.wtime = 1000; c.btime = 1000; check(c.defaultTimeout() == 8000);
    c.wtime = 0; check(!c.valid()); c.wtime = 86400001; check(!c.valid());
    c.wtime = 1000; c.winc = -1; check(!c.valid()); c.winc = 3600001; check(!c.valid());
    c.winc = 0; c.movesToGo = 1001; check(!c.valid()); c.movesToGo = 0;
    c.overheadMs = 5001; check(!c.valid()); c.overheadMs = -1; check(!c.valid());
    c.overheadMs = 0; check(c.valid());
    std::cout << "PASS " << count << " native clock checks\n";
}
