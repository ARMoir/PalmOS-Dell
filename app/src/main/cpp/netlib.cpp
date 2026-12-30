// SPDX-License-Identifier: GPL-3.0-or-later
// Palm 68K NetMgr.h ABI. All guest state and descriptors belong to the
// emulator worker. Only a copy of a hostname may leave that thread.
#include "netlib.h"
#include "CPU.h"
#include "pace.h"
#include "syscall_68k.h"
#include <jni.h>
#include <arpa/inet.h>
#include <netdb.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <sys/socket.h>
#include <unistd.h>
#include <algorithm>
#include <array>
#include <atomic>
#include <cerrno>
#include <cstring>
#include <future>
#include <string>
#include <thread>
#include <vector>

namespace {
using U = uint32_t;
// Private refnum: all other libraries reuse the same trap numbers.
constexpr unsigned ref = 0x7ffe;
enum Error {
    ok=0, alreadyOpen=0x1201, notOpen=0x1202, stillOpen=0x1203, param=0x1204,
    exhausted=0x1205, resources=0x1206, badSocket=0x1208,
    tooBig=0x120a, disconnected=0x120b, offline=0x120c, small=0x120d,
    unsupported=0x120e, timedOut=0x1212, connected=0x1213, closed=0x1214,
    setting=0x1218, noInterface=0x121c, protocol=0x122b, unknownService=0x122c, unreachable=0x122d,
    wouldBlock=0x122f, dnsTimeout=0x123a, noHost=0x123e
};
struct Channel {
    int fd=-1;
    bool nonblocking=false;
    void reset() { if(fd>=0) close(fd); fd=-1; nonblocking=false; }
};
std::array<Channel,32> channels; // Palm FD set, bit zero reserved for stdin.
bool enabled=false, online=false;
unsigned opens=0;
U lookups=0, connects=0, sent=0, received=0, lastError=0, lastTrap=0;
U libraryFinds=0, rejectedPointers=0;
void disconnect() {
    for(auto& ch:channels) ch.reset();
    opens=0;
}
int translate(int e) {
    switch(e) {
        case 0:return ok;
        case EAGAIN:return wouldBlock;
        case EINPROGRESS:case EALREADY:return wouldBlock;
        case ETIMEDOUT:return timedOut;
        case EISCONN:return connected;
        case ECONNRESET:case EPIPE:return closed;
        case ENOTCONN:return disconnected;
        case ENETDOWN:case ENETUNREACH:return offline;
        case EINVAL:return param;
        case EMSGSIZE:return tooBig;
        default:return unreachable;
    }
}
// Palm timeout in 100 Hz ticks. Bound even infinite guest calls so a
// stalled server cannot indefinitely hold up input and session saves.
int millis(int32_t ticks) { return ticks<0 ? 3000 : std::min(ticks,300)*10; }
int ready(Channel& ch,short events,int32_t ticks) {
    pollfd p{ch.fd,events,0};
    int n=poll(&p,1,ch.nonblocking?0:millis(ticks));
    if(n<0) return translate(errno);
    return n ? ok : (ch.nonblocking || !ticks ? wouldBlock : timedOut);
}
std::atomic<bool> resolving{false};
U resolve(std::string name,int32_t ticks) {
    if(name.empty()) throw noHost;
    in_addr numeric{};
    if(inet_pton(AF_INET,name.c_str(),&numeric)==1) return ntohl(numeric.s_addr);
    if(resolving.exchange(true)) throw dnsTimeout;
    std::future<U> result;
    try {
        std::packaged_task<U()> task([name] {
            addrinfo hints{}, *list=nullptr;
            hints.ai_family=AF_INET;
            hints.ai_socktype=SOCK_STREAM;
            U ip=0;
            if(!getaddrinfo(name.c_str(),nullptr,&hints,&list)) {
                if(list) ip=ntohl(reinterpret_cast<sockaddr_in*>(list->ai_addr)->sin_addr.s_addr);
                freeaddrinfo(list);
            }
            resolving=false;
            return ip;
        });
        result=task.get_future();
        std::thread(std::move(task)).detach();
    } catch(...) { resolving=false; throw resources; }
    if(result.wait_for(std::chrono::milliseconds(millis(ticks)))!=std::future_status::ready)
        throw dnsTimeout;
    U ip=result.get();
    if(!ip) throw noHost;
    return ip;
}

// Keep host memory, devices and ROM writes inaccessible even if a Palm
// application passes a bad pointer. 68K fields can be only word aligned.
struct Call {
    ArmCpu* cpu;
    U sp;
    const U ramBytes;
    U err=0;
    bool pointer=false;
    void check(U p,U len,bool write=false) {
        // The guest RAM size is independent of the heap layout. Use the
        // active SoC size, not the original 32 MiB profile's end address.
        // Subtraction after the lower-bound check avoids address overflow.
        constexpr U ramBase=0x20000000;
        if(p>=ramBase && p-ramBase<ramBytes && len<=ramBytes-(p-ramBase)) return;
        if(!write && p>=0x10000000 && p<0x11000000 && len<=0x11000000-p) return;
        ++rejectedPointers;
        throw param;
    }
    U read(U p,unsigned len) {
        check(p,len);
        U val=0;
        for(unsigned i=0;i<len;++i) {
            uint8_t b;
            if(!cpuMemOpExternal(cpu,&b,p+i,1,false)) { ++rejectedPointers; throw param; }
            val=(val<<8)|b;
        }
        return val;
    }
    void put(U p,U val,unsigned len=4) {
        check(p,len,true);
        while(len) {
            uint8_t b=val;
            if(!cpuMemOpExternal(cpu,&b,p+--len,1,true)) { ++rejectedPointers; throw param; }
            val>>=8;
        }
    }
    U w(unsigned offset) { return read(sp+offset,2); }
    U l(unsigned offset) { return read(sp+offset,4); }
    std::string str(U p,unsigned max=255) {
        std::string s;
        for(unsigned i=0;i<=max;++i) {
            char c=read(p+i,1);
            if(!c) return s;
            s+=c;
        }
        throw param;
    }
    void copy(U p,const void* data,unsigned len) {
        check(p,len,true);
        for(unsigned i=0;i<len;++i) put(p+i,static_cast<const uint8_t*>(data)[i],1);
    }
    void errorAt(unsigned offset) {
        err=l(offset);
        if(err) check(err,2,true);
    }
    Channel& channel(U id) {
        if(id>=channels.size() || channels[id].fd<0) throw badSocket;
        return channels[id];
    }
    sockaddr_in address(U p,U len) {
        if(len<8 || read(p,2)!=2) throw param;
        sockaddr_in a{};
        a.sin_family=AF_INET;
        a.sin_port=htons(read(p+2,2));
        a.sin_addr.s_addr=htonl(read(p+4,4));
        return a;
    }
    void writeAddress(U p,U len,const sockaddr_in& a) {
        if(read(len,2)<8) throw small;
        put(p,2,2); put(p+2,ntohs(a.sin_port),2); put(p+4,ntohl(a.sin_addr.s_addr)); put(len,8,2);
    }
    U host() {
        ++lookups;
        auto name=str(l(2));
        U p=l(6);
        check(p,568,true);
        U ip=resolve(name,l(10));
        // NetHostInfoBufType includes storage as well as the pointer lists.
        for(U i=0;i<568;i+=4) put(p+i,0);
        put(p,p+16); put(p+4,p+272); put(p+8,2,2); put(p+10,4,2);
        put(p+12,p+536); put(p+536,p+552); put(p+552,ip);
        copy(p+16,name.c_str(),name.size()+1);
        return p;
    }
    U service() {
        // The Android services database varies by OS release. Use common
        // Internet service names with the fixed Palm NetServInfoBuf layout.
        auto name=str(l(2),15);
        auto proto=l(6)?str(l(6),15):"tcp";
        if(proto!="tcp" && proto!="udp") throw protocol;
        U p=l(10),port=0;
        check(p,70,true);
        if(name=="domain") port=53;
        else if(proto=="udp" && name=="ntp") port=123;
        else if(proto=="tcp") {
            if(name=="http" || name=="www") port=80;
            else if(name=="https") port=443;
            else if(name=="ftp") port=21;
            else if(name=="smtp") port=25;
            else if(name=="pop3") port=110;
            else if(name=="imap") port=143;
        }
        if(!port) throw unknownService;
        put(p,p+14); put(p+4,p+30); put(p+8,port,2); put(p+10,p+53);
        copy(p+14,name.c_str(),name.size()+1); put(p+30,0);
        copy(p+53,proto.c_str(),proto.size()+1);
        return p;
    }
    int openSocket() {
        // Palm pushes these two byte enums in the high bytes of words.
        // Web Pro leaves nonzero stack data in the padding bytes.
        unsigned type=read(sp+4,1), proto=w(6);
        if(read(sp+2,1)!=2 || (type!=1 && type!=2) || (proto && proto!=(type==1?6:17))) throw protocol;
        for(unsigned i=1;i<channels.size();i++) if(channels[i].fd<0) {
            int kind=type==1?SOCK_STREAM:SOCK_DGRAM;
            int fd=socket(AF_INET,kind|SOCK_NONBLOCK|SOCK_CLOEXEC,0);
            if(fd<0) throw resources;
            channels[i].fd=fd;
            return i;
        }
        throw exhausted;
    }
    int connectSocket(Channel& ch) {
        auto a=address(l(4),w(8));
        int32_t ticks=l(10);
        ++connects;
        if(connect(ch.fd,reinterpret_cast<sockaddr*>(&a),sizeof(a))==0) return 0;
        if(errno!=EINPROGRESS || ch.nonblocking || !ticks) throw translate(errno);
        if(int e=ready(ch,POLLOUT,ticks)) throw e;
        int status=0;
        socklen_t size=sizeof(status);
        if(getsockopt(ch.fd,SOL_SOCKET,SO_ERROR,&status,&size)) throw translate(errno);
        if(status) throw translate(status);
        return 0;
    }
    int option(Channel& ch,bool get) {
        U level=w(4),opt=w(6),p=l(8),len=get?read(l(12),2):w(12);
        if(len!=1 && len!=2 && len!=4) throw param;
        int val=get?0:read(p,len);
        if(level==0xffff && opt==0x80 && !get && len==4) {
            linger v{int(read(p,2)!=0),0}; // never block the emulation worker on close
            if(read(p+2,2)) v.l_onoff=0;
            if(setsockopt(ch.fd,SOL_SOCKET,SO_LINGER,&v,sizeof(v))) throw translate(errno);
            return 0;
        }
        if(level==0xffff && opt==0x2000) {
            if(get) val=ch.nonblocking;
            else ch.nonblocking=val!=0;
        } else {
            int key;
            if(level==6 && opt==1) key=TCP_NODELAY;
            else if(level==0xffff && opt==8) key=SO_KEEPALIVE;
            else if(level==0xffff && opt==0x1007 && get) key=SO_ERROR;
            else if(level==0xffff && opt==0x1001) key=SO_SNDBUF;
            else if(level==0xffff && opt==0x1002) key=SO_RCVBUF;
            else throw setting;
            int layer=level==6?IPPROTO_TCP:SOL_SOCKET;
            socklen_t n=sizeof(val);
            if(get) {
                if(getsockopt(ch.fd,layer,key,&val,&n)) throw translate(errno);
                if(key==SO_ERROR && layer==SOL_SOCKET) val=translate(val);
            } else if(setsockopt(ch.fd,layer,key,&val,n)) throw translate(errno);
        }
        if(get) put(p,val,len);
        return 0;
    }
    int selectSockets() {
        U width=w(2),r=l(4),wptr=l(8),x=l(12);
        U rd=r?read(r,4):0,wr=wptr?read(wptr,4):0,ex=x?read(x,4):0;
        if(width>32) throw param;
        pollfd fds[32]{};
        for(U i=0;i<width;i++) {
            U mask=1u<<i;
            auto& f=fds[i];
            f.fd=-1;
            if(!i || !((rd|wr|ex)&mask)) continue;
            f.fd=channel(i).fd;
            f.events=((rd&mask)?POLLIN:0)|((wr&mask)?POLLOUT:0)|((ex&mask)?POLLPRI:0);
        }
        int timeout=millis(l(16));
        if(poll(fds,width,(rd&1)?std::min(timeout,20):timeout)<0) throw translate(errno);
        U a=0,b=0,c=0;
        for(U i=1;i<width;i++) {
            auto events=fds[i].revents;
            U mask=1u<<i;
            if(events&(POLLIN|POLLHUP|POLLERR)) a|=rd&mask;
            if(events&(POLLOUT|POLLHUP|POLLERR)) b|=wr&mask;
            if(events&POLLPRI) c|=ex&mask;
        }
        if(r) put(r,a);
        if(wptr) put(wptr,b);
        if(x) put(x,c);
        return __builtin_popcount(a)+__builtin_popcount(b)+__builtin_popcount(c);
    }
    int transfer(Channel& ch,bool rx,bool pb) {
        U p=l(4),flags=w(pb?8:10),addr=pb?read(p,4):l(12);
        U len=pb?p+4:(rx?l(16):w(16));
        int32_t ticks=l(pb?10:(rx?20:18));
        struct Slice { U base,size; };
        std::vector<Slice> parts;
        U total=0;
        auto add=[&](U ptr,U size) {
            if(size>32767-total) throw tooBig;
            if(size) check(ptr,size,rx);
            parts.push_back({ptr,size});
            total+=size;
        };
        if(pb) {
            U vec=read(p+6,4),count=read(p+10,2);
            if(count>16 || read(p+16,2)) throw param;
            check(vec,count*6);
            for(U i=0;i<count;i++,vec+=6) add(read(vec,4),read(vec+4,2));
        } else add(p,w(8));
        if(flags & ~2u || (!rx && flags)) throw unsupported;
        if(!total) return 0;
        sockaddr_in target{};
        socklen_t size=sizeof(target);
        if(addr && !rx) target=address(addr,pb?read(len,2):len);
        if(addr && rx && read(len,2)<8) throw small;
        std::vector<uint8_t> data(total);
        auto* sa=addr?reinterpret_cast<sockaddr*>(&target):nullptr;
        if(int e=ready(ch,rx?POLLIN:POLLOUT,ticks)) throw e;
        if(rx) {
            int n=recvfrom(ch.fd,data.data(),total,(flags&2)?MSG_PEEK:0,sa,addr?&size:nullptr);
            if(n<0) throw translate(errno);
            if(addr && size>=8) writeAddress(addr,len,target);
            U offset=0;
            for(auto part:parts) {
                U used=std::min<U>(part.size,n-offset);
                if(used) copy(part.base,data.data()+offset,used);
                offset+=used;
            }
            if(!(flags&2)) received+=n;
            return n;
        }
        U offset=0;
        for(auto part:parts)
            for(U i=0;i<part.size;i++) data[offset++]=read(part.base+i,1);
        int n=sendto(ch.fd,data.data(),total,MSG_NOSIGNAL,sa,addr?size:0);
        if(n<0) throw translate(errno);
        sent+=n;
        return n;
    }
    // NetMgr.h selectors are offsets from sysLibTrapBase (0xA800).
    U dispatch(unsigned t) {
        // Set the result convention and Err* before checking connectivity.
        pointer=t==5 || t==27 || t==39 || t==40;
        switch(t) {
            case 7:errorAt(12);break;
            case 8:errorAt(8);break;
            case 9:errorAt(18);break;
            case 10:case 21:errorAt(20);break;
            case 11:case 12:case 16:case 18:case 27:errorAt(14);break;
            case 13:case 15:errorAt(10);break;
            case 14:errorAt(16);break;
            case 17:errorAt(22);break;
            case 39:case 40:errorAt(18);break;
            case 19:errorAt(24);break;
            case 20:errorAt(28);break;
            case 41:errorAt(24);break;
        }
        switch(t) {
            case 1:case 59: { // Open, OpenConfig
                U p=l(t==1?2:8);
                if(p) put(p,online?ok:offline,2);
                if(!online) throw offline;
                if(opens==65535) throw resources;
                return opens++?alreadyOpen:ok;
            }
            case 2:
                if(!opens) throw notOpen;
                if(--opens) return stillOpen;
                disconnect();
                return ok;
            case 3:case 4:case 42:return ok;
            case 46:put(l(2),opens,2);return ok;
            case 48:if(!opens) throw notOpen; return ok;
            case 51: // ConnectionRefresh
                if(l(4)) put(l(4),online,1);
                if(l(8)) put(l(8),online?ok:offline,2);
                return online?ok:offline;
            case 5: {
                in_addr a{htonl(l(2))};
                char buf[INET_ADDRSTRLEN];
                if(!inet_ntop(AF_INET,&a,buf,sizeof(buf))) throw param;
                copy(l(6),buf,strlen(buf)+1);
                return l(6);
            }
            case 6: {
                in_addr a{};
                return inet_pton(AF_INET,str(l(2),15).c_str(),&a)==1?ntohl(a.s_addr):0xffffffff;
            }
        }
        if(!online) throw offline;
        switch(t) {
            case 7:return openSocket();
            case 8:channel(w(2)).reset();return 0;
            case 9:case 10:return option(channel(w(2)),t==10);
            case 12:return connectSocket(channel(w(2)));
            case 15:
                if(w(4)>2) throw param;
                if(shutdown(channel(w(2)).fd,w(4))) throw translate(errno);
                return 0;
            case 16:case 17:case 18:case 19:
                return transfer(channel(w(2)),t>=18,t==16 || t==18);
            case 21:return selectSockets();
            case 27:return host();
            case 32: // IFGet
                if(w(2)) throw noInterface;
                if(l(4)) put(l(4),0x736c6970); // 'slip'
                if(l(8)) put(l(8),0,2);
                return 0;
            case 33: { // IFSettingGet
                U attr=w(8),p=l(10),len=l(14);
                if(attr!=1 && attr!=42) throw setting;
                if(!read(len,2)) throw small;
                put(p,attr==1?1:100,1);
                put(len,1,2);
                return ok;
            }
            case 40:return service();
            case 41: {
                int fd=channel(w(2)).fd;
                for(int i=0;i<2;++i) {
                    U p=l(4+8*i);
                    if(!p) continue;
                    sockaddr_in a{};
                    socklen_t n=sizeof(a);
                    auto* sa=reinterpret_cast<sockaddr*>(&a);
                    if(i?getpeername(fd,sa,&n):getsockname(fd,sa,&n)) throw translate(errno);
                    writeAddress(p,l(8+8*i),a);
                }
                return ok;
            }
            default:throw unsupported;
        }
    }
};
}

