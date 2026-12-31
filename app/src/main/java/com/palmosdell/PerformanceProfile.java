package com.palmosdell;

/** Stable IDs mirrored by the native performance policy. */
enum PerformanceProfile {
    ECONOMY(0,"Economy","50 MHz · Lower CPU use"),
    BALANCED(1,"Balanced","100 MHz"),
    FAST(2,"Fast","180 MHz"),
    TURBO(3,"Turbo","300 MHz · Higher CPU use"),
    UNLIMITED(4,"Unlimited","Host-limited · Higher CPU use");

    final int id;
    final String label,detail;
    PerformanceProfile(int id,String label,String detail) {
        this.id=id;this.label=label;this.detail=detail;
    }

    static PerformanceProfile fromSaved(int id,boolean legacyFast) {
        for(PerformanceProfile p:values()) if(p.id==id)return p;
        return legacyFast?FAST:BALANCED;
    }
}
