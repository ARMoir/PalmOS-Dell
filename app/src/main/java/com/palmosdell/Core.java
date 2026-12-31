package com.palmosdell;

final class Core {
    static { System.loadLibrary("palmcore"); }
    static native int inspectRom(String path);
    static native int[] batteryDiagnostics();
    static native void network(boolean enabled,boolean online);
    static native int[] networkDiagnostics();
    static native int start(String romPath, String statePath);
    static native int startWithCard(String romPath,String statePath,String cardPath,String cardId);
    static native int startProfile(String rom,String state,String card,String id,boolean compact);
    static native int startMemoryProfile(String rom,String state,String card,String id,boolean compact,int ramMb);
    static native boolean supportsExpandedHeap();
    static native int startExpandedProfile(String rom,String state,String card,String id,boolean compact,int ramMb);
    static native long[] memoryDiagnostics();
    static native long[] guestDiagnostics();
    static native void refresh();
    static native void audioEnabled(boolean enabled);
    static native int takeAudio(short[] samples);
    static native boolean mountCard(String path,String id);
    static native boolean cardMounted();
    static native void releaseInputs();
    static native boolean backupCard(String path);
    static native boolean snapshotCard(String path);
    static native boolean saveCard(String path);
    static native boolean ejectCard(String path);
    static native void battery(int percent,int millivolts,boolean plugged);
    static native void performance(boolean fast);
    static native void performanceMode(int id);
    static native long[] performanceDiagnostics();
    static native void resetPerformanceSample();
    static native int stepInto(int[] pixels);
    static native int[] tick();
    static native int[] step(boolean render);
    static native void pen(int x,int y,boolean down);
    static native void key(int key,boolean down);
    static native void tapKey(int key);
    static native int install(String path);
    static native boolean softReset();
    static native boolean warmReset();
    static native int copyToCard(String stagedImage,String source,String filename);
    static native boolean save(String path);
}
