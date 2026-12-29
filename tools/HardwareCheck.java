package com.palmosdell;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.File;
import java.io.RandomAccessFile;
import java.util.Arrays;

public class HardwareCheck {
    private static native int readWord(int addr);
    private static native void writeByte(int addr,int value);
    private static native int paceBattery(int sp,boolean modern);
    public static void main(String[] args) throws Exception {
        boolean compact=args.length>1 && args[1].equals("compact");
        int width=compact?320:480,height=compact?480:720;
        Path dir=Path.of(args[0]), rom=dir.resolve(compact?"hardware-compact.rom":"hardware-test.rom");
        Path session=dir.resolve(compact?"hardware-compact.session":"hardware-test.session");
        ByteBuffer b=ByteBuffer.allocate(32768).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(0,0xea00003e); b.putInt(8,0xfeedbeef); b.putInt(0x84,0x50765076);
        // Original synthetic ARM fixture: fake a SysBatteryInfo dispatch with
        // output byte pointers on stack, record result, configure RGB565 PV
        // display, write red pixel, then loop. No Palm software is included.
        int[] code={0xe59f9070,0xe59f5070,0xe5095008,0xe28f605c,0xe58567d8,0xe59fd064,0xe59f5064,0xe58d5004,0xe2855001,0xe58d5008,0xe3a00000,0xe3a01000,0xe3a02000,0xe3a03000,0xe28fe004,0xe519c008,0xe59cf7d8,0xe58d0024,0xe59f6038,0xe59f5038,0xe5865000,0xe3a07d0f,0xe5867004,0xe3a07004,0xe5867008,0xe3a07b3e,0xe1c570b0,0xeafffffe,0xe3a00000,0xe12fff1e,0x20001008,0x20002000,0x20003000,0x20003020,0x30000200,0x20010000};
        b.position(0x100); for(int ins:code)b.putInt(ins);
        if(compact)b.putInt(0x154,0xe3a07d0a); // MOV r7,#640, compact RGB565 stride
        Files.write(rom,b.array());
        if(Core.inspectRom(rom.toString())!=0)throw new AssertionError("valid PV ROM rejected");
        Path other=dir.resolve("other.bin");
        ByteBuffer stock=ByteBuffer.wrap(b.array().clone()).order(ByteOrder.LITTLE_ENDIAN);
        stock.putInt(0x80,0x50616c6d);stock.putInt(0x84,0x68737072);Files.write(other,stock.array());
        if(Core.inspectRom(other.toString())!=-4)throw new AssertionError("stock ROM not distinguished");
        stock.order(ByteOrder.BIG_ENDIAN).putInt(8,0xfeedbeef);Files.write(other,stock.array());
        if(Core.inspectRom(other.toString())!=-5)throw new AssertionError("68K ROM not distinguished");
        Files.write(other,new byte[12]);
        if(Core.inspectRom(other.toString())!=-2)throw new AssertionError("truncated ROM accepted");
        boolean restored=session.toFile().isFile();
        Core.battery(57,3900,true);
        if(Core.startProfile(rom.toString(),session.toString(),"","",compact)!=0)throw new AssertionError("start");
        if(Core.startProfile(rom.toString(),session.toString(),"","",!compact)!=-3)throw new AssertionError("live resolution change accepted");
        Core.performance(true);
        int[] pixels=new int[width*height]; boolean frame=false;
        for(int i=0;i<12;i++){
            Thread.sleep(17);
            int rows=Core.stepInto(pixels);
            if(rows>=0) {
                int first=rows>>>16,last=rows&0xffff;
                if(first>last||last>=height)throw new AssertionError("dirty rows");
                frame=true;
            }
        }
        int fields=readWord(0x20003020),voltage=readWord(0x20003024);
        if((fields&0xffff)!=(57<<8|1)||voltage!=398)throw new AssertionError("battery patch fields="+Integer.toHexString(fields)+" voltage="+voltage);
        int sp=0x20004000, out=0x20004040;
        for(int i=0;i<26;i++)writeByte(sp+i,0);
        // 68K uses big-endian pointers at SP+18 and SP+22.
        for(int i=0;i<4;i++){writeByte(sp+18+i,out>>>(24-8*i));writeByte(sp+22+i,(out+1)>>>(24-8*i));}
        Core.battery(23,3750,false);
        if(paceBattery(sp,true)!=381||(readWord(out)&0xffff)!=(23<<8))throw new AssertionError("PACE read");
        writeByte(sp,1);
        if(paceBattery(sp,true)!=-1)throw new AssertionError("PACE write intercepted");
        writeByte(sp,0);writeByte(sp+2,1);
        if(paceBattery(sp,true)!=-1)throw new AssertionError("PACE threshold request intercepted");
        writeByte(sp+2,0);
        Core.battery(100,4200,true);
        if(paceBattery(sp,false)!=420||(readWord(out)&0xff)!=1)throw new AssertionError("PACE V20 read");
        Core.battery(-1,0,false);
        if(paceBattery(sp,true)!=-1)throw new AssertionError("unknown battery overwritten");
        int[] diag=Core.batteryDiagnostics();if((!restored&&diag[0]<1)||diag[2]<(restored?2:3))throw new AssertionError("battery diagnostics");
        if(!frame||pixels[0]!=0xffff0000)throw new AssertionError("framebuffer red pixel: "+Integer.toHexString(pixels[0]));
        Core.refresh();Core.stepInto(null);
        if(Core.stepInto(pixels)<0)throw new AssertionError("dirty frame lost while UI busy");
        Core.performance(false);
        Core.tapKey(5);
        int transitions=0;boolean wasDown=false;
        for(int i=0;i<30;i++){
            Thread.sleep(9);Core.stepInto(null);
            boolean down=(readWord(0x30000500)&2)!=0;
            if(down!=wasDown)transitions++;
            wasDown=down;
        }
        if(transitions!=2||wasDown)throw new AssertionError("tap did not produce exactly one press and release, transitions="+transitions);
        if(!Core.save(session.toString()))throw new AssertionError("profile session save failed");
        File old=dir.resolve("card.img").toFile(), moved=dir.resolve("moved.img").toFile();
        CardStorage.copyImage(old,moved);
        if(old.length()!=moved.length())throw new AssertionError("copy length");
        try(RandomAccessFile a=new RandomAccessFile(old,"r");RandomAccessFile c=new RandomAccessFile(moved,"r")) {
            byte[] x=new byte[65536],y=new byte[65536];int n;
            while((n=a.read(x))!=-1){c.readFully(y,0,n);if(!Arrays.equals(x,y))throw new AssertionError("copy differs");}
        }
        File bad=dir.resolve("invalid.img").toFile();Files.write(bad.toPath(),new byte[3]);
        try {CardStorage.copyImage(bad,moved);throw new AssertionError("bad image accepted");}catch(java.io.IOException expected){}
        if(moved.length()!=old.length())throw new AssertionError("failed copy changed destination");
        System.out.println(width+"x"+height+" ARM battery syscall, dirty-row rendering, single key tap, save and SD copy passed");
    }
}
