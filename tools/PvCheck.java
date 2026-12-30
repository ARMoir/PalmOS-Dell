package com.palmosdell;
import java.nio.*; import java.nio.file.*;
public class PvCheck {
 public static void main(String[] args) throws Exception {
   Path dir=Path.of(args[0]); Files.createDirectories(dir);
   int mb=args.length==2?Integer.parseInt(args[1]):32;
   Path rom=dir.resolve("test.rom"), state=dir.resolve("test-"+mb+".session");
   if(!Files.exists(rom)) {
     byte[] b=new byte[32768]; ByteBuffer buf=ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
     buf.putInt(0,0xeafffffe); // ARM infinite branch, original synthetic test code
     buf.putInt(8,0xfeedbeef); buf.putInt(0x84,0x50765076); Files.write(rom,b);
   }
   if(Core.startExpandedProfile(rom.toString(),state.toString(),"","",false,mb)!=-8 ||
      Core.supportsExpandedHeap())throw new AssertionError("Unknown ROM accepted");
   int rc=Core.startMemoryProfile(rom.toString(),state.toString(),"","",false,mb); if(rc!=0) throw new AssertionError("start="+rc);
   if(Core.memoryDiagnostics()[0]!=(long)mb*1048576 ||
      Core.startMemoryProfile(rom.toString(),state.toString(),"","",false,mb==32?64:32)!=-3 ||
      Core.startMemoryProfile(rom.toString(),state.toString(),"","",false,256)!=-6)
       throw new AssertionError("RAM profile validation");
   for(int i=0;i<4;i++) { Thread.sleep(17); Core.tick(); }
   if(!Core.save(state.toString())) throw new AssertionError("save failed");
   System.out.println("Synthetic ARM guest ("+mb+" MB) ran and saved: "+Files.size(state));
 }
}
