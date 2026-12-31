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
   long[] limits={50000000,100000000,180000000,300000000,4294967295L};
   long[] loads={65,93,97,97,97};
   for(int i=0;i<limits.length;i++) {
     Core.performanceMode(i);
     long[] d=Core.performanceDiagnostics();
     if(d[0]!=i || d[1]!=limits[i] || d[2]!=loads[i] || d[4]!=-1)
       throw new AssertionError("Performance profile "+i);
   }
   Core.performanceMode(0);
   long deadline=System.nanoTime()+800_000_000L;
   do { Thread.sleep(17); Core.stepInto(null); } while(System.nanoTime()<deadline);
   long[] sample=Core.performanceDiagnostics();
   if(sample[3]<=0||sample[3]>limits[0]||sample[4]<=0)throw new AssertionError("Performance sample");
   Core.resetPerformanceSample();
   if(Core.performanceDiagnostics()[4]!=-1)throw new AssertionError("Sample reset");
   Core.performance(false);
   short[] pcm=new short[2048];
   Core.audioEnabled(false);
   for(int i=0;i<8;i++){Thread.sleep(17);Core.stepInto(null);}
   if(Core.takeAudio(pcm)!=0)throw new AssertionError("Muted audio leaked");
   Core.audioEnabled(true);
   for(int i=0;i<8;i++){Thread.sleep(17);Core.stepInto(null);}
   if(Core.takeAudio(pcm)<=0)throw new AssertionError("Audio did not resume");
   Core.audioEnabled(false);
   for(int i=0;i<4;i++) { Thread.sleep(17); Core.tick(); }
   long[] before=Core.guestDiagnostics();
   if(before[0]<=0||before[1]<0||before[3]<0)throw new AssertionError("Guest execution diagnostics");
   if(!Core.softReset())throw new AssertionError("Guest reset");
   long[] reset=Core.guestDiagnostics();
   if(reset[9]!=before[9]+1||reset[1]!=-1||reset[10]<0)throw new AssertionError("Guest reset diagnostics");
   for(int i=0;i<4;i++){Thread.sleep(17);Core.stepInto(null);}
   if(Core.guestDiagnostics()[0]<=before[0])throw new AssertionError("Guest reset execution");
   if(!Core.save(state.toString())) throw new AssertionError("save failed");
   System.out.println("Synthetic ARM guest ("+mb+" MB) ran and saved: "+Files.size(state));
 }
}
