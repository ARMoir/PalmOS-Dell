// SPDX-License-Identifier: GPL-3.0-or-later
#include <jni.h>
#include <algorithm>
#include <cstdio>
#include <cstring>
#include <cstdlib>
#include "sdcard.h"
#include "patch_dispatch.h"
#include "CPU.h"
#include <fstream>
#include <memory>
#include <string>
#include <vector>
#include "MainLoop.h"
#include "cputil.h"
#include "soc_pv.h"
#include "rom_info5.h"
#include "audio_queue.h"
#include "db_installer.h"
#include "system_state.h"
#include "session/session_file5.h"

namespace {
int W=480, H=720;
constexpr uint32_t RAM=32u<<20;
constexpr size_t MAX_ROM=16u<<20, MAX_SESSION=64u<<20;
DisplayMode MODE=DisplayMode::mode_480x720;
// Upstream SoC has no complete teardown; use exactly one guest per process.
// Only documented SysBatteryInfo read calls are patched; leave guest writes and
// private HAL layouts alone. ARM arguments 5-7 are spilled to the caller stack.
struct HostBattery {
    int percent=-1, millivolts=0;
    bool plugged=false;
} battery;
void batteryTail(void* ctx,uint32_t syscall,const uint32_t* args,uint32_t* regs) {
    if(args[0] || battery.percent<0) return;
    auto* cpu=static_cast<ArmCpu*>(ctx);
    uint32_t pluggedP=0, percentP=0;
    if(cpuMemOpExternal(cpu,&pluggedP,args[13]+4,4,false) && pluggedP) {
        uint8_t plugged=battery.plugged?1:0;
        cpuMemOpExternal(cpu,&plugged,pluggedP,1,true);
    }
    if(syscall==0x87d8 && cpuMemOpExternal(cpu,&percentP,args[13]+8,4,false) && percentP) {
        uint8_t percent=static_cast<uint8_t>(battery.percent);
        cpuMemOpExternal(cpu,&percent,percentP,1,true);
    }
    if(battery.millivolts>=3000 && battery.millivolts<=4500)
        regs[0]=static_cast<uint32_t>(battery.millivolts/10);
}
class DellPV final : public SocPV {
public:
    using SocPV::SocPV;
    void InstallHostPatches() {
        patchDispatchAddPatch(patchDispatch,0x87d8,nullptr,batteryTail,GetCpu());
        patchDispatchAddPatch(patchDispatch,0x87dc,nullptr,batteryTail,GetCpu());
    }
};
DellPV* soc=nullptr;
AudioQueue* audio=nullptr;
constexpr size_t MAX_CARD=128u<<20;
std::unique_ptr<MainLoop> loop;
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
int startGuest(JNIEnv* env,jstring romPath,jstring statePath,const std::string& cardFile,const std::string& cardId,DisplayMode mode=DisplayMode::mode_480x720) {
    if(soc) { if(MODE!=mode)return -3; soc->SetFramebufferDirty(); return 0; }
    if(!read(path(env,romPath),rom,MAX_ROM)) return -1;
    // Guard the upstream ROM parser against a truncated card header.
    if(rom.size()<0xac || rom.size()%4) { rom.clear(); return -2; }
    for(size_t off=0;off+12<=rom.size();off+=32768) {
        if(rom[off+8]==0xef && rom[off+9]==0xbe && rom[off+10]==0xed && rom[off+11]==0xfe && off+0xac>rom.size()) { rom.clear(); return -2; }
    }
    RomInfo5 info(rom.data(),rom.size());
    if(!info.IsValid() || info.GetDeviceType()!=DeviceType5::deviceTypePV) { rom.clear(); return -2; }
    MODE=mode;
    auto display=deviceConfigurationDisplayConfigForMode(MODE);
    W=display.width;H=display.height;
    pixels.assign(W*H,static_cast<jint>(0xff000000));
    soc=new DellPV(RAM,rom.data(),rom.size(),MODE,-1);
    soc->InstallHostPatches();
    audio=audioQueueCreate(8192);
    soc->SetAudioQueue(audio);
    soc->SetPcmOutputEnabled(false);
    int result=0;
    if(!cardFile.empty() && !loadCard(cardFile,cardId)) result=2;
    std::vector<uint8_t> saved;
    if(read(path(env,statePath),saved,MAX_SESSION)) {
        SessionFile5 s;
        if(SessionFile5::IsSessionFile(saved.size(),saved.data()) && s.Deserialize(saved.size(),saved.data()) && s.GetDeviceType()==static_cast<int>(DeviceType5::deviceTypePV) &&
           s.GetDisplayMode()==static_cast<int>(MODE) && s.GetRamSize()==RAM && s.GetNorSize()==rom.size() &&
           !memcmp(s.GetNor(),rom.data(),rom.size()) && s.GetMemorySize()==soc->GetMemoryData().size) {
            memcpy(soc->GetMemoryData().data,s.GetMemory(),s.GetMemorySize());
            if(!soc->Load(s.GetSavestateSize(),const_cast<void*>(s.GetSavestate()))) { soc->Reset(); result=1; }
        } else result=1;
    }
    if(soc->SdInserted()) {
        if(!soc->SdRemount()) { result=2; if(sdCardInitialized()) soc->SdInsert(); }
    } else if(sdCardInitialized()) soc->SdInsert();
    loop=std::make_unique<MainLoop>(soc); loop->SetMaxLoad(93); loop->SetCyclesPerSecondLimit(100000000);
    soc->SetFramebufferDirty(); return result;
}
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
extern "C" JNIEXPORT void JNICALL Java_com_palmosdell_Core_refresh(JNIEnv*,jclass) { if(soc) soc->SetFramebufferDirty(); }
extern "C" JNIEXPORT void JNICALL Java_com_palmosdell_Core_audioEnabled(JNIEnv*,jclass,jboolean enabled) {
    if(!soc) return;
    soc->SetPcmOutputEnabled(enabled); if(!enabled) audioQueueClear(audio);
}
extern "C" JNIEXPORT jint JNICALL Java_com_palmosdell_Core_takeAudio(JNIEnv* env,jclass,jshortArray out) {
    if(!audio || !out) return 0;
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
}
extern "C" JNIEXPORT void JNICALL Java_com_palmosdell_Core_performance(JNIEnv*,jclass,jboolean fast) {
    if(!loop) return;
    loop->SetMaxLoad(fast?97:93);
    loop->SetCyclesPerSecondLimit(fast?180000000:100000000);
}
extern "C" JNIEXPORT jint JNICALL Java_com_palmosdell_Core_stepInto(JNIEnv* env,jclass,jintArray out) {
    if(!soc) return -1;
    loop->Cycle(timestampUsec());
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
    loop->Cycle(timestampUsec());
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
    return writeAtomic(path(env,file),session.GetSerializedSession(),session.GetSerializedSessionSize());
}
#ifndef __ANDROID__
// Host regression test only: inspect a synthetic guest's result words.
extern "C" JNIEXPORT jint JNICALL Java_com_palmosdell_HardwareCheck_readWord(JNIEnv*,jclass,jint address) {
    uint32_t value=0;
    if(!soc || !cpuMemOpExternal(soc->GetCpu(),&value,static_cast<uint32_t>(address),4,false)) return -1;
    return static_cast<jint>(value);
}
#endif
