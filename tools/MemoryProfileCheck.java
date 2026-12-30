package com.palmosdell;

import java.io.File;
import java.util.Arrays;
import static com.palmosdell.LauncherBatteryCheck.*;

/** Disposable real-ROM check. No existing user session is resized or changed. */
public final class MemoryProfileCheck {
    public static void main(String[] args)throws Exception {
        int mb=Integer.parseInt(args[2]);boolean resume=args[3].equals("resume");
        if(new File(args[1]).exists()!=resume)throw new AssertionError("Unexpected session");
        if(Core.startMemoryProfile(args[0],args[1],"","",false,mb)!=0)
            throw new AssertionError("Profile start "+mb);
        Core.performance(true);
        if(!resume){
            long[] before=Core.memoryDiagnostics();
            if(before[0]!=(long)mb*1048576||before[1]!=-1)throw new AssertionError("Preboot diagnostics");
            pump(11000);
            tap(438,438);tap(40,40);tap(240,240);
            tap(50,460);tap(40,520);
        }else pump(2000);
        long[] mem=Core.memoryDiagnostics();
        System.out.println("Guest "+mb+" MB "+args[3]+" memory "+Arrays.toString(mem));
        if(mem[0]!=(long)mb*1048576||mem[1]<=0||mem[2]<=0||mem[3]<=0||mem[4]<=0||mem[5]<=0||mem[4]>mem[3]||mem[5]>mem[4])
            throw new AssertionError("Guest memory APIs returned invalid values");
        if(!resume){
            if(!Core.warmReset())throw new AssertionError("Warm reset");
            pump(12000);
            tap(35,520);
            long[] after=Core.memoryDiagnostics();
            if(after[1]<0){
                int[] frame=new int[480*720];Core.refresh();Core.stepInto(frame);
                java.awt.image.BufferedImage screenshot=new java.awt.image.BufferedImage(480,720,java.awt.image.BufferedImage.TYPE_INT_RGB);
                screenshot.setRGB(0,0,480,720,frame,0,480);
                javax.imageio.ImageIO.write(screenshot,"png",new File(args[1]+".png"));
            }
            System.out.println("Guest "+mb+" MB after warm reset "+Arrays.toString(after));
            if(after[0]!=mem[0]||after[1]!=mem[1]||after[2]<=0||after[3]<=0||after[4]<=0||after[5]<=0)
                throw new AssertionError("Guest memory after warm reset");
            if(!Core.save(args[1]))throw new AssertionError("Guest save");
        }
    }
}
