// SPDX-License-Identifier: GPL-3.0-or-later
// Extend the pinned syscall dispatcher in its own translation unit, without
// editing upstream. All calls use its existing PACE-safe injected call path.
#include "syscall_dispatch.cpp"

#include <algorithm>
#include <array>
#include "Defer.h"

bool palmMemoryProbe(SyscallDispatch* sd, std::array<int64_t,6>& out) {
    // Storage total/free, dynamic total/free/largest, storage largest.
    out.fill(-1);
    if(!syscallDispatchM68kSupport(sd)||!syscallDispatchPrepare(sd))return false;
    constexpr uint32_t flags=SC_EXECUTE_PURE;
    // CardInfo fields, strings and heap outputs live in guest-owned scratch.
    const uint32_t scratch=syscall68k_MemPtrNew(sd,flags,128);
    if(!scratch)return false;
    Defer freeScratch([&](){syscall68k_MemPtrFree(sd,flags,scratch);});
    if(!syscall68k_MemNumCards(sd,flags))return false;
    const uint16_t cardErr=syscall68k(sd,flags,SYSCALL_68K_MEM_CARD_INFO,false,[=](){
        pacePush32(scratch+80); // free
        pacePush32(scratch+76); // RAM/store size
        pacePush32(scratch+72); // ROM
        pacePush32(scratch+68); // date
        pacePush32(scratch+64); // version
        pacePush32(scratch+32); // manufacturer
        pacePush32(scratch);    // name
        pacePush16(0);
    });
    if(!cardErr){out[0]=paceGet32(scratch+76);out[1]=paceGet32(scratch+80);}
    const uint16_t heaps=syscall68k(sd,flags,SYSCALL_68K_MEM_NUM_RAM_HEAPS,false,[](){pacePush16(0);});
    if(heaps==0||heaps>64)return true;
    bool dynamicFound=false,storageFound=false,heapError=false;
    int64_t dynTotal=0,dynFree=0,dynLargest=0,storageLargest=0;
    for(uint16_t index=0;index<heaps;index++){
        const uint16_t id=syscall68k(sd,flags,SYSCALL_68K_MEM_HEAP_ID,false,[=](){pacePush16(index);pacePush16(0);});
        const bool dynamic=(syscall68k(sd,flags,SYSCALL_68K_MEM_HEAP_DYNAMIC,false,[=](){pacePush16(id);})&0xff)!=0;
        const uint32_t size=syscall68k(sd,flags,SYSCALL_68K_MEM_HEAP_SIZE,false,[=](){pacePush16(id);});
        const uint16_t err=syscall68k(sd,flags,SYSCALL_68K_MEM_HEAP_FREE_BYTES,false,[=](){
            pacePush32(scratch+88);pacePush32(scratch+84);pacePush16(id);
        });
        if(err){heapError=true;continue;}
        const uint32_t available=paceGet32(scratch+84), largest=paceGet32(scratch+88);
        if(available>size||largest>available){heapError=true;continue;}
        if(dynamic){dynamicFound=true;dynTotal+=size;dynFree+=available;dynLargest=std::max(dynLargest,int64_t(largest));}
        else {storageFound=true;storageLargest=std::max(storageLargest,int64_t(largest));}
    }
    if(!heapError&&dynamicFound){out[2]=dynTotal;out[3]=dynFree;out[4]=dynLargest;}
    if(!heapError&&storageFound)out[5]=storageLargest;
    return true;
}
