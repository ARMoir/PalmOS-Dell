package com.palmosdell;
import java.nio.*; import java.nio.file.*;
public class PvCheck {
 public static void main(String[] args) throws Exception {
   Path dir=Path.of(args[0]); Files.createDirectories(dir);
   Path rom=dir.resolve("test.rom"), state=dir.resolve("test.session");
   if(!Files.exists(rom)) {
     byte[] b=new byte[32768]; ByteBuffer buf=ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
     buf.putInt(0,0xeafffffe); // ARM infinite branch, original synthetic test code
     buf.putInt(8,0xfeedbeef); buf.putInt(0x84,0x50765076); Files.write(rom,b);
   }
   int rc=Core.start(rom.toString(),state.toString()); if(rc!=0) throw new AssertionError("start="+rc);
   for(int i=0;i<4;i++) { Thread.sleep(17); Core.tick(); }
   if(!Core.save(state.toString())) throw new AssertionError("save failed");
   System.out.println("Synthetic ARM guest ran and saved: "+Files.size(state));
 }
}
