package com.palmosdell;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.UUID;

/** 64 MiB FAT16 image, with MBR and one partition. No Android filesystem is exposed. */
final class VirtualCard {
    static final long MAX_BYTES=128L*1024*1024;
    static final int SECTORS=131072, START=2048, PART=SECTORS-START, FAT_SECTORS=128;
    private static void word(byte[] b,int off,int value) { b[off]=(byte)value; b[off+1]=(byte)(value>>8); }
    private static void dword(byte[] b,int off,int value) { word(b,off,value); word(b,off+2,value>>16); }
    private static void ascii(byte[] b,int off,String value) { for(int i=0;i<value.length();i++) b[off+i]=(byte)value.charAt(i); }
    static String newId() { return UUID.randomUUID().toString().replace("-",""); }
    static void create(File file) throws IOException {
        try(RandomAccessFile out=new RandomAccessFile(file,"rw")) {
            out.setLength(0); out.setLength(SECTORS*512L);
            byte[] mbr=new byte[512]; int e=446;
            mbr[e+1]=(byte)0xfe; mbr[e+2]=(byte)0xff; mbr[e+3]=(byte)0xff; mbr[e+4]=6;
            mbr[e+5]=(byte)0xfe; mbr[e+6]=(byte)0xff; mbr[e+7]=(byte)0xff;
            dword(mbr,e+8,START); dword(mbr,e+12,PART); word(mbr,510,0xaa55); out.write(mbr);
            byte[] boot=new byte[512]; boot[0]=(byte)0xeb; boot[1]=0x3c; boot[2]=(byte)0x90;
            ascii(boot,3,"MSDOS5.0"); word(boot,11,512); boot[13]=4; word(boot,14,1); boot[16]=2;
            word(boot,17,512); boot[21]=(byte)0xf8; word(boot,22,FAT_SECTORS); word(boot,24,63); word(boot,26,255);
            dword(boot,28,START); dword(boot,32,PART); boot[36]=(byte)0x80; boot[38]=0x29;
            dword(boot,39,(int)System.currentTimeMillis()); ascii(boot,43,"PALM CARD  "); ascii(boot,54,"FAT16   "); word(boot,510,0xaa55);
            out.seek(START*512L); out.write(boot);
            byte[] fat=new byte[512]; word(fat,0,0xfff8); word(fat,2,0xffff);
            out.seek((START+1)*512L); out.write(fat); out.seek((START+1+FAT_SECTORS)*512L); out.write(fat);
            byte[] root=new byte[512]; ascii(root,0,"PALM CARD  "); root[11]=8;
            out.seek((START+1+2*FAT_SECTORS)*512L); out.write(root);
        }
    }
}
