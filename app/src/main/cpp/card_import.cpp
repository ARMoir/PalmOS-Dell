// SPDX-License-Identifier: GPL-3.0-or-later
// FatFs operates only on a disposable, ejected image, never on live guest media.
#include <jni.h>
#include <cstdio>
#include <cstring>
#include <string>
#include <unistd.h>
#include "fatfs/ff.h"
#include "fatfs/diskio.h"

namespace {
FILE* disk=nullptr;
long sectors=0;
std::string str(JNIEnv* env,jstring s) {
    const char* p=env->GetStringUTFChars(s,nullptr);
    if(!p)return {};
    std::string r(p);env->ReleaseStringUTFChars(s,p);return r;
}
bool seek(BYTE drive,LBA_t sector,UINT count) {
    return disk && drive==0 && count && sector<static_cast<unsigned long>(sectors) &&
        count<=static_cast<unsigned long>(sectors)-sector && fseek(disk,static_cast<long>(sector)*512,SEEK_SET)==0;
}
}
extern "C" DSTATUS disk_initialize(BYTE drive) {return disk&&drive==0?0:STA_NOINIT;}
extern "C" DSTATUS disk_status(BYTE drive) {return disk_initialize(drive);}
extern "C" DRESULT disk_read(BYTE drive,BYTE* buf,LBA_t sector,UINT count) {
    return seek(drive,sector,count)&&fread(buf,512,count,disk)==count?RES_OK:RES_ERROR;
}
extern "C" DRESULT disk_write(BYTE drive,const BYTE* buf,LBA_t sector,UINT count) {
    return seek(drive,sector,count)&&fwrite(buf,512,count,disk)==count?RES_OK:RES_ERROR;
}
extern "C" DRESULT disk_ioctl(BYTE drive,BYTE cmd,void* out) {
    if(disk_status(drive))return RES_NOTRDY;
    switch(cmd) {
        case CTRL_SYNC:return fflush(disk)==0 && fsync(fileno(disk))==0?RES_OK:RES_ERROR;
        case GET_SECTOR_COUNT:*static_cast<LBA_t*>(out)=sectors;return RES_OK;
        case GET_SECTOR_SIZE:*static_cast<WORD*>(out)=512;return RES_OK;
        case GET_BLOCK_SIZE:*static_cast<DWORD*>(out)=1;return RES_OK;
        default:return RES_PARERR;
    }
}
extern "C" JNIEXPORT jint JNICALL Java_com_palmosdell_Core_copyToCard(JNIEnv* env,jclass,jstring image,jstring source,jstring name) {
    const auto filename=str(env,name);
    // Use portable ASCII filenames; no traversal, FAT special characters or subpaths.
    if(filename.empty()||filename.size()>120||filename.front()=='.'||filename.back()=='.'||filename.back()==' ')return FR_INVALID_NAME;
    for(unsigned char c:filename)if(c<32||c>=127||strchr("\\/:*?\"<>|",c))return FR_INVALID_NAME;
    disk=fopen(str(env,image).c_str(),"r+b");
    if(!disk)return FR_DISK_ERR;
    FRESULT result=FR_DISK_ERR;
    FATFS fs{};
    if(fseek(disk,0,SEEK_END)==0) {
        long size=ftell(disk);
        if(size>0&&size<=128L*1024*1024&&size%512==0) {
            sectors=size/512;
            result=f_mount(&fs,"0:",1);
            if(result==FR_OK) {
                for(const char* dir:{"0:/PALM","0:/PALM/Launcher"}) {
                    result=f_mkdir(dir);
                    if(result==FR_EXIST)result=FR_OK;
                    if(result!=FR_OK)break;
                }
            }
            if(result==FR_OK) {
                FILE* in=fopen(str(env,source).c_str(),"rb");
                if(!in)result=FR_DISK_ERR;
                else {
                    FIL dest{};
                    result=f_open(&dest,("0:/PALM/Launcher/"+filename).c_str(),FA_WRITE|FA_CREATE_NEW);
                    if(result==FR_OK) {
                        BYTE buf[8192];size_t n;
                        while((n=fread(buf,1,sizeof(buf),in))>0) {
                            UINT written=0;
                            result=f_write(&dest,buf,n,&written);
                            if(result!=FR_OK||written!=n){if(result==FR_OK)result=FR_DENIED;break;}
                        }
                        if(ferror(in)&&result==FR_OK)result=FR_DISK_ERR;
                        FRESULT close=f_close(&dest);
                        if(result==FR_OK)result=close;
                    }
                    fclose(in);
                }
            }
        }
    }
    f_mount(nullptr,"0:",0);
    if(fflush(disk)!=0 || fsync(fileno(disk))!=0)result=FR_DISK_ERR;
    if(fclose(disk)!=0)result=FR_DISK_ERR;
    disk=nullptr;sectors=0;
    return result;
}
