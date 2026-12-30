package com.palmosdell;

final class InstallResult {
    static final int MAX_ATTEMPTS=4;
    static boolean retry(int code,int attempts) {return code==-7 && attempts<MAX_ATTEMPTS;}
    static String describe(int code) {
        switch(code) {
            case 0:return "Installed";
            case 1:return "Installed; soft reset required";
            case -2:return "Invalid or corrupt Palm database";
            case -3:return "Not enough Palm memory";
            case -4:return "Database is open; exit the app first";
            case -5:return "Could not replace existing database";
            case -6:return "Installer unsupported by this ROM";
            case -7:return "Palm OS is busy or not ready. Return to Palm Home and try again, or copy to SD";
            default:return "Unknown Palm installer error (code "+code+")";
        }
    }
}
