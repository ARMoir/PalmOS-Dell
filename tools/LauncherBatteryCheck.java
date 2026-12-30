package com.palmosdell;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** Optional UI test for the September 2026 PV ROM in a disposable 480x720 guest. */
public final class LauncherBatteryCheck {
    private static final int WIDTH=480;
    private static final int[] pixels=new int[WIDTH*720];

    private static void pump(int ms) throws InterruptedException {
        long end=System.nanoTime()+ms*1_000_000L;
        do {
            Core.stepInto(pixels);
            Thread.sleep(8);
        } while(System.nanoTime()<end);
    }

    private static void tap(int x,int y) throws InterruptedException {
        Core.pen(x,y,true);
        pump(120);
        Core.pen(x,y,false);
        pump(700);
    }

    private static void expectGauge(int level,boolean connected) throws InterruptedException {
        int[] before=Core.batteryDiagnostics();
        Core.battery(level,3941,connected);
        int blue=0, warm=0;
        for(int attempt=0;attempt<80;++attempt) {
            pump(100);
            // Count blue fill along the bottom of the gauge and yellow/orange
            // lightning pixels in the launcher itself. No Android overlay runs.
            blue=0; warm=0;
            for(int x=159;x<251;++x) {
                int p=pixels[24*WIDTH+x];
                if((p&255)-((p>>>16)&255)>50) ++blue;
                for(int y=5;y<32;++y) {
                    p=pixels[y*WIDTH+x];
                    if(((p>>>16)&255)>220 && (p&255)<50) ++warm;
                }
            }
            int[] after=Core.batteryDiagnostics();
            if(after[6]<=before[6]) continue;
            if(connected ? warm>100 :
               warm==0 && after[3]>before[3] && Math.abs(blue-level*0.9)<=4) {
                System.out.println("Launcher "+level+"% plugged="+connected+
                                   " blue="+blue+" lightning pixels="+warm);
                return;
            }
        }
        throw new AssertionError("Launcher failed at "+level+"% plugged="+connected+
            " blue="+blue+" warm="+warm+" counters="+Arrays.toString(Core.batteryDiagnostics()));
    }

    public static void main(String[] args) throws Exception {
        Path state=Path.of(args[1]);
        boolean resume=args[2].equals("resume");
        if(Files.exists(state)!=resume)throw new AssertionError("Unexpected session state");
        Core.battery(48,3941,false);
        if(Core.start(args[0],args[1])!=0 || Core.batteryDiagnostics()[5]!=1)
            throw new AssertionError("Expected the September 28, 2026 PV image");
        Core.performance(true);
        if(!resume) {
            pump(10000);
            tap(438,438); tap(40,40); tap(240,240); // Digitizer targets
            tap(50,460); tap(40,520);             // Done, then Home
            expectGauge(48,false);
            expectGauge(80,false);
            expectGauge(80,true);
            if(!Core.save(args[1]))throw new AssertionError("Cannot save disposable guest");
        } else {
            // Previously saved with the lightning bolt displayed.
            expectGauge(22,false);
            expectGauge(22,true);
            expectGauge(48,false);
        }
    }
}
