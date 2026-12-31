// SPDX-License-Identifier: GPL-3.0-or-later
#include "performance.h"
#include <cassert>
#include <cstdio>
using namespace palmPerformance;
int main() {
    assert(!valid(-1)&&!valid(5));
    const uint32_t caps[]={50000000,100000000,180000000,300000000,UINT32_MAX};
    const uint32_t loads[]={65,93,97,97,97};
    for(int i=0;i<5;i++) assert(valid(i)&&profiles[i].limit==caps[i]&&profiles[i].load==loads[i]);
    Sample s;
    assert(s.rate(0)==-1);
    for(uint64_t i=0;i<5;i++) s.add(i*100000,i*100000+100000,0.05,100000000);
    assert(s.rate(500000)==50000000); // 25M cycles / 0.5s wall time
    assert(s.rate(2500001)==-1);
    s.add(3000000,3100000,0.01,100000000);
    assert(s.rate(3100000)==-1);
    s.reset();
    s.add(4100000,4600000,0.25,300000000);
    assert(s.rate(4600000)==150000000);
    s.reset();
    assert(s.rate(4600000)==-1);
    puts("Performance defaults, limits, wall-time sampling and reset passed");
}
