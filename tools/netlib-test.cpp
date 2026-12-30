// SPDX-License-Identifier: GPL-3.0-or-later
// Exercise the actual NetLib handler with a small 68K memory fixture.
#include "netlib.cpp"
#include <cassert>
#include <cstdio>

static constexpr U ramStart=0x20000000;
static U base=ramStart;
static uint8_t ram[2048];
static U d0,a0;
bool cpuMemOpExternal(ArmCpu*,void* buf,U p,uint_fast8_t n,bool write) {
    if(p<base || p-base>sizeof(ram)-n) return false;
    if(write) memcpy(ram+p-base,buf,n);
    else memcpy(buf,ram+p-base,n);
    return true;
}
U paceGetAreg(uint8_t index) { assert(index==7);return base; }
void paceSetDreg(uint8_t index,U v) { assert(index==0);d0=v; }
void paceSetAreg(uint8_t index,U v) { assert(index==0);a0=v; }

static void runFixture(U ramBytes,U fixtureBase) {
    base=fixtureBase;
    const U out=base+100,addr=base+200,data=base+300;
    memset(ram,0,sizeof(ram));
    netLibReset();
    Call c{nullptr,base,ramBytes};
    const auto rejects=[&](U p,U len,bool write=true){
        try { c.check(p,len,write); } catch(Error e) { return e==param; }
        return false;
    };
    c.check(ramStart,ramBytes,true);
    c.check(ramStart+ramBytes-1,1,true);
    assert(rejects(ramStart+ramBytes-1,2));
    assert(rejects(ramStart+ramBytes,1));
    assert(rejects(ramStart-1,1));
    assert(rejects(ramStart,0xffffffffu));
    assert(rejects(0xfffffff0u,32));
    c.check(0x10000000,1,false);
    assert(rejects(0x10000000,1));
    assert(rejects(0x10ffffff,2,false));
    auto word=[&](U off,U val){c.put(base+off,val,2);};
    auto ptr=[&](U off,U val){c.put(base+off,val);};
    auto trap=[&](unsigned id){assert(netLibTrap(nullptr,0xa800+id,ramBytes));return d0;};
    auto network=[](bool on,bool active){Java_com_palmosdell_Core_network(nullptr,nullptr,on,active);};
    network(false,false);
    ptr(0,data);ptr(4,out);c.copy(data,"Net.lib",8);
    assert(!netLibTrap(nullptr,0xa0ba,ramBytes));
    network(true,false);
    c.put(data,'Z',1);
    assert(!netLibTrap(nullptr,0xa0ba,ramBytes));
    c.put(data,'N',1);
    const U findsBefore=libraryFinds;
    const U rejectsBefore=rejectedPointers;
    ptr(4,ramStart+ramBytes);
    assert(!netLibTrap(nullptr,0xa0ba,ramBytes));
    assert(rejectedPointers==rejectsBefore+1 && libraryFinds==findsBefore);
    ptr(4,out);
    assert(netLibTrap(nullptr,0xa0ba,ramBytes) && c.read(out,2)==ref);
    assert(libraryFinds==findsBefore+1);
    word(0,5);ptr(2,out);
    assert(!netLibTrap(nullptr,0xa801,ramBytes));
    word(0,ref);
    assert(trap(1)==offline && c.read(out,2)==offline);
    network(true,true);
    assert(trap(1)==0 && trap(1)==alreadyOpen && trap(2)==stillOpen);
    ptr(2,data);ptr(6,base+512);ptr(10,150);ptr(14,out);
    c.copy(data,"localhost",10);
    assert(trap(27)==base+512 && a0==d0 && c.read(out,2)==0);
    assert(c.read(c.read(c.read(a0+12,4),4),4)==0x7f000001);
    ptr(6,0xfffffff0);
    assert(trap(27)==0 && !a0 && c.read(out,2)==param);
    c.copy(data,"http",5);
    ptr(6,0);ptr(10,base+512);ptr(18,out);
    assert(trap(40)==base+512 && c.read(a0+8,2)==80);
    c.copy(data,"localhost",10);
    word(2,0x02ff);word(4,0x03ff);word(6,0);ptr(12,out);
    assert(trap(7)==0xffffffff && c.read(out,2)==protocol);
    word(4,0x02ff);
    U id=trap(7);
    assert(id==1 && c.read(out,2)==0);
    int peer=socket(AF_INET,SOCK_DGRAM,0);
    sockaddr_in dest{};
    dest.sin_family=AF_INET;
    dest.sin_addr.s_addr=htonl(INADDR_LOOPBACK);
    socklen_t size=sizeof(dest);
    auto* sa=reinterpret_cast<sockaddr*>(&dest);
    assert(bind(peer,sa,size)==0 && getsockname(peer,sa,&size)==0);
    c.put(addr,2,2);c.put(addr+2,ntohs(dest.sin_port),2);c.put(addr+4,0x7f000001);
    word(2,id);ptr(4,data);word(8,4);word(10,0);ptr(12,addr);word(16,8);ptr(18,50);ptr(22,out);
    assert(trap(17)==4 && c.read(out,2)==0);
    pollfd p{peer,POLLIN,0};
    assert(poll(&p,1,500)==1);
    char b[4];
    assert(recvfrom(peer,b,4,0,sa,&size)==4 && !memcmp(b,"loca",4));
    assert(sendto(peer,"pong",4,0,sa,size)==4);
    word(2,32);ptr(4,out+4);c.put(out+4,1u<<id);ptr(8,0);ptr(12,0);ptr(16,50);ptr(20,out);
    assert(trap(21)==1 && c.read(out+4,4)==(1u<<id));
    word(2,id);ptr(4,data);word(8,4);word(10,0);ptr(12,0);ptr(16,0);ptr(20,0);ptr(24,out);
    assert(trap(19)==4 && c.read(data,4)==0x706f6e67);
    assert(trap(19)==0xffffffff && c.read(out,2)==wouldBlock);
    network(false,true);
    assert(channels[id].fd==-1 && !opens);
    assert(trap(19)==0xffffffff && c.read(out,2)==offline);
    network(true,true);
    assert(trap(19)==0xffffffff && c.read(out,2)==badSocket);
    close(peer);
    printf("NetLib isolation/DNS/UDP/select/disconnect passed: %u MiB RAM, fixture 0x%08x\n",ramBytes>>20,base);
}

int main() {
    for(U mb:{32u,64u,128u}) {
        const U bytes=mb<<20;
        runFixture(bytes,ramStart);
        // Entire stack and every buffer in the high end of guest RAM.
        // At 64/128 MiB this is above the old 0x22000000 boundary.
        runFixture(bytes,ramStart+bytes-sizeof(ram));
    }
    // Specifically exercise addresses within the 128 MiB expanded dynamic heap.
    runFixture(128u<<20,0x23000000);
}
