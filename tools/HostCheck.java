package com.palmosdell;
import java.nio.file.Files;
import java.nio.file.Path;
public final class HostCheck {
 public static void main(String[] args) throws Exception {
  Path invalid=Files.createTempFile("invalid-palm", ".rom");
  try {
   Files.write(invalid, new byte[4096]);
   if(Core.start(invalid.toString(),invalid+".state")!=-2) throw new AssertionError("invalid ROM accepted");
   if(Core.tick()!=null || Core.save(invalid+".state") || Core.install(invalid.toString())!=-7) throw new AssertionError("unstarted core contract");
   Core.pen(1,1,true); Core.key(1,true);
   System.out.println("JNI smoke test passed (no proprietary ROM required)");
  } finally { Files.deleteIfExists(invalid); }
 }
}
