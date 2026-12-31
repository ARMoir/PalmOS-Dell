// SPDX-License-Identifier: GPL-3.0-or-later
#include <jni.h>
#include <algorithm>
#include <array>
#include <atomic>
#include "syscall_dispatch.h"
#include <cstdio>
#include <cerrno>
#include <unistd.h>
#include <sys/stat.h>
#include <cstring>
#include <cstdlib>
#include "sdcard.h"
#include "patch_dispatch.h"
#include "CPU.h"
#include "ROM.h"
#include "md5.h"

void hostInvalidateBatteryCode(ArmCpu* cpu);
bool palmMemoryProbe(SyscallDispatch* sd,std::array<int64_t,6>& out);
#include "pace.h"
#include "netlib.h"
#include "syscall_68k.h"
#include "patch68k.h"
#include <fstream>
#include <memory>
#include <string>
#include <vector>
#include "MainLoop.h"
#include "performance.h"
#include "cputil.h"
#include "soc_pv.h"
#include "rom_info5.h"
#include "audio_queue.h"
#include "db_installer.h"
#include "system_state.h"
#include "session/session_file5.h"

namespace {
int W=480, H=720;
uint32_t RAM=32u<<20;
constexpr size_t MAX_ROM=16u<<20, MAX_SESSION=160u<<20;
DisplayMode MODE=DisplayMode::mode_480x720;
// Upstream SoC has no complete teardown; use exactly one guest per process.
// The September 28 2026 rePalm PV driver uses literal Thumb MOVS
// instructions for plugged and percent. Change only the execution shadow;
// the original NOR, data reads and saved-session identity remain intact.
struct HostBattery {
    int percent=-1, millivolts=0;
    bool plugged=false, supported=false;
    uint32_t armReads=0, paceReads=0, applied=0, halReads=0, v40Reads=0, launcherDockReads=0;
} battery;
constexpr size_t PLUGGED_OFFSET=0x19420, PERCENT_OFFSET=0x19424;
bool guestRam(uint32_t addr,uint32_t size) {
    return size<=RAM && addr>=0x20000000u && addr-0x20000000u<=RAM-size;
}
bool guestByte(ArmCpu* cpu,uint32_t addr,uint8_t& value,bool write) {
    return guestRam(addr,1)&&cpuMemOpExternal(cpu,&value,addr,1,write);
}
bool batteryTrace(void*,uint32_t syscall,uint32_t*) {
    if(syscall==0x401c)++battery.halReads;
    else if(syscall==0x87e0)++battery.v40Reads;
    else ++battery.armReads;
    return true;
}
class AndroidPV final : public SocPV {
public:
    using SocPV::SocPV;
    // The PV registers are serialized but pending input events are not.
    void ReleaseInputs() {
        penEventQueue->Clear();
        keyEventQueue->Clear();
        penDown=false;
        eventQueueTicksAtPenDown=0;
        jammedKey=keyInvalid;
        releaseJammedKeyAt=0;
        OnTouch(-1,-1);
        for(int i=1;i<=10;++i) OnEngageKey(static_cast<KeyId>(i),false);
    }
    void InstallHostPatches(bool verifiedRom) {
        auto* original=static_cast<uint8_t*>(romGetData(rom));
        auto* shadow=static_cast<uint8_t*>(romGetPeepholeBuffer(rom));
        battery.supported=verifiedRom &&
            original[PLUGGED_OFFSET]==0x00 && original[PLUGGED_OFFSET+1]==0x23 &&
            original[PERCENT_OFFSET]==0x58 && original[PERCENT_OFFSET+1]==0x23 &&
            shadow[PLUGGED_OFFSET]==0x00 && shadow[PLUGGED_OFFSET+1]==0x23 &&
            shadow[PERCENT_OFFSET]==0x58 && shadow[PERCENT_OFFSET+1]==0x23;
        // Unknown ROMs are observed, not modified through unverified ABIs.
        patchDispatchAddPatch(patchDispatch,0x87d8,batteryTrace,nullptr,GetCpu());
        patchDispatchAddPatch(patchDispatch,0x87dc,batteryTrace,nullptr,GetCpu());
        patchDispatchAddPatch(patchDispatch,0x401c,batteryTrace,nullptr,GetCpu());
        patchDispatchAddPatch(patchDispatch,0x87e0,batteryTrace,nullptr,GetCpu());
    }
    void ApplyBattery() {
        if(!battery.supported) return;
        auto* shadow=static_cast<uint8_t*>(romGetPeepholeBuffer(rom));
        uint8_t plugged=battery.percent<0?0:battery.plugged?1:0;
        uint8_t percent=battery.percent<0?88:static_cast<uint8_t>(battery.percent);
        if(shadow[PLUGGED_OFFSET]!=plugged || shadow[PERCENT_OFFSET]!=percent) {
            shadow[PLUGGED_OFFSET]=plugged;
            shadow[PERCENT_OFFSET]=percent;
            hostInvalidateBatteryCode(GetCpu());
            ++battery.applied;
        }
    }
};
AndroidPV* soc=nullptr;
AudioQueue* audio=nullptr;
// Android playback is separate from the guest's PCM hardware clock.
// Changing the latter on each Android pause/mute can upset a live DMA stream.
std::atomic<bool> hostAudioEnabled{false}, romAudioHalt{false};
constexpr uint32_t verifiedAudioHaltPc=0x10004e58u;
bool inVerifiedAudioHalt() {
    if(!soc || !battery.supported) return false;
    auto* cpu=soc->GetCpu();
    return !cpuIsModePace(cpu) &&
        (cpuGetRegisters(cpu)[15]&~1u)==verifiedAudioHaltPc &&
        (cpuGetRegExternal(cpu,ARM_REG_NUM_CPSR)&ARM_SR_T);
}
constexpr size_t MAX_CARD=128u<<20;
std::unique_ptr<MainLoop> loop;
int performanceId=palmPerformance::balanced;
palmPerformance::Sample performanceSample;
uint64_t completedTicks=0,lastTickUsec=0,lastEventUsec=0,lastResetUsec=0,resetCount=0;
uint16_t lastObservedTrap=0;
void applyPerformance(int id) {
    if(!loop || !palmPerformance::valid(id)) return;
    performanceId=id;
    const auto profile=palmPerformance::profiles[id];
    loop->SetMaxLoad(profile.load);
    loop->SetCyclesPerSecondLimit(profile.limit);
    performanceSample.reset();
}
void cycleGuest() {
    const uint64_t begin=timestampUsec();
    const double emulated=loop->Cycle(begin);
    lastTickUsec=timestampUsec();
    ++completedTicks;
    performanceSample.add(begin,lastTickUsec,emulated,loop->GetCurrentIps());
    // This verified ROM branches to itself in its audio routine. Stop
    // replaying the abandoned buffer; preserve the guest for diagnostics.
    if(inVerifiedAudioHalt()) romAudioHalt.store(true);
    if(!hostAudioEnabled.load() || romAudioHalt.load()) audioQueueClear(audio);
}
std::vector<uint8_t> rom;
std::vector<jint> pixels(W*H, static_cast<jint>(0xff000000));
std::string path(JNIEnv* env,jstring value) {
    const char* p=env->GetStringUTFChars(value,nullptr);
    if(!p) return {};
    std::string result(p); env->ReleaseStringUTFChars(value,p); return result;
}
bool read(const std::string& name,std::vector<uint8_t>& data,size_t limit) {
    std::ifstream f(name,std::ios::binary|std::ios::ate);
    if(!f) return false;
    auto n=f.tellg(); if(n<=0 || static_cast<uint64_t>(n)>limit) return false;
    data.resize(static_cast<size_t>(n)); f.seekg(0);
    return static_cast<bool>(f.read(reinterpret_cast<char*>(data.data()),n));
}
bool writeAtomic(const std::string& dest,const void* bytes,size_t size) {
    std::string tmp=dest+".tmp";
    std::ofstream f(tmp,std::ios::binary|std::ios::trunc);
    f.write(static_cast<const char*>(bytes),size); f.close();
    if(!f || std::rename(tmp.c_str(),dest.c_str())!=0) { std::remove(tmp.c_str()); return false; }
    return true;
}
bool loadCard(const std::string& file,const std::string& id) {
    if(file.empty() || id.empty() || sdCardInitialized()) return false;
    std::ifstream f(file,std::ios::binary|std::ios::ate);
    if(!f) return false;
    auto n=f.tellg(); if(n<=0 || static_cast<uint64_t>(n)>MAX_CARD || n%SD_SECTOR_SIZE) return false;
    auto size=static_cast<size_t>(n);
    void* data=malloc(size); if(!data) return false;
    f.seekg(0); if(!f.read(static_cast<char*>(data),size)) { free(data); return false; }
    sdCardInitializeWithData(size/SD_SECTOR_SIZE,data,id.c_str()); return true;
}
int inspectRom(const std::vector<uint8_t>& data) {
    if(data.size()<0xac||data.size()%4)return -2;
    for(size_t off=0;off+12<=data.size();off+=32768) {
        if(data[off+8]==0xfe&&data[off+9]==0xed&&data[off+10]==0xbe&&data[off+11]==0xef)return -5;
        if(data[off+8]==0xef&&data[off+9]==0xbe&&data[off+10]==0xed&&data[off+11]==0xfe&&off+0xac>data.size())return -2;
    }
    RomInfo5 info(data.data(),data.size());
    if(!info.IsValid())return -2;
    if(info.GetDeviceType()==DeviceType5::deviceTypePV)return 0;
    return info.GetDeviceType()==DeviceType5::deviceTypeInvalid?-2:-4;
}
bool expandedHeap=false;
bool heapSupported=false;

// September 28 2026 PV only. The low writable region must be a power
// of two. It contains boot data, the dynamic heap and the framebuffer.
// The rest of guest RAM remains Palm database storage. Change the private
// image before constructing the SoC so its instruction and data views agree.
// SessionFile5 compares that image byte-for-byte when restoring a session.
bool configureHeap(uint32_t ramBytes,bool expand) {
    constexpr uint32_t ramBase=0x20000000, boot=0xe000, frame=0xa9000;
    const uint32_t region=ramBytes/2;
    const uint32_t heap=region-boot-frame;
    struct Literal {uint32_t offset,original,replacement;};
    const Literal layout[]={
        {0x2574, 0x003fffff,region-1},            // MPU region 3 size mask
        {0x3410, 0xffc00000,0u-region},           // store length = RAM - region
        {0x1c500,0x20357000,ramBase+boot+heap},   // display base
        {0x23e00,0x2000e000,ramBase+boot},        // dynamic start (guard)
        {0x23e04,0x00349000,heap},
        {0x23e0c,0x20400000,ramBase+region}
    };
    for(const auto& v:layout) {
        uint32_t value;
        memcpy(&value,rom.data()+v.offset,sizeof(value));
        if(value!=v.original)return false;
    }
    if(expand)for(const auto& v:layout)
        memcpy(rom.data()+v.offset,&v.replacement,sizeof(v.replacement));
    return true;
}

// A frozen checkpoint can restore RAM, but must never displace the last
// healthy backup. The next healthy save replaces it without rotating it.
bool rotateSession=false;
bool sessionBlocked=false;
bool restoreFile(const std::string& file) {
    std::vector<uint8_t> saved;
    if(!read(file,saved,MAX_SESSION) || !SessionFile5::IsSessionFile(saved.size(),saved.data()))return false;
    SessionFile5 s;
    if(!s.Deserialize(saved.size(),saved.data()) ||
       s.GetDeviceType()!=static_cast<int>(DeviceType5::deviceTypePV) ||
       s.GetDisplayMode()!=static_cast<int>(MODE) || s.GetRamSize()!=RAM ||
       s.GetNorSize()!=rom.size() || memcmp(s.GetNor(),rom.data(),rom.size()) ||
       s.GetMemorySize()!=soc->GetMemoryData().size || !s.GetSavestateSize())return false;
    memcpy(soc->GetMemoryData().data,s.GetMemory(),s.GetMemorySize());
    if(!soc->Load(s.GetSavestateSize(),const_cast<void*>(s.GetSavestate()))) {
        soc->Reset();
        return false;
    }
    soc->ReleaseInputs();
    return true;
}
int restoreSession(const std::string& state) {
    int warnings=0;
    for(int backup=0;backup<2;++backup) {
        const auto file=backup?state+".previous":state;
        struct stat st{};
        if(stat(file.c_str(),&st)!=0) {
            if(errno==ENOENT)continue;
            sessionBlocked=true;
            warnings|=16;
            continue;
        }
        if(!S_ISREG(st.st_mode)) {
            sessionBlocked=true;
            warnings|=16;
            continue;
        }
        if(restoreFile(file)) {
            // regs[15] is the next PC in the savestate. curInstrPC can be
            // stale until the first instruction executes after load.
            if(inVerifiedAudioHalt()) {
                soc->Reset(); // retain restored RAM, discard halted CPU state
                warnings|=4;
            } else rotateSession=!backup;
            return warnings|(backup?8:0);
        }
        warnings|=1;
        // Keep even a truncated or incompatible image for manual recovery.
        std::string failed=file+".failed-XXXXXX";
        int fd=mkstemp(failed.data());
        if(fd>=0)close(fd);
        if(fd<0 || std::rename(file.c_str(),failed.c_str())!=0) {
            if(fd>=0)std::remove(failed.c_str());
            sessionBlocked=true;
            warnings|=16;
        }
    }
    return warnings;
}
bool checkpoint(const std::string& file,const void* data,size_t size) {
    if(sessionBlocked || file.empty() || size>MAX_SESSION)return false;
    const auto next=file+".next",prev=file+".previous";
    if(!writeAtomic(next,data,size))return false;
    // Keep the active filename valid throughout the rotation on private storage.
    if(rotateSession) {
        const auto tmp=prev+".tmp";
        std::remove(tmp.c_str());
        if(link(file.c_str(),tmp.c_str())!=0 || std::rename(tmp.c_str(),prev.c_str())!=0) {
            std::remove(tmp.c_str());
            std::remove(next.c_str());
            return false;
        }
        std::remove(tmp.c_str()); // rename between two links to the same inode
    }
    if(std::rename(next.c_str(),file.c_str())!=0) {
        std::remove(next.c_str());
        return false;
    }
    rotateSession=!romAudioHalt.load() && !inVerifiedAudioHalt();
    return true;
}

int startGuest(JNIEnv* env,jstring romPath,jstring statePath,const std::string& cardFile,const std::string& cardId,DisplayMode mode=DisplayMode::mode_480x720,int ramMb=32,bool expand=false) {
    if(ramMb!=32 && ramMb!=64 && ramMb!=128)return -6;
    const uint32_t requestedRam=static_cast<uint32_t>(ramMb)<<20;
    if(soc) { if(MODE!=mode||RAM!=requestedRam||expand!=expandedHeap)return -3; soc->SetFramebufferDirty(); return 0; }
    if(!read(path(env,romPath),rom,MAX_ROM)) return -1;
    int romCheck=inspectRom(rom);
    if(romCheck!=0){rom.clear();return romCheck;}
    const bool verifiedRom=rom.size()==0x1000000 &&
        md5(rom.data(),rom.size())=="da381712ae4187bdb0a59f1baf470200";
    heapSupported=verifiedRom && configureHeap(requestedRam,expand);
    if(expand&&!heapSupported){rom.clear();return -8;}
    expandedHeap=expand;
    MODE=mode;RAM=requestedRam;
    auto display=deviceConfigurationDisplayConfigForMode(MODE);
    W=display.width;H=display.height;
    pixels.assign(W*H,static_cast<jint>(0xff000000));
    soc=new AndroidPV(RAM,rom.data(),rom.size(),MODE,-1);
    soc->InstallHostPatches(verifiedRom);
    audio=audioQueueCreate(8192);
    soc->SetAudioQueue(audio);
    soc->SetPcmOutputEnabled(true); // Keep the guest PCM clock stable even while host playback is muted.
    int result=0;
    if(!cardFile.empty() && !loadCard(cardFile,cardId)) result=2;
    const auto state=path(env,statePath);
    const int restore=restoreSession(state);
    result|=restore;
    soc->ApplyBattery();
    if(soc->SdInserted()) {
        if(!soc->SdRemount()) { result|=2; if(sdCardInitialized()) soc->SdInsert(); }
    } else if(sdCardInitialized()) soc->SdInsert();
    loop=std::make_unique<MainLoop>(soc); applyPerformance(palmPerformance::balanced);
    soc->SetFramebufferDirty(); return result;
}
}
// Linker wrap retains upstream NVFS patches and all other PACE behavior.
extern "C" bool __real__Z14patch68kHandlet(uint16_t trap);
extern "C" bool __wrap__Z14patch68kHandlet(uint16_t trap) {
    if(soc) {
        lastObservedTrap=trap;
        if(trap==SYSCALL_68K_EVT_GET_EVENT)lastEventUsec=timestampUsec();
    }
    if(soc && (trap==SYSCALL_68K_SYS_LIB_FIND || trap>=0xa800) &&
       netLibTrap(soc->GetCpu(),trap,RAM)) return true;
    // In the verified PV ROM, AppsViewDisplayBatteryLevel tests bit 3 of
    // HwrDockStatus before calling SysBatteryInfo. The stock dock flag
    // always selects the lightning bolt. Restrict the override to this
    // one caller (PACE PC immediately after the trap); other callers
    // still receive the ROM's complete dock status.
    constexpr uint32_t launcherAfterDockTrap=0x107cd654;
    if(trap==SYSCALL_68K_HWR_DOCK_STATUS && soc && battery.supported &&
       battery.percent>=0 && paceGetPC()==launcherAfterDockTrap) {
        ++battery.launcherDockReads;
        paceSetDreg(0,battery.plugged ? 1u<<3 : 0u);
        return true;
    }
    if(soc&&(trap==SYSCALL_68K_SYS_BATTERY_INFO||trap==SYSCALL_68K_SYS_BATTERY_INFO_V20))
        ++battery.paceReads;
    return __real__Z14patch68kHandlet(trap);
}
extern "C" JNIEXPORT jint JNICALL Java_com_palmosdell_Core_inspectRom(JNIEnv* env,jclass,jstring romPath) {
    std::vector<uint8_t> data;
    return read(path(env,romPath),data,MAX_ROM)?inspectRom(data):-1;
}
extern "C" JNIEXPORT jintArray JNICALL Java_com_palmosdell_Core_batteryDiagnostics(JNIEnv* env,jclass) {
    jint values[]={static_cast<jint>(battery.armReads),static_cast<jint>(battery.paceReads),
        static_cast<jint>(battery.applied),static_cast<jint>(battery.halReads),static_cast<jint>(battery.v40Reads),battery.supported?1:0,
        static_cast<jint>(battery.launcherDockReads)};
    jintArray out=env->NewIntArray(7);
    if(out)env->SetIntArrayRegion(out,0,7,values);
    return out;
}
extern "C" JNIEXPORT jint JNICALL Java_com_palmosdell_Core_start(JNIEnv* env,jclass,jstring romPath,jstring statePath) {
    return startGuest(env,romPath,statePath,"","");
}
extern "C" JNIEXPORT jint JNICALL Java_com_palmosdell_Core_startWithCard(JNIEnv* env,jclass,jstring rom,jstring state,jstring card,jstring id) {
    return startGuest(env,rom,state,path(env,card),path(env,id));
}
extern "C" JNIEXPORT jint JNICALL Java_com_palmosdell_Core_startProfile(JNIEnv* env,jclass,jstring rom,jstring state,jstring card,jstring id,jboolean compact) {
    return startGuest(env,rom,state,path(env,card),path(env,id),compact?DisplayMode::mode_320x480:DisplayMode::mode_480x720);
}
extern "C" JNIEXPORT jint JNICALL Java_com_palmosdell_Core_startMemoryProfile(JNIEnv* env,jclass,jstring rom,jstring state,jstring card,jstring id,jboolean compact,jint ramMb) {
    return startGuest(env,rom,state,path(env,card),path(env,id),compact?DisplayMode::mode_320x480:DisplayMode::mode_480x720,ramMb);
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_palmosdell_Core_supportsExpandedHeap(JNIEnv*,jclass) {
    return soc && heapSupported;
}
extern "C" JNIEXPORT jint JNICALL Java_com_palmosdell_Core_startExpandedProfile(JNIEnv* env,jclass,jstring rom,jstring state,jstring card,jstring id,jboolean compact,jint ramMb) {
    return startGuest(env,rom,state,path(env,card),path(env,id),compact?DisplayMode::mode_320x480:DisplayMode::mode_480x720,ramMb,true);
}
extern "C" JNIEXPORT jlongArray JNICALL Java_com_palmosdell_Core_memoryDiagnostics(JNIEnv* env,jclass) {
    std::array<int64_t,6> values;values.fill(-1);
    if(soc && systemStateIsUiInitialized(soc->GetSystemState()))palmMemoryProbe(soc->GetSyscallDispatch(),values);
    jlong data[7]={soc?static_cast<jlong>(RAM):0,values[0],values[1],values[2],values[3],values[4],values[5]};
    jlongArray result=env->NewLongArray(7);
    if(result)env->SetLongArrayRegion(result,0,7,data);
    return result;
}
extern "C" JNIEXPORT jlongArray JNICALL Java_com_palmosdell_Core_guestDiagnostics(JNIEnv* env,jclass) {
    const uint64_t now=timestampUsec();
    auto age=[now](uint64_t then)->jlong {return then && now>=then?static_cast<jlong>((now-then)/1000):-1;};
    auto* cpu=soc?soc->GetCpu():nullptr;
    const bool pace=cpu&&cpuIsModePace(cpu);
    jlong values[]={static_cast<jlong>(completedTicks),age(lastTickUsec),
        soc?static_cast<jlong>(soc->GetTime()/1000000):-1,
        cpu?static_cast<jlong>(cpuGetRegExternal(cpu,15)):-1,
        cpu?static_cast<jlong>(cpuGetRegExternal(cpu,ARM_REG_NUM_CPSR)):-1,
        pace?static_cast<jlong>(paceGetPC()):-1,
        lastObservedTrap?static_cast<jlong>(lastObservedTrap):-1,age(lastEventUsec),
        soc&&systemStateIsUiInitialized(soc->GetSystemState())?1:0,
        static_cast<jlong>(resetCount),age(lastResetUsec),
        cpu?static_cast<jlong>(cpuGetRegExternal(cpu,14)):-1,
        cpu?static_cast<jlong>(cpuGetRegExternal(cpu,13)):-1,
        romAudioHalt.load()?1:0};
    auto out=env->NewLongArray(14);
    if(out)env->SetLongArrayRegion(out,0,14,values);
    return out;
}
extern "C" JNIEXPORT void JNICALL Java_com_palmosdell_Core_refresh(JNIEnv*,jclass) { if(soc) soc->SetFramebufferDirty(); }
extern "C" JNIEXPORT void JNICALL Java_com_palmosdell_Core_audioEnabled(JNIEnv*,jclass,jboolean enabled) {
    if(!soc) return;
    if(hostAudioEnabled.load()!=static_cast<bool>(enabled)) {
        audioQueueClear(audio);
        hostAudioEnabled.store(enabled);
    }
}
extern "C" JNIEXPORT jint JNICALL Java_com_palmosdell_Core_takeAudio(JNIEnv* env,jclass,jshortArray out) {
    if(!audio || !out || !hostAudioEnabled.load() || romAudioHalt.load()) return 0;
    uint32_t samples[1024]; jshort stereo[2048];
    size_t count=audioQueuePopChunk(audio,samples,std::min<size_t>(1024,env->GetArrayLength(out)/2));
    for(size_t i=0;i<count;i++) { stereo[i*2]=static_cast<jshort>(samples[i]&0xffff); stereo[i*2+1]=static_cast<jshort>(samples[i]>>16); }
    if(count) env->SetShortArrayRegion(out,0,count*2,stereo);
    return count*2;
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_palmosdell_Core_mountCard(JNIEnv* env,jclass,jstring file,jstring id) {
    if(!soc || soc->SdInserted() || !loadCard(path(env,file),path(env,id))) return JNI_FALSE;
    soc->SdInsert(); return JNI_TRUE;
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_palmosdell_Core_cardMounted(JNIEnv*,jclass) { return soc && soc->SdInserted(); }
extern "C" JNIEXPORT void JNICALL Java_com_palmosdell_Core_releaseInputs(JNIEnv*,jclass) {
    if(soc)soc->ReleaseInputs();
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_palmosdell_Core_backupCard(JNIEnv* env,jclass,jstring file) {
    if(!sdCardInitialized())return JNI_FALSE;
    auto data=sdCardData();
    return writeAtomic(path(env,file),data.data,data.size); // keep dirty for later sync
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_palmosdell_Core_snapshotCard(JNIEnv* env,jclass,jstring file) {
    if(!sdCardInitialized()) return JNI_FALSE;
    auto data=sdCardData(); if(!writeAtomic(path(env,file),data.data,data.size)) return JNI_FALSE;
    sdCardSetDirty(false); return JNI_TRUE;
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_palmosdell_Core_saveCard(JNIEnv* env,jclass,jstring file) {
    if(!sdCardInitialized() || !sdCardIsDirty()) return JNI_TRUE;
    auto data=sdCardData(); if(!writeAtomic(path(env,file),data.data,data.size)) return JNI_FALSE;
    sdCardSetDirty(false); return JNI_TRUE;
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_palmosdell_Core_ejectCard(JNIEnv* env,jclass,jstring file) {
    if(!soc || !sdCardInitialized()) return JNI_TRUE;
    if(sdCardIsDirty()) { auto data=sdCardData(); if(!writeAtomic(path(env,file),data.data,data.size)) return JNI_FALSE; }
    soc->SdEject(); sdCardReset(); return JNI_TRUE;
}
extern "C" JNIEXPORT void JNICALL Java_com_palmosdell_Core_battery(JNIEnv*,jclass,jint percent,jint millivolts,jboolean plugged) {
    battery.percent=percent>=0 && percent<=100?percent:-1;
    battery.millivolts=millivolts; battery.plugged=plugged;
    if(soc)soc->ApplyBattery();
}
extern "C" JNIEXPORT void JNICALL Java_com_palmosdell_Core_performance(JNIEnv*,jclass,jboolean fast) {
    applyPerformance(fast?palmPerformance::fast:palmPerformance::balanced);
}
extern "C" JNIEXPORT void JNICALL Java_com_palmosdell_Core_performanceMode(JNIEnv*,jclass,jint id) {
    applyPerformance(id);
}
extern "C" JNIEXPORT void JNICALL Java_com_palmosdell_Core_resetPerformanceSample(JNIEnv*,jclass) {
    performanceSample.reset();
}
extern "C" JNIEXPORT jlongArray JNICALL Java_com_palmosdell_Core_performanceDiagnostics(JNIEnv* env,jclass) {
    const auto profile=palmPerformance::profiles[performanceId];
    const int64_t rate=loop?performanceSample.rate(timestampUsec()):-1;
    jlong values[]={performanceId,profile.limit,profile.load,
        loop?static_cast<jlong>(loop->GetCurrentIps()):0,rate};
    auto result=env->NewLongArray(5);
    if(result) env->SetLongArrayRegion(result,0,5,values);
    return result;
}
extern "C" JNIEXPORT jint JNICALL Java_com_palmosdell_Core_stepInto(JNIEnv* env,jclass,jintArray out) {
    if(!soc) return -1;
    cycleGuest();
    if(!out || env->GetArrayLength(out)<W*H) return -1;
    uint32_t first=0,last=0; auto* frame=soc->GetPendingFrame(first,last);
    if(!frame || first>last || last>=H) return -1;
    size_t start=first*W,end=(last+1)*W;
    for(size_t i=start;i<end;i++) {
        uint32_t p=frame[i]; pixels[i]=static_cast<jint>(0xff000000u|((p&0xff)<<16)|(p&0xff00)|((p>>16)&0xff));
    }
    env->SetIntArrayRegion(out,start,end-start,pixels.data()+start);
    if(env->ExceptionCheck()) return -1;
    soc->ResetPendingFrame();
    return static_cast<jint>((first<<16)|last);
}
extern "C" JNIEXPORT jintArray JNICALL Java_com_palmosdell_Core_step(JNIEnv* env,jclass,jboolean render) {
    if(!soc) return nullptr;
    cycleGuest();
    if(!render) return nullptr;
    uint32_t first=0,last=0; auto* frame=soc->GetPendingFrame(first,last);
    if(!frame) return nullptr;
    if(first<=last && last<H) {
      for(size_t i=first*W;i<(last+1)*W;i++) { uint32_t p=frame[i]; pixels[i]=static_cast<jint>(0xff000000u|((p&0xff)<<16)|(p&0xff00)|((p>>16)&0xff)); }
    }
    soc->ResetPendingFrame();
    jintArray result=env->NewIntArray(pixels.size());
    if(result) env->SetIntArrayRegion(result,0,pixels.size(),pixels.data());
    return result;
}
extern "C" JNIEXPORT jintArray JNICALL Java_com_palmosdell_Core_tick(JNIEnv* env,jclass cls) { return Java_com_palmosdell_Core_step(env,cls,JNI_TRUE); }
extern "C" JNIEXPORT void JNICALL Java_com_palmosdell_Core_pen(JNIEnv*,jclass,jint x,jint y,jboolean down) {
    if(!soc) return;
    if(down) soc->PenDown(std::max(0,std::min(W-1,x)),std::max(0,std::min(H-1,y))); else soc->PenUp();
}
extern "C" JNIEXPORT void JNICALL Java_com_palmosdell_Core_key(JNIEnv*,jclass,jint key,jboolean down) {
    if(soc && key>=1 && key<=10) { if(down) soc->KeyDown(static_cast<KeyId>(key)); else soc->KeyUp(static_cast<KeyId>(key)); }
}
extern "C" JNIEXPORT void JNICALL Java_com_palmosdell_Core_tapKey(JNIEnv*,jclass,jint key) {
    if(soc && (key==5 || key==6)) {
        // Upstream drains one key event per 30Hz guest event tick. Queue
        // both halves together: Android wall-time delays cannot extend a tap.
        soc->KeyDown(static_cast<KeyId>(key));soc->KeyUp(static_cast<KeyId>(key));
    }
}
static jboolean resetGuest(bool warm) {
    if(!soc)return JNI_FALSE;
    soc->ReleaseInputs();
    netLibReset();
    performanceSample.reset();
    // Match upstream UARM "no extensions": jam Up before reset so the
    // boot-time key sample sees it for two seconds of guest time.
    if(warm)soc->JamKey(keyIdUp,2000);
    soc->Reset(); // hardware reset; RAM and persistent databases are retained
    romAudioHalt.store(false);
    // Reanchor the host scheduler after a reset, keeping the selected mode.
    // The power-on state restores the guest scheduler independently.
    loop=std::make_unique<MainLoop>(soc);
    applyPerformance(performanceId);
    lastTickUsec=lastEventUsec=0;
    lastObservedTrap=0;
    lastResetUsec=timestampUsec();++resetCount;
    soc->ApplyBattery();
    audioQueueClear(audio);
    soc->SetFramebufferDirty();
    return JNI_TRUE;
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_palmosdell_Core_softReset(JNIEnv*,jclass) {return resetGuest(false);}
extern "C" JNIEXPORT jboolean JNICALL Java_com_palmosdell_Core_warmReset(JNIEnv*,jclass) {return resetGuest(true);}
extern "C" JNIEXPORT jint JNICALL Java_com_palmosdell_Core_install(JNIEnv* env,jclass,jstring file) {
    if(!soc || !systemStateIsUiInitialized(soc->GetSystemState())) return -7;
    std::vector<uint8_t> data; if(!read(path(env,file),data,16u<<20)) return -2;
    return dbInstallerInstall(soc->GetSyscallDispatch(),data.size(),data.data());
}
extern "C" JNIEXPORT jboolean JNICALL Java_com_palmosdell_Core_save(JNIEnv* env,jclass,jstring file) {
    if(!soc || !soc->Save()) return JNI_FALSE;
    auto mem=soc->GetMemoryData(); auto state=soc->GetSavestate();
    SessionFile5 session;
    session.SetDeviceType(static_cast<int>(DeviceType5::deviceTypePV)).SetDisplayMode(static_cast<int>(MODE)).SetRamSize(RAM)
        .SetNor(rom.size(),rom.data()).SetMemory(mem.size,mem.data).SetSavestate(state.size,state.data);
    if(!session.Serialize()) return JNI_FALSE;
    return checkpoint(path(env,file),session.GetSerializedSession(),session.GetSerializedSessionSize());
}
#ifndef __ANDROID__
bool testHeapAllocation(SyscallDispatch*,uint32_t,uint32_t);
extern "C" JNIEXPORT jboolean JNICALL Java_com_palmosdell_MemoryProfileCheck_allocate(JNIEnv*,jclass,jint bytes,jint block) {
    return soc && expandedHeap && systemStateIsUiInitialized(soc->GetSystemState()) &&
        bytes>0 && block>=8 && bytes%block==0 &&
        testHeapAllocation(soc->GetSyscallDispatch(),bytes,block);
}
// Host regression test only: inspect a synthetic guest's result words.
extern "C" JNIEXPORT void JNICALL Java_com_palmosdell_HardwareCheck_writeByte(JNIEnv*,jclass,jint address,jint value) {
    uint8_t v=static_cast<uint8_t>(value);if(soc)guestByte(soc->GetCpu(),static_cast<uint32_t>(address),v,true);
}
extern "C" JNIEXPORT jint JNICALL Java_com_palmosdell_HardwareCheck_readWord(JNIEnv*,jclass,jint address) {
    uint32_t value=0;
    if(!soc || !cpuMemOpExternal(soc->GetCpu(),&value,static_cast<uint32_t>(address),4,false)) return -1;
    return static_cast<jint>(value);
}
#endif
#ifndef __ANDROID__
// Destructive, host-only driver regression probe: use a disposable guest,
// call the real ROM's Thumb HAL routine, and read its returned byte fields.
// Never run this in a user's live session or save the modified guest.
extern "C" JNIEXPORT jint JNICALL Java_com_palmosdell_RealRomBatteryCheck_readDriver(JNIEnv*,jclass) {
    if(!soc||!battery.supported)return -1;
    auto* cpu=soc->GetCpu();
    constexpr uint32_t sp=0x20003000, out=sp+0x40, ret=0x10019480;
    uint32_t args[]={0,out,out+1,out+2};
    for(unsigned i=0;i<4;++i) {
        uint32_t arg=args[i];
        if(!cpuMemOpExternal(cpu,&arg,sp+i*4,4,true))return -2;
        cpuSetReg(cpu,i,0);
    }
    cpuSetModePace(cpu,false);
    cpuSetReg(cpu,ARM_REG_NUM_CPSR,ARM_SR_MODE_SVC|ARM_SR_T|ARM_SR_I|ARM_SR_F);
    cpuSetReg(cpu,13,sp);
    cpuSetReg(cpu,14,ret|1);
    cpuSetReg(cpu,15,0x100193ed);
    for(int i=0;i<100;++i) {
        cpuCyclePure(cpu);
        if(cpuGetRegisters(cpu)[15]==ret) {
            uint8_t plugged=0,state=0,percent=0;
            if(!guestByte(cpu,out,plugged,false)||!guestByte(cpu,out+1,state,false)||
               !guestByte(cpu,out+2,percent,false))return -3;
            return (percent<<16)|(state<<8)|plugged;
        }
    }
    return -4;
}
#endif
