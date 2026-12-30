package com.palmosdell;

import java.io.RandomAccessFile;
import java.io.File;
import java.nio.file.Path;
public class CardCheck {
    public static void main(String[] args) throws Exception {
        Path dir=Path.of(args[0]); File card=dir.resolve("card.img").toFile();
        if(!card.exists())VirtualCard.create(card);
        try(RandomAccessFile f=new RandomAccessFile(card,"r")) {
            if(f.length()!=64L*1024*1024)throw new AssertionError("bad image size");
            f.seek(510); if(f.readUnsignedByte()!=0x55||f.readUnsignedByte()!=0xaa)throw new AssertionError("MBR signature");
            f.seek(446+4);if(f.readUnsignedByte()!=6)throw new AssertionError("partition type");
            f.seek(2048L*512+510);if(f.readUnsignedByte()!=0x55||f.readUnsignedByte()!=0xaa)throw new AssertionError("FAT boot signature");
            f.seek(2049L*512);if(f.readUnsignedByte()!=0xf8||f.readUnsignedByte()!=0xff)throw new AssertionError("FAT reserved sectors");
        }
        int rc=Core.startWithCard(dir.resolve("test.rom").toString(),dir.resolve("card.session").toString(),card.getAbsolutePath(),"synthetic-card");
        if(rc!=0||!Core.cardMounted())throw new AssertionError("mount/restore: "+rc);
        Core.audioEnabled(true); for(int i=0;i<4;i++){Thread.sleep(17);Core.step(i%2==0);}
        short[] pcm=new short[2048];int n=Core.takeAudio(pcm);if(n<0||n>pcm.length||n%2!=0)throw new AssertionError("bad PCM count");
        Core.audioEnabled(false);
        if(!Core.saveCard(card.getAbsolutePath())||!Core.save(dir.resolve("card.session").toString()))throw new AssertionError("save");
        File rescue=dir.resolve("rescue.img").toFile();
        if(!Core.snapshotCard(rescue.getAbsolutePath())||rescue.length()!=card.length())throw new AssertionError("rescue snapshot");
        if(!Core.ejectCard(card.getAbsolutePath())||Core.cardMounted())throw new AssertionError("eject");
        if(!Core.mountCard(card.getAbsolutePath(),"synthetic-card")||!Core.cardMounted())throw new AssertionError("remount");
        if(!Core.softReset()||!Core.cardMounted())throw new AssertionError("Soft reset lost SD card");
        System.out.println("FAT16 image, mount, save/restore, rescue, eject/remount and PCM queue contract passed");
    }
}
