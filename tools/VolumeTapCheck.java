package com.palmosdell;
public final class VolumeTapCheck {
    public static void main(String[] args) {
        VolumeTap tap=new VolumeTap();
        tap.down(0,0);tap.down(0,1);tap.down(0,2);
        if(!tap.up(0,1000,false)||tap.up(0,1001,false))throw new AssertionError("one release");
        tap.down(0,0);if(tap.up(0,1050,false))throw new AssertionError("bounce");
        tap.down(1,0);if(!tap.up(1,1055,false))throw new AssertionError("opposite key independent");
        tap.down(0,0);if(!tap.up(0,1200,false))throw new AssertionError("second press");
        tap.down(0,0);if(tap.up(0,1400,true))throw new AssertionError("canceled");
        tap.down(0,0);tap.reset();if(tap.up(0,1550,false))throw new AssertionError("reset");
        System.out.println("Volume press pairing, repeat, bounce, independent direction and cancellation passed");
    }
}
