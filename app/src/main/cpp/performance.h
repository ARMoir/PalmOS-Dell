// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
#include <cstdint>
#include <limits>

namespace palmPerformance {
// Stable IDs shared with PerformanceProfile.java. Unlimited removes the
// user-specified cap; MainLoop still adapts to the host at <=97% load.
struct Profile { uint32_t limit, load; };
constexpr Profile profiles[]={
    {50000000,65},{100000000,93},{180000000,97},
    {300000000,97},{std::numeric_limits<uint32_t>::max(),97}
};
constexpr int balanced=1, fast=2;
inline bool valid(int id) { return id>=0 && id<5; }

// MainLoop::Cycle returns emulated seconds (actual cycles / target).
// Reconstruct the executed cycles and divide by elapsed monotonic wall
// time, including time between calls, not just the CPU's busy time.
class Sample {
    bool active=false;
    uint64_t begin=0,last=0;
    double cycles=0;
    int64_t result=-1;
public:
    void reset() { active=false; begin=last=0; cycles=0; result=-1; }
    void add(uint64_t start,uint64_t end,double emulatedSeconds,uint32_t target) {
        if(end<start) { reset(); return; }
        if(!active || start<last || start-last>2000000) {
            reset(); active=true; begin=start;
        }
        cycles+=emulatedSeconds*target;
        last=end;
        const uint64_t span=end-begin;
        if(span>=500000) {
            result=static_cast<int64_t>(cycles*1000000.0/span+0.5);
            cycles=0; begin=end;
        }
    }
    int64_t rate(uint64_t now) const {
        return active && now>=last && now-last<=2000000 ? result : -1;
    }
};
}
