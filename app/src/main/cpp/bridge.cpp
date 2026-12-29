// SPDX-License-Identifier: GPL-3.0-or-later
#include <jni.h>
#include <algorithm>
#include <cstdio>
#include <cstring>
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
constexpr int W=480, H=720;
constexpr uint32_t RAM=32u<<20;
constexpr size_t MAX_ROM=16u<<20, MAX_SESSION=64u<<20;
constexpr DisplayMode MODE=DisplayMode::mode_480x720;
// Upstream SoC has no complete teardown; use exactly one guest per process.
SocPV* soc=nullptr;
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
}
extern "C" JNIEXPORT jint JNICALL Java_com_palmosdell_Core_start(JNIEnv* env,jclass,jstring romPath,jstring statePath) {
    if(soc) { soc->SetFramebufferDirty(); return 0; }
    if(!read(path(env,romPath),rom,MAX_ROM)) return -1;
    // Guard the upstream ROM parser against a truncated card header.
    if(rom.size()<0xac || rom.size()%4) { rom.clear(); return -2; }
    for(size_t off=0;off+12<=rom.size();off+=32768) {
        if(rom[off+8]==0xef && rom[off+9]==0xbe && rom[off+10]==0xed && rom[off+11]==0xfe && off+0xac>rom.size()) { rom.clear(); return -2; }
    }
    RomInfo5 info(rom.data(),rom.size());
    if(!info.IsValid() || info.GetDeviceType()!=DeviceType5::deviceTypePV) { rom.clear(); return -2; }
    soc=new SocPV(RAM,rom.data(),rom.size(),MODE,-1);
    soc->SetAudioQueue(audioQueueCreate(8192));
    soc->SetPcmOutputEnabled(false);
    int result=0;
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
    loop=std::make_unique<MainLoop>(soc); loop->SetMaxLoad(80); loop->SetCyclesPerSecondLimit(100000000);
    soc->SetFramebufferDirty(); return result;
}
extern "C" JNIEXPORT jintArray JNICALL Java_com_palmosdell_Core_tick(JNIEnv* env,jclass) {
    if(!soc) return nullptr;
    loop->Cycle(timestampUsec());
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
extern "C" JNIEXPORT void JNICALL Java_com_palmosdell_Core_pen(JNIEnv*,jclass,jint x,jint y,jboolean down) {
    if(!soc) return;
    if(down) soc->PenDown(std::max(0,std::min(W-1,x)),std::max(0,std::min(H-1,y))); else soc->PenUp();
}
extern "C" JNIEXPORT void JNICALL Java_com_palmosdell_Core_key(JNIEnv*,jclass,jint key,jboolean down) {
    if(soc && key>=1 && key<=10) { if(down) soc->KeyDown(static_cast<KeyId>(key)); else soc->KeyUp(static_cast<KeyId>(key)); }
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
    std::string dest=path(env,file), tmp=dest+".tmp";
    std::ofstream f(tmp,std::ios::binary|std::ios::trunc);
    f.write(static_cast<const char*>(session.GetSerializedSession()),session.GetSerializedSessionSize()); f.close();
    if(!f || std::rename(tmp.c_str(),dest.c_str())!=0) { std::remove(tmp.c_str()); return JNI_FALSE; }
    return JNI_TRUE;
}