void netLibReset() { disconnect(); lastError=lastTrap=0; }

bool netLibTrap(ArmCpu* cpu,uint16_t trap,uint32_t ramBytes) {
    Call c{cpu,paceGetAreg(7),ramBytes};
    try {
        if(trap==SYSCALL_68K_SYS_LIB_FIND) {
            if(!enabled) return false;
            U name=c.l(0);
            constexpr char expected[]="Net.lib";
            for(unsigned i=0;i<sizeof(expected);i++) if(c.read(name+i,1)!=expected[i]) return false;
            c.put(c.l(4),ref,2);
            ++libraryFinds;
            paceSetDreg(0,0);
            return true;
        }
        // A saved guest may still hold the private reference after disabling.
        if(trap<0xa800 || c.w(0)!=ref) return false;
    } catch(Error) { return false; }
    U answer=0;
    int error=0;
    try { answer=c.dispatch(trap-0xa800); }
    catch(Error e) { error=e; }
    catch(int e) { error=e; }
    catch(...) { error=resources; }
    if(c.err) {
        try { c.put(c.err,error,2); } catch(Error) { error=param; }
    }
    if(error) {
        if(error!=wouldBlock) { lastError=error; lastTrap=trap; }
        answer=c.pointer?0:(c.err || (trap>=0xa806 && trap<=0xa815) || trap==0xa829?0xffffffff:error);
    }
    if(c.pointer) paceSetAreg(0,answer);
    paceSetDreg(0,answer);
    return true;
}
extern "C" JNIEXPORT void JNICALL Java_com_palmosdell_Core_network(JNIEnv*,jclass,jboolean allow,jboolean active) {
    enabled=allow;
    online=enabled && active;
    if(!online) disconnect();
}
extern "C" JNIEXPORT jintArray JNICALL Java_com_palmosdell_Core_networkDiagnostics(JNIEnv* env,jclass) {
    int live=0;
    for(auto& ch:channels) if(ch.fd>=0) live++;
    jint values[]={enabled,online,live,jint(lookups),jint(connects),jint(sent),jint(received),jint(lastError),jint(lastTrap),
        jint(libraryFinds),jint(rejectedPointers)};
    auto out=env->NewIntArray(11);
    if(out) env->SetIntArrayRegion(out,0,11,values);
    return out;
}
