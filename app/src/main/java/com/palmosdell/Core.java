package com.palmosdell;

final class Core {
    static { System.loadLibrary("palmcore"); }
    static native int start(String romPath, String statePath);
    static native int[] tick();
    static native void pen(int x,int y,boolean down);
    static native void key(int key,boolean down);
    static native int install(String path);
    static native boolean save(String path);
}
