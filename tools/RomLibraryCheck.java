package com.palmosdell;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.File;
public class RomLibraryCheck {
    public static void main(String[] args)throws Exception {
        File root=Files.createTempDirectory("rom-library-test").toFile();
        RomLibrary library=new RomLibrary(root);
        File original=library.rom("",false);
        Files.write(original.toPath(),new byte[]{1});
        Files.write(library.state("",false).toPath(),new byte[]{2});
        File source=new File(root,"new.bin");Files.write(source.toPath(),new byte[]{3});
        String slot=library.create(source,true);
        if(!library.slots().contains("")||!library.slots().contains(slot))throw new AssertionError("library listing");
        if(library.availableProfile(slot,false)!=true||library.availableProfile("",true)!=false)throw new AssertionError("profile fallback");
        if(Files.readAllBytes(original.toPath())[0]!=1||Files.readAllBytes(library.state("",false).toPath())[0]!=2)throw new AssertionError("legacy overwritten");
        if(library.state(slot,false).equals(library.state("",false))||library.card(slot,true).equals(library.card("",true))||library.externalCard(slot,true).equals(library.externalCard("",true))||library.prefs(slot,true).equals(library.prefs("",true)))throw new AssertionError("slot collision");
        if(!library.rom(slot,true).isFile()||source.exists()||library.exists("../"))throw new AssertionError("bad slot");
        System.out.println("ROM slots, legacy preservation, private and removable card separation passed");
        try(java.util.stream.Stream<Path> paths=Files.walk(root.toPath())){for(Path p:paths.sorted(java.util.Comparator.reverseOrder()).toArray(Path[]::new))Files.delete(p);}
    }
}
