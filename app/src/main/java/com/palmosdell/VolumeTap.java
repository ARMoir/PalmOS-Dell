package com.palmosdell;

/** One short Palm key tap per completed Android physical press. */
final class VolumeTap {
    private static final long DEBOUNCE_MS=150;
    private final boolean[] pressed=new boolean[2];
    private final long[] lastTap={-1,-1};
    void down(int direction,int repeatCount) {
        if(repeatCount==0)pressed[direction]=true;
    }
    boolean up(int direction,long time,boolean canceled) {
        if(!pressed[direction])return false;
        pressed[direction]=false;
        if(canceled)return false;
        long previous=lastTap[direction];
        if(previous>=0&&time>=previous&&time-previous<DEBOUNCE_MS)return false;
        lastTap[direction]=time;
        return true;
    }
    void reset() {pressed[0]=pressed[1]=false;lastTap[0]=lastTap[1]=-1;}
}
