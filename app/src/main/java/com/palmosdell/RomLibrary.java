package com.palmosdell;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/** Legacy profile paths stay exactly as they were before the ROM library. */
final class RomLibrary {
    static final String ORIGINAL="";
    private final File files, library;
    private final String heapSuffix;
    RomLibrary(File files) {this(files,false);}
    RomLibrary(File files,boolean expanded) {
        this.files=files;library=new File(files,"rom-library");
        heapSuffix=expanded?"-expanded":"";
    }
    static boolean valid(String slot) {return slot!=null&&(slot.isEmpty()||slot.matches("[0-9a-f]{32}"));}
    File root(String slot) {
        if(!valid(slot))throw new IllegalArgumentException("Invalid ROM slot");
        return slot.isEmpty()?files:new File(library,slot);
    }
    File rom(String slot,boolean compact){return new File(root(slot),compact?"guest-compact.rom":"guest.rom");}
    static boolean validRam(int mb){return mb==32||mb==64||mb==128;}
    static String ramSuffix(int mb){if(!validRam(mb))throw new IllegalArgumentException("Invalid RAM profile");return mb==32?"":"-ram"+mb;}
    File state(String slot,boolean compact){return state(slot,compact,32);}
    File state(String slot,boolean compact,int mb){return new File(root(slot),(compact?"guest-compact":"guest")+ramSuffix(mb)+heapSuffix+".session");}
    File card(String slot,boolean compact){return card(slot,compact,32);}
    File card(String slot,boolean compact,int mb){return new File(root(slot),(compact?"card-compact":"card")+ramSuffix(mb)+heapSuffix+".img");}
    String prefs(String slot,boolean compact){return prefs(slot,compact,32);}
    String prefs(String slot,boolean compact,int mb){return (compact?"palm-settings-compact":"palm-settings")+(slot.isEmpty()?"":"-"+slot)+ramSuffix(mb)+heapSuffix;}
    String externalCard(String slot,boolean compact){return externalCard(slot,compact,32);}
    String externalCard(String slot,boolean compact,int mb){return "palm-card"+(slot.isEmpty()?"":"-"+slot)+(compact?"-compact":"")+ramSuffix(mb)+heapSuffix+".img";}
    File marker(File image,String slot,boolean compact,int mb) {
        String name=slot.isEmpty()&&mb==32&&heapSuffix.isEmpty()
            ? (compact?"palm-card-compact.id":"palm-card.id") : image.getName()+".id";
        return new File(image.getParentFile(),name);
    }
    boolean exists(String slot){return valid(slot)&&(rom(slot,false).isFile()||rom(slot,true).isFile());}
    boolean availableProfile(String slot,boolean preferred){return rom(slot,preferred).isFile()?preferred:!preferred;}
    List<String> slots() {
        List<String> result=new ArrayList<>();
        if(exists(ORIGINAL))result.add(ORIGINAL);
        String[] names=library.list();
        if(names!=null){Arrays.sort(names);for(String name:names)if(!name.isEmpty()&&exists(name))result.add(name);}
        return result;
    }
    String create(File source,boolean compact)throws IOException {
        if(!source.isFile())throw new IOException("ROM file unavailable");
        if(!library.isDirectory()&&!library.mkdirs())throw new IOException("Cannot create ROM library");
        String slot=UUID.randomUUID().toString().replace("-","");
        File dir=root(slot);
        if(!dir.mkdir())throw new IOException("Cannot create ROM slot");
        if(!source.renameTo(rom(slot,compact))){dir.delete();throw new IOException("Cannot store ROM");}
        return slot;
    }
}
