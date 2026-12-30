package com.palmosdell;

/** Optional, destructive headless test with a user-supplied exact ROM.
 *  The disposable guest is never saved; no ROM is distributed. */
public class RealRomBatteryCheck {
    private static native int readDriver();
    private static void check(int percent, boolean plugged) {
        Core.battery(percent,3941,plugged);
        int value=readDriver();
        int expectedPercent=percent<0?88:percent;
        int expectedPlug=percent>=0&&plugged?1:0;
        if(value<0||(value>>>16)!=expectedPercent||(value&255)!=expectedPlug)
            throw new AssertionError("HAL returned "+Integer.toHexString(value)+" for "+percent+"/"+plugged);
        System.out.println("HAL percentage="+(value>>>16)+" plugged="+(value&255)+" state="+((value>>>8)&255));
    }
    public static void main(String[] args) {
        Core.battery(48,3941,false);
        if(Core.start(args[0],args[0]+".nonexistent-session")!=0)throw new AssertionError("ROM start");
        if(Core.batteryDiagnostics()[5]!=1)throw new AssertionError("ROM not matched");
        check(48,false);
        check(73,true);
        check(4,false);
        check(100,true);
        check(-1,false);
        check(48,true);
        System.out.println("Exact ROM HAL battery driver and live instruction-cache refresh passed");
    }
}
