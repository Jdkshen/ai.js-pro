// Native thermal state/ordering tests; no Android device state is modified.
#include "mobile_thermal.h"
#include <atomic>
#include <chrono>
#include <cstdlib>
#include <iostream>
#include <thread>
using namespace Stockfish::MobileThermal;
int checks = 0;
void check(bool value, const char* name) {
    ++checks;
    if (!value) { std::cerr << "FAIL " << name << '\n'; std::exit(1); }
}
int main() {
    check(decodeBatterySample("XQTHERMAL1 123 1000 407\n", 123, 2000) == 40.7, "broadcast payload");
    check(decodeBatterySample("XQTHERMAL1 123 1000 407\n", 124, 2000) < 0, "foreign UID rejected");
    check(decodeBatterySample("XQTHERMAL1 123 1000 407\n", 123, 16001) < 0, "stale payload rejected");
    check(decodeBatterySample("XQTHERMAL1 123 1000 407\n", 123, 999) < 0, "future timestamp rejected");
    check(decodeBatterySample("XQTHERMAL1 123 1000 -1\n", 123, 2000) < 0, "unavailable broadcast rejected");
    check(decodeBatterySample("XQTHERMAL1 123 1000 1001\n", 123, 2000) < 0, "invalid temperature rejected");
    check(decodeBatterySample("XQTHERMAL1 123 1000 407 trailing", 123, 2000) < 0, "trailing content rejected");
    check(decodeBatterySample("XQTHERMAL2 123 1000 407", 123, 2000) < 0, "unknown format rejected");
    check(decodeBatterySample(std::string(193, 'x'), 123, 2000) < 0, "oversized sample rejected");
    Policy bridge;
    bridge.update({0, -1, true}, 0);
    check(!bridge.known(0) && bridge.plan(true, 0).maxThreads == 1, "stale bridge is conservative despite system zero");
    bridge.update({0, 46, true, true}, 5000);
    bridge.update({0, -1, true}, 10000);
    bridge.update({0, -1, true}, 100000);
    check(bridge.rank() == 3, "lost broadcast cannot clear critical state");
    Policy p;
    check(!p.known(0), "initial unknown");
    check(p.plan(false, 0).maxThreads == 2, "unknown foreground cap");
    check(p.plan(true, 0).maxThreads == 1 && p.plan(true, 0).maxMs == 3000, "unknown ponder cap");
    p.update({0, -1}, 0);
    check(p.rank() == 0 && p.known(0), "NDK-only normal reading is usable");
    check(p.plan(true, 0).maxMs == 10000, "normal ponder budget");
    p.update({1, -1}, 5000);
    check(p.rank() == 1 && p.plan(true, 5000).maxThreads == 1, "warm system status");
    p.update({3, -1}, 10000);
    check(p.rank() == 2 && !p.plan(true, 10000).allowed, "hot disables ponder");
    check(p.plan(false, 10000).maxThreads == 1 && p.plan(false, 10000).maxMs == 4000,
          "hot foreground limits");
    p.update({4, -1}, 15000);
    check(p.rank() == 3 && !p.plan(false, 15000).allowed, "critical blocks new searches");
    p.update({-1, 25}, 80000);
    p.update({-1, 25}, 150000);
    check(p.rank() == 3, "loss of responsible sensor cannot relax protection");
    p.update({0, 25}, 155000);
    p.update({0, 25}, 214999);
    check(p.rank() == 3, "full cooling period required");
    p.update({0, 25}, 215000);
    check(p.rank() == 2, "one-stage recovery");
    p.update({0, 25}, 275000);
    check(p.rank() == 1, "next recovery stage");
    p.update({0, 25}, 335000);
    check(p.rank() == 0, "normal recovered");
    check(!p.known(355000), "stale becomes unknown");
    Policy battery;
    battery.update({0, 40}, 0);
    check(battery.rank() == 1, "battery warm 40");
    battery.update({0, 43}, 5000);
    check(battery.rank() == 2, "battery hot 43");
    battery.update({0, 46}, 10000);
    check(battery.rank() == 3, "battery critical 46");
    battery.update({0, -1}, 20000);
    battery.update({0, -1}, 100000);
    check(battery.rank() == 3, "lost battery sensor cannot recover through system reading");
    battery.update({0, 44.1}, 105000);
    battery.update({0, 44.1}, 170000);
    check(battery.rank() == 3, "battery hysteresis");
    battery.update({0, 43.9}, 175000);
    battery.update({0, 43.9}, 235000);
    check(battery.rank() == 2, "battery recovery below hysteresis threshold");
    Policy invalid;
    invalid.update({99, 999}, 0);
    check(!invalid.known(0), "invalid sensors unavailable");

    Millis now = 0;
    Sample sensor{0, -1};
    int stops = 0, launches = 0;
    Guard guard([&] { ++stops; }, [&] { return sensor; }, [&] { return now; }, {}, false);
    check(guard.begin(true, 2, [&](const Plan& plan) { ++launches; check(plan.maxMs == 10000, "launch budget"); }),
          "normal begin");
    now = 9999; guard.poll();
    check(stops == 0, "no early stop");
    now = 10000; guard.poll(); guard.poll();
    check(stops == 1, "exactly one budget stop");
    check(!guard.finish(), "budget completion is not a thermal pause");
    now = 11000;
    guard.begin(false, 2, [&](const Plan&) { ++launches; });
    guard.poll();
    check(stops == 1 && launches == 2, "old deadline cannot stop new foreground");
    sensor.status = 4; now = 16000; guard.poll();
    check(stops == 2, "critical interrupts ongoing search");
    check(guard.finish(), "critical completion suppresses an obsolete move");
    check(!guard.begin(false, 2, [&](const Plan&) { ++launches; }) && launches == 2,
          "critical never launches work");
    check(guard.status().find("critical") != std::string::npos, "status exposes real policy");

    Millis hitNow = 0;
    int hitStops = 0;
    Guard hit([&] { ++hitStops; }, [] { return Sample{0, -1}; }, [&] { return hitNow; }, {}, false);
    hit.begin(true, 2, [](const Plan&) {});
    hitNow = 9990; hit.ponder_hit();
    hitNow = 11000; hit.poll();
    check(hitStops == 0, "ponderhit cancels background deadline");
    hit.finish();

    Millis warmNow = 0;
    Sample warmSensor{0, -1};
    int warmStops = 0;
    Guard warm([&] { ++warmStops; }, [&] { return warmSensor; }, [&] { return warmNow; }, {}, false);
    warm.begin(true, 2, [](const Plan&) {});
    warmNow = 5000; warmSensor.status = 1; warm.poll();
    check(warmStops == 1, "warming stops oversized active background pool");
    warm.finish();
    warm.begin(true, 2, [&](const Plan& plan) { check(plan.maxThreads == 1 && plan.maxMs == 3000, "warm next launch"); });
    warmNow = 8000; warm.poll();
    check(warmStops == 2, "warm background budget");
    warm.finish();
    warmNow = 10000; warmSensor.status = 3; warm.poll();
    check(!warm.begin(true, 2, [](const Plan&) {}), "hot blocks new background");
    warm.begin(false, 2, [&](const Plan& plan) { check(plan.maxThreads == 1 && plan.maxMs == 4000, "hot next foreground"); });
    warmNow = 14000; warm.poll();
    check(warmStops == 3, "hot foreground budget");
    warm.finish();

    // Real watchdog wakeup and destruction while active: no dangling callback.
    std::atomic<int> realStops{0};
    Config shortConfig; shortConfig.normalPonderMs = 10;
    {
        Guard real([&] { ++realStops; }, [] { return Sample{0, -1}; }, {}, shortConfig);
        real.begin(true, 1, [](const Plan&) {});
        for (int i = 0; i < 100 && !realStops; ++i)
            std::this_thread::sleep_for(std::chrono::milliseconds(5));
        check(realStops == 1, "real monitor stops active search");
        real.finish();
    }
    check(realStops == 1, "monitor joined safely");
    std::cout << "PASS " << checks << " native thermal checks\n";
}
