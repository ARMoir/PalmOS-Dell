package com.palmosdell;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.nio.charset.StandardCharsets;

/** Verify FAT16 files independently of FatFs, including data and collision behavior. */
public final class CardImportCheck {
    static final long ROOT=(VirtualCard.START+1+2*VirtualCard.FAT_SECTORS)*512L;
    static final long DATA=ROOT+512*32;
    static long cluster(int c){return DATA+(c-2)*2048L;}
    static int word(byte[] b,int offset){return (b[offset]&255)|((b[offset+1]&255)<<8);}
    static byte[] entry(RandomAccessFile f,long offset,int entries,String key)throws Exception{
        for(int i=0;i<entries;i++){
            byte[] b=new byte[32];f.seek(offset+32L*i);f.readFully(b);
            if(new String(b,0,11,StandardCharsets.US_ASCII).equals(key))return b;
        }
        throw new AssertionError("Missing FAT entry "+key);
    }
    public static void main(String[] args)throws Exception{
        Path path=Files.createTempDirectory("palm-fat-test");
        File image=path.resolve("card.img").toFile(), src=path.resolve("test.prc").toFile();
        try{
            VirtualCard.create(image);
            byte[] data=new byte[6000];for(int i=0;i<data.length;i++)data[i]=(byte)(i*13+i/256);
            Files.write(src.toPath(),data);
            if(Core.copyToCard(image.getPath(),src.getPath(),"PROBE.PRC")!=0)throw new AssertionError("FAT import");
            if(Core.copyToCard(image.getPath(),src.getPath(),"Another Test.pdb")!=0)throw new AssertionError("Long name import");
            if(Core.copyToCard(image.getPath(),src.getPath(),"PROBE.PRC")!=8)throw new AssertionError("Collision");
            if(Core.copyToCard(image.getPath(),src.getPath(),"../evil.prc")!=6)throw new AssertionError("Traversal");
            try(RandomAccessFile f=new RandomAccessFile(image,"r")){
                int palm=word(entry(f,ROOT,512,"PALM       "),26);
                int launcher=word(entry(f,cluster(palm),64,"LAUNCHER   "),26);
                byte[] e=entry(f,cluster(launcher),64,"PROBE   PRC");
                if(word(e,28)!=data.length)throw new AssertionError("File length");
                int c=word(e,26),at=0;
                byte[] actual=new byte[data.length];
                while(at<actual.length){
                    if(c<2||c>=0xfff8)throw new AssertionError("Broken cluster chain");
                    int n=Math.min(2048,actual.length-at);
                    f.seek(cluster(c));f.readFully(actual,at,n);at+=n;
                    f.seek((VirtualCard.START+1)*512L+c*2L);
                    c=f.readUnsignedByte()|(f.readUnsignedByte()<<8);
                }
                if(!Arrays.equals(data,actual))throw new AssertionError("File bytes changed");
            }
            if(!InstallResult.retry(-7,1)||InstallResult.retry(-7,4)||InstallResult.retry(-4,1)||InstallResult.retry(0,1))
                throw new AssertionError("Retry policy");
            System.out.println("FAT16 card import, long filename, collision, traversal, data integrity and bounded install-retry policy passed");
        }finally{src.delete();image.delete();Files.deleteIfExists(path);}
    }
}
