package com.palmosdell;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.WallpaperManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.ClipData;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.net.Uri;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.os.BatteryManager;
import android.text.InputType;
import android.widget.EditText;
import java.net.HttpURLConnection;
import java.net.URL;
import android.os.Bundle;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.provider.OpenableColumns;
import android.database.Cursor;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.HashSet;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MainActivity extends Activity {
    static final int ROM_REQUEST=1, APP_REQUEST=2, CARD_REQUEST=3, EXPORT_CARD=4, COPY_APPS=5;
    private static final int MAX_BATCH=32;
    private volatile boolean destroyed;
    private int WIDTH=480, HEIGHT=720, ramMb=32;
    private boolean compact, switchingProfile;
    private volatile boolean limitRefresh=true;
    private long lastFrameAttempt;
    private final VolumeTap volumeTap=new VolumeTap();
    private SharedPreferences profilePrefs;
    private RomLibrary romLibrary;
    private boolean expandedHeap;
    private String romSlot;
    private static final HandlerThread EMULATOR=new HandlerThread("PalmOS emulation");
    static { EMULATOR.start(); }
    private static final Handler WORKER=new Handler(EMULATOR.getLooper());
    private static volatile boolean booted, mounted;
    private volatile boolean running, resumed, screenOn=true, audioWanted=true;
    private volatile boolean audioThreadRunning;
    private final AtomicBoolean frameQueued=new AtomicBoolean();
    private File rom,state,internalCard;
    private volatile File card;
    private int[] frameBuffer;
    private volatile PerformanceProfile performanceProfile=PerformanceProfile.BALANCED;
    private volatile String hostBattery="Battery unavailable";
    private volatile int hostBatteryVoltage;
    private boolean mediaReceiverRegistered;
    private final BroadcastReceiver mediaEvents=new BroadcastReceiver() {
        @Override public void onReceive(Context context,Intent intent) {
            if(!card.equals(internalCard) && !cardAvailable()) message("microSD unavailable: eject from PalmOS before removing; unsaved changes remain in memory");
        }
    };
    private SharedPreferences prefs;
    private Display display;
    private TextView welcome, batteryBadge;
    private boolean batteryOverlay;
    private LinearLayout splash;
    private boolean firstFrame, wallpaperApplying;
    private Button menu;
    private boolean busy, volumeNavigation=true;
    private boolean receiverRegistered;
    private long lastCheckpoint;
    private final BroadcastReceiver screenEvents=new BroadcastReceiver() {
        @Override public void onReceive(Context context,Intent intent) {
            if(Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) { screenOn=false; stopRunning(); }
            else if(Intent.ACTION_SCREEN_ON.equals(intent.getAction())) { screenOn=true; if(resumed) startRunning(); }
            else if(Intent.ACTION_BATTERY_CHANGED.equals(intent.getAction())) updateBattery(intent);
            else if(ConnectivityManager.CONNECTIVITY_ACTION.equals(intent.getAction())) syncNetwork();
        }
    };
    private final Runnable tick=new Runnable() {
        public void run() {
            if(!running || !booted) return;
            long begin=SystemClock.uptimeMillis();
            boolean render=!frameQueued.get() && (!limitRefresh||begin-lastFrameAttempt>=32);
            if(render)lastFrameAttempt=begin;
            int dirty=Core.stepInto(render?frameBuffer:null);
            if(dirty>=0 && frameQueued.compareAndSet(false,true)) runOnUiThread(()->{
                try {
                    if(running && display.update(frameBuffer,dirty>>>16,dirty&0xffff) && !firstFrame) {
                        firstFrame=true; updateUi();
                    }
                } finally { frameQueued.set(false); }
            });
            // Checkpoint dirty SD contents periodically; guest state saves on pause or request.
            if(begin-lastCheckpoint>=60000) { lastCheckpoint=begin; if(mounted && (!cardMatches() || !Core.saveCard(card.getAbsolutePath()))) message("SD checkpoint failed; reconnect the card and save"); }
            if(running) WORKER.postDelayed(this,Math.max(1,16-(SystemClock.uptimeMillis()-begin)));
        }
    };
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        profilePrefs=getSharedPreferences("palm-profile",MODE_PRIVATE);
        romLibrary=new RomLibrary(getFilesDir());
        romSlot=profilePrefs.getString("romSlot",RomLibrary.ORIGINAL);
        if(!RomLibrary.valid(romSlot)||(!romSlot.isEmpty()&&!romLibrary.exists(romSlot)))romSlot=RomLibrary.ORIGINAL;
        expandedHeap=profilePrefs.getBoolean("expandedHeap-"+romSlot,false);
        if(expandedHeap)romLibrary=new RomLibrary(getFilesDir(),true);
        compact=profilePrefs.getBoolean("compact",false);
        ramMb=profilePrefs.getInt("ramMb",32);if(!RomLibrary.validRam(ramMb))ramMb=32;
        if(romLibrary.exists(romSlot)&&!romLibrary.rom(romSlot,compact).isFile())compact=romLibrary.availableProfile(romSlot,compact);
        WIDTH=compact?320:480; HEIGHT=compact?480:720;
        frameBuffer=new int[WIDTH*HEIGHT];
        prefs=getSharedPreferences(romLibrary.prefs(romSlot,compact,ramMb),MODE_PRIVATE);
        limitRefresh=prefs.getBoolean("limitRefresh",true);
        batteryOverlay=prefs.getBoolean("batteryOverlay",false);
        audioWanted=prefs.getBoolean("audio",true); volumeNavigation=prefs.getBoolean("volumeNav",true);
        rom=profileRom(compact); state=romLibrary.state(romSlot,compact,ramMb);
        internalCard=romLibrary.card(romSlot,compact,ramMb); card=new File(prefs.getString("cardPath",internalCard.getAbsolutePath()));
        performanceProfile=PerformanceProfile.fromSaved(prefs.getInt("performanceMode",-1),prefs.getBoolean("fastMode",false));
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        screenOn=((PowerManager)getSystemService(POWER_SERVICE)).isScreenOn();
        FrameLayout root=new FrameLayout(this); root.setBackgroundColor(Color.BLACK);
        display=new Display(); root.addView(display,new FrameLayout.LayoutParams(-1,-1));
        splash=new LinearLayout(this); splash.setOrientation(LinearLayout.VERTICAL); splash.setGravity(Gravity.CENTER);
        splash.setBackgroundColor(Color.BLACK); splash.setClickable(true);
        ImageView logo=new ImageView(this); logo.setImageResource(getApplicationInfo().icon);
        logo.setContentDescription("PalmOS medallion"); logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        splash.addView(logo,new LinearLayout.LayoutParams(dp(196),dp(196)));
        welcome=new TextView(this); welcome.setTextColor(Color.WHITE); welcome.setTextSize(16); welcome.setGravity(Gravity.CENTER); welcome.setPadding(dp(24),dp(20),dp(24),0);
        welcome.setText(rom.isFile()?"Starting PalmOS…":"Tap the menu to open a Palm ROM.");
        splash.addView(welcome,new LinearLayout.LayoutParams(-1,-2)); root.addView(splash,new FrameLayout.LayoutParams(-1,-1));
        batteryBadge=new TextView(this);batteryBadge.setTextColor(Color.WHITE);batteryBadge.setTextSize(12);
        batteryBadge.setBackgroundColor(0xdd202830);batteryBadge.setPadding(dp(8),dp(4),dp(8),dp(4));
        batteryBadge.setText(hostBattery);
        FrameLayout.LayoutParams bp=new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.RIGHT);
        bp.setMargins(0,dp(8),dp(48),0);root.addView(batteryBadge,bp);
        menu=new Button(this); menu.setText("⋮"); menu.setTextSize(22); menu.setTextColor(Color.WHITE); menu.setBackgroundColor(0x88303942); menu.setPadding(0,0,0,0);
        menu.setContentDescription("PalmOS controls"); FrameLayout.LayoutParams mp=new FrameLayout.LayoutParams(dp(38),dp(38),Gravity.TOP|Gravity.RIGHT); mp.setMargins(0,dp(4),dp(4),0); root.addView(menu,mp);
        menu.setOnClickListener(v->showMenu()); setContentView(root); updateUi(); immersive();
        IntentFilter filter=new IntentFilter(); filter.addAction(Intent.ACTION_SCREEN_OFF); filter.addAction(Intent.ACTION_SCREEN_ON); filter.addAction(Intent.ACTION_BATTERY_CHANGED);
        filter.addAction(ConnectivityManager.CONNECTIVITY_ACTION);
        Intent sticky=registerReceiver(screenEvents,filter); receiverRegistered=true;
        if(sticky!=null && Intent.ACTION_BATTERY_CHANGED.equals(sticky.getAction()))updateBattery(sticky);
        IntentFilter media=new IntentFilter(); media.addAction(Intent.ACTION_MEDIA_REMOVED); media.addAction(Intent.ACTION_MEDIA_EJECT); media.addAction(Intent.ACTION_MEDIA_UNMOUNTED); media.addDataScheme("file");
        registerReceiver(mediaEvents,media); mediaReceiverRegistered=true;
        if(rom.isFile() && !booted) startGuest();
    }
    private int dp(int value) { return Math.round(value*getResources().getDisplayMetrics().density); }
    private void updateUi() { splash.setVisibility(booted&&firstFrame?View.GONE:View.VISIBLE); menu.setEnabled(!busy); batteryBadge.setVisibility(batteryOverlay&&booted&&firstFrame?View.VISIBLE:View.GONE); }
    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY|View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }
    @Override public void onWindowFocusChanged(boolean focused) { super.onWindowFocusChanged(focused); if(focused) immersive(); }
    private void showMenu() {
        if(busy||switchingProfile){message("Operation in progress");return;}
        new ControlsDialog(this,this::mainControls).show();
    }
    private void mainControls(Controls m) {
        m.title="PalmOS controls";
        if(booted) {
            m.action("Install PRC / PDB",()->pick(APP_REQUEST));
            m.action("Save session",()->saveGuest(true));
            m.group("Palm keys","",this::keyControls);
            String status=mounted?"Inserted":card.isFile()?"Ejected":"No image";
            m.group("SD card",status+" · "+(card.equals(internalCard)?"Internal":"microSD"),this::cardControls);
        }else m.group("Open ROM","Import a BIN or choose a saved ROM",this::romControls);
        NetworkInfo net=activeNetwork();
        boolean wifi=net!=null&&net.isConnected()&&net.getType()==ConnectivityManager.TYPE_WIFI;
        String network=wifi?"Wi-Fi connected":"Wi-Fi offline";
        if(booted)network+=prefs.getBoolean("guestNetwork",false)?" · Palm on":" · Palm off";
        m.group("Wi-Fi and downloads",network,this::networkControls);
        String system=ramMb+" MB RAM"+(expandedHeap?" · Expanded heap":"");
        m.group("Palm system",system+(booted?" · Reset":""),this::systemControls);
        if(booted)m.group("Preferences","Audio, buttons and display",this::preferenceControls);
        m.group("Android","Apps, settings and wallpaper",this::androidControls);
    }
    private void systemControls(Controls m) {
        m.title="Palm system";
        if(booted)m.group("ROM library",slotLabel(romSlot),this::romControls);
        m.action("Display profile",compact?"320 × 480":"480 × 720",this::showProfileMenu);
        m.action("Guest RAM",ramMb+" MB",this::showMemoryMenu);
        if(expandedHeap||(booted&&Core.supportsExpandedHeap()))
            m.action("Dynamic heap",expandedHeap?"Expanded":"Standard",this::showHeapMenu);
        if(booted) {
            m.action("Memory diagnostics",this::showMemoryDiagnostics);
            m.action("Guest execution diagnostics",this::showGuestDiagnostics);
            m.action("Soft reset","Restart Palm OS",()->confirmReset(false));
            m.action("Warm reset","Skip startup extensions",()->confirmReset(true));
        }
    }
    private void preferenceControls(Controls m) {
        m.title="Preferences";
        m.setting("Audio",audioWanted?"On":"Off",()->{
            audioWanted=!audioWanted;
            prefs.edit().putBoolean("audio",audioWanted).apply();
            syncAudio();
        });
        m.setting("Volume buttons",volumeNavigation?"Palm navigation":"Android volume",()->{
            volumeTap.reset();
            volumeNavigation=!volumeNavigation;
            prefs.edit().putBoolean("volumeNav",volumeNavigation).apply();
        });
        m.setting("Refresh rate",limitRefresh?"30 fps":"60 fps",()->{
            limitRefresh=!limitRefresh;
            prefs.edit().putBoolean("limitRefresh",limitRefresh).apply();
        });
        m.group("Performance",performanceProfile.label,this::performanceControls);
        batteryControl(m);
    }
    private void performanceControls(Controls m) {
        m.title="Performance";
        for(PerformanceProfile p:PerformanceProfile.values()) {
            m.setting(p.label,p.detail+(p==performanceProfile?" · Selected":""),()->{
                performanceProfile=p;
                // Keep the old key meaningful for downgrades.
                prefs.edit().putInt("performanceMode",p.id).putBoolean("fastMode",p==PerformanceProfile.FAST).apply();
                WORKER.post(()->Core.performanceMode(p.id));
            });
        }
        m.action("Live performance diagnostics",this::showPerformanceDiagnostics);
    }
    private String mhz(long rate) {
        return rate<0?"Measuring…":String.format(Locale.US,"%.1f MHz",rate/1000000.0);
    }
    private void showPerformanceDiagnostics() {
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Performance diagnostics")
            .setMessage("Measuring…").setPositiveButton("Close",null).create();
        final Handler ui=new Handler(getMainLooper());
        Runnable poll=new Runnable() {
            @Override public void run() {
                if(destroyed||!dialog.isShowing())return;
                WORKER.post(()->{
                    long[] d=Core.performanceDiagnostics();
                    final String summary=PerformanceProfile.fromSaved((int)d[0],false).label
                        +"\nEffective emulated speed: "+(running?mhz(d[4]):"Paused")
                        +"\nAdaptive clock target: "+(running&&d[3]>0?mhz(d[3]):"Unavailable")
                        +"\nGuest limit: "+(d[0]==PerformanceProfile.UNLIMITED.id?"Host-limited":mhz(d[1]))
                        +"\nCPU load budget: "+d[2]+"%"
                        +"\n\nEffective speed is measured in guest cycles per wall-clock second. Turbo and Unlimited may increase battery use and heat.";
                    ui.post(()->{
                        if(destroyed||!dialog.isShowing())return;
                        dialog.setMessage(summary);
                        ui.postDelayed(this,1000);
                    });
                });
            }
        };
        dialog.setOnDismissListener(d->ui.removeCallbacks(poll));
        dialog.show();
        ui.post(poll);
    }
    private void batteryControl(Controls m) {
        m.setting("Battery overlay",batteryOverlay?"On":"Off",()->{
            batteryOverlay=!batteryOverlay;
            prefs.edit().putBoolean("batteryOverlay",batteryOverlay).apply();
            updateUi();
        });
    }
    private void androidControls(Controls m) {
        m.title="Android";
        m.group("Apps and launchers","",this::appControls);
        m.action("Settings and default Home",()->{
            try {startActivity(new Intent(Settings.ACTION_SETTINGS));}
            catch(Exception e){message("Settings unavailable");}
        });
        m.action("Palm lock-screen wallpaper",this::showWallpaperMenu);
        if(!booted)batteryControl(m);
        m.action("Battery diagnostics",hostBattery,this::showBatteryDetails);
    }
    private void showWallpaperMenu() {
        if(wallpaperApplying){message("Wallpaper is being applied");return;}
        ImageView preview=new ImageView(this); preview.setBackgroundColor(Color.BLACK);
        preview.setImageResource(getApplicationInfo().icon); preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        preview.setAdjustViewBounds(true); preview.setMaxHeight(dp(190));
        preview.setPadding(dp(24),dp(20),dp(24),dp(20));
        preview.setContentDescription("Palm medallion on black");
        String explanation=Build.VERSION.SDK_INT>=24
            ?"Apply the Palm medallion to the Android lock screen. Your Home wallpaper and unlock security will not change."
            :"Android 4.4 uses a shared system wallpaper. This also changes the Android Home wallpaper. Some device lock screens may use a separate background. Your PIN, pattern and unlock controls will not change.";
        new AlertDialog.Builder(this).setTitle("Palm lock-screen wallpaper").setMessage(explanation)
            .setView(preview).setNegativeButton("Cancel",null).setPositiveButton("Apply",(d,i)->applyPalmWallpaper()).show();
    }
    private void applyPalmWallpaper() {
        if(wallpaperApplying)return;
        wallpaperApplying=true;
        DisplayMetrics metrics=new DisplayMetrics(); getWindowManager().getDefaultDisplay().getRealMetrics(metrics);
        final int screenWidth=metrics.widthPixels, screenHeight=metrics.heightPixels;
        new Thread(()->{
            Bitmap art=null, wallpaper=null;
            try {
                WallpaperManager manager=WallpaperManager.getInstance(getApplicationContext());
                boolean separateLock=Build.VERSION.SDK_INT>=24;
                int width=Math.min(2048,Math.max(screenWidth,separateLock?screenWidth:manager.getDesiredMinimumWidth()));
                int height=Math.min(2048,Math.max(screenHeight,separateLock?screenHeight:manager.getDesiredMinimumHeight()));
                if(width<=0||height<=0)throw new IOException("Invalid wallpaper size");
                art=BitmapFactory.decodeResource(getResources(),getApplicationInfo().icon);
                if(art==null)throw new IOException("Wallpaper artwork unavailable");
                wallpaper=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
                Canvas canvas=new Canvas(wallpaper); canvas.drawColor(Color.BLACK);
                int size=Math.round(.62f*Math.min(Math.min(screenWidth,screenHeight),Math.min(width,height)));
                int left=(width-size)/2, top=(height-size)/2;
                canvas.drawBitmap(art,null,new Rect(left,top,left+size,top+size),new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG));
                if(separateLock)manager.setBitmap(wallpaper,null,true,WallpaperManager.FLAG_LOCK);
                else manager.setBitmap(wallpaper);
                message(separateLock?"Palm lock-screen wallpaper applied":"Palm system wallpaper applied; check your lock screen");
            }catch(Exception e){message("Wallpaper failed: "+e.getMessage());}
            catch(OutOfMemoryError e){message("Not enough memory to apply wallpaper");}
            finally {
                if(art!=null)art.recycle(); if(wallpaper!=null)wallpaper.recycle();
                runOnUiThread(()->wallpaperApplying=false);
            }
        },"Palm wallpaper").start();
    }

    private File profileRom(boolean small) {return romLibrary.rom(romSlot,small);}
    private String externalImageName(){return romLibrary.externalCard(romSlot,compact,ramMb);}
    private String slotLabel(String slot) {
        return profilePrefs.getString("romName-"+slot,slot.isEmpty()?"Original PalmOS":"PalmOS "+slot.substring(0,8));
    }
    private void romControls(Controls m) {
        m.title="ROM library";
        m.action("Import ROM (.bin / .rom)",()->pick(ROM_REQUEST));
        for(String slot:romLibrary.slots()) {
            String label=slotLabel(slot)+(slot.equals(romSlot)?" (current)":"");
            m.action(label,()->{
                if(slot.equals(romSlot)){message("This ROM is already selected");return;}
                new AlertDialog.Builder(this).setTitle("Switch ROM?")
                    .setMessage("Save the current session and open "+slotLabel(slot)+"? Each ROM has its own apps, session and SD image. Reopen PalmOS Android after it closes.")
                    .setNegativeButton("Cancel",null).setPositiveButton("Save and switch",(d,i)->switchRom(slot)).show();
            });
        }
    }
    private void switchRom(String slot) {
        if(busy||switchingProfile||!romLibrary.exists(slot))return;
        busy=true;switchingProfile=true;volumeTap.reset();updateUi();
        running=false;WORKER.removeCallbacks(tick);syncAudio();
        WORKER.post(()->{
            try {
                if(booted&&!saveOnWorker(false))throw new IOException("Current session or card could not be saved");
                selectRomAndClose(slot,romLibrary.availableProfile(slot,compact));
            }catch(Exception e){message("ROM switch failed: "+e.getMessage());runOnUiThread(()->{switchingProfile=false;busy=false;updateUi();startRunning();});}
        });
    }
    private void selectRomAndClose(String slot,boolean small)throws IOException {
        if(!profilePrefs.edit().putString("romSlot",slot).putBoolean("compact",small).commit())throw new IOException("Cannot save ROM selection");
        runOnUiThread(()->{finish();android.os.Process.killProcess(android.os.Process.myPid());});
    }
    private String selectedName(Uri uri) {
        if("content".equals(uri.getScheme())) {
            try(Cursor cursor=getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)) {
                if(cursor!=null&&cursor.moveToFirst()){String name=cursor.getString(0);if(name!=null&&!name.isEmpty())return name;}
            }catch(Exception ignored){}
        }
        String name=uri.getLastPathSegment();
        if(name==null||name.isEmpty())return "PalmOS ROM";
        return new File(name).getName();
    }
    private void showProfileMenu() {
        String target=compact?"480 × 720 (original)":"320 × 480 (faster)";
        new AlertDialog.Builder(this).setTitle("Switch display profile?").setMessage(
            "Switch to "+target+". Each profile has its own PalmOS session, apps and SD image. Your current session will be saved. If the other profile has no ROM, the current ROM will be copied. PalmOS Android will close; reopen it to continue.")
            .setNegativeButton("Cancel",null).setPositiveButton("Save and switch",(d,i)->switchProfile()).show();
    }
    private void switchProfile() {
        if(busy||switchingProfile)return;
        busy=true;switchingProfile=true;updateUi();volumeTap.reset();
        boolean target=!compact;
        running=false;WORKER.removeCallbacks(tick);syncAudio();
        WORKER.post(()->{
            try {
                if(booted && !saveOnWorker(false))throw new IOException("Current session or card could not be saved");
                File dest=profileRom(target);
                if(!dest.isFile()&&rom.isFile()) {
                    File tmp=new File(getFilesDir(),"profile-rom.tmp");
                    try(FileInputStream in=new FileInputStream(rom);FileOutputStream out=new FileOutputStream(tmp)) {
                        if(transfer(in,out,16L*1024*1024)==0)throw new IOException("Empty ROM");
                        out.getFD().sync();
                    }catch(IOException e){tmp.delete();throw e;}
                    if(!tmp.renameTo(dest)){tmp.delete();throw new IOException("Unable to copy ROM to alternate profile");}
                }
                if(!profilePrefs.edit().putBoolean("compact",target).commit())throw new IOException("Cannot save profile selection");
                runOnUiThread(()->{finish();android.os.Process.killProcess(android.os.Process.myPid());});
            }catch(Exception e){
                message("Profile switch failed: "+e.getMessage());
                runOnUiThread(()->{switchingProfile=false;busy=false;updateUi();startRunning();});
            }
        });
    }
    private void showMemoryMenu(){
        int[] sizes={32,64,128};
        String[] labels=new String[3];
        for(int i=0;i<sizes.length;i++){
            int size=sizes[i];boolean exists=romLibrary.state(romSlot,compact,size).isFile();
            labels[i]=size+" MB"+(size==ramMb?" (current)":exists?" (saved session)":" (new session)");
        }
        new AlertDialog.Builder(this).setTitle("Guest RAM").setItems(labels,(d,i)->{
            int size=sizes[i];if(size==ramMb)return;
            String explanation="Switch to "+size+" MB? Each RAM size has a separate Palm session, apps, preferences and SD image. Your existing session will be saved and can be reopened by selecting its original RAM size. A new profile starts with the same ROM but no installed apps.";
            if(size==128)explanation+="\n\n128 MB uses more Android memory; on older tablets 64 MB may work better.";
            new AlertDialog.Builder(this).setTitle("Switch guest memory?")
                .setMessage(explanation).setNegativeButton("Cancel",null)
                .setPositiveButton("Save and switch",(x,y)->switchMemory(size,expandedHeap)).show();
        }).setNegativeButton("Cancel",null).show();
    }
    private void showHeapMenu(){
        String target=expandedHeap?"Standard":"Expanded";
        String detail=expandedHeap?"Return to the ROM's original heap and storage layout.":
            "Experimental. Give apps about "+(ramMb/2-1)+".29 MiB of dynamic heap. This leaves "+(ramMb/2)+" MiB for Palm storage. Try it without UDMH.";
        boolean saved=new RomLibrary(getFilesDir(),!expandedHeap).state(romSlot,compact,ramMb).isFile();
        detail+="\n\n"+(saved?"Resume the saved "+target+" session.":"Start a fresh "+target+" session.")+
            " Each layout keeps separate apps, settings and SD images. This selection applies to this ROM. Reopen PalmOS Android after switching.";
        new AlertDialog.Builder(this).setTitle("Switch to "+target+" heap?")
            .setMessage(detail).setNegativeButton("Cancel",null)
            .setPositiveButton("Save and switch",(d,i)->switchMemory(ramMb,!expandedHeap)).show();
    }
    private void switchMemory(int size,boolean expand){
        if(busy||switchingProfile||(size==ramMb&&expand==expandedHeap)||!RomLibrary.validRam(size))return;
        busy=true;switchingProfile=true;volumeTap.reset();updateUi();
        running=false;WORKER.removeCallbacks(tick);syncAudio();
        WORKER.post(()->{
            try{
                if(booted&&!saveOnWorker(false))throw new IOException("Current session or card could not be saved");
                if(!profilePrefs.edit().putInt("ramMb",size).putBoolean("expandedHeap-"+romSlot,expand).commit())throw new IOException("Cannot save RAM selection");
                runOnUiThread(()->{finish();android.os.Process.killProcess(android.os.Process.myPid());});
            }catch(Exception e){message("RAM switch failed: "+e.getMessage());runOnUiThread(()->{switchingProfile=false;busy=false;updateUi();startRunning();});}
        });
    }
    private String memorySize(long bytes){
        if(bytes<0)return "Unavailable";
        return String.format(Locale.US,"%,d KiB (%.2f MiB)",bytes/1024,bytes/1048576.0);
    }
    private String guestHex(long value) {
        return value<0?"Not observed":String.format(Locale.US,"0x%08X",value);
    }
    private String guestAge(long value) {
        return value<0?"Not observed":String.format(Locale.US,"%.1f s ago",value/1000.0);
    }
    private void showGuestDiagnostics() {
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Guest execution diagnostics")
            .setMessage("Waiting for emulator worker…").setPositiveButton("Close",null).create();
        Handler ui=new Handler(getMainLooper());
        Runnable poll=new Runnable() {
            @Override public void run() {
                if(destroyed||!dialog.isShowing())return;
                WORKER.post(()->{
                    long[] d=Core.guestDiagnostics();
                    final String detail="Execution loop requested: "+(running?"Running":"Paused")
                        +"\nCompleted native steps: "+d[0]+"\nLast completed step: "+guestAge(d[1])
                        +"\nGuest scheduler time: "+(d[2]<0?"Unavailable":d[2]+" ms")
                        +"\nARM PC: "+guestHex(d[3])+"\nARM CPSR: "+guestHex(d[4])
                        +"\n68K PC (PACE active): "+guestHex(d[5])
                        +"\nLast observed 68K trap: "+guestHex(d[6])
                        +"\nLast observed EvtGetEvent: "+guestAge(d[7])
                        +"\nGuest UI initialized: "+(d[8]==1?"Yes":"No")
                        +"\nReset requests returned: "+d[9]+"\nLast reset: "+guestAge(d[10])
                        +"\nARM LR: "+guestHex(d[11])+"\nARM SP: "+guestHex(d[12])
                        +(d[13]==1?"\nROM audio halt detected. Playback muted. Try Soft reset.":"")
                        +"\n\nValues update once per second. A stationary counter or a dialog waiting for the worker can help distinguish a scheduler stall from a guest OS lockup.";
                    ui.post(()->{
                        if(destroyed||!dialog.isShowing())return;
                        dialog.setMessage(detail);ui.postDelayed(this,1000);
                    });
                });
            }
        };
        dialog.setOnDismissListener(d->ui.removeCallbacks(poll));
        dialog.show();ui.post(poll);
    }
    private void showMemoryDiagnostics(){
        if(busy||!booted)return;
        busy=true;updateUi();
        WORKER.post(()->{
            long[] mem=Core.memoryDiagnostics();
            ActivityManager manager=(ActivityManager)getSystemService(ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo info=new ActivityManager.MemoryInfo();
            if(manager!=null)manager.getMemoryInfo(info);
            String detail="Guest RAM: "+memorySize(mem[0])
                +"\n\nPalm memory card RAM: "+memorySize(mem[1])
                +"\nPalm storage free: "+memorySize(mem[2])
                +"\n\nDynamic heap total: "+memorySize(mem[3])
                +"\nDynamic heap free: "+memorySize(mem[4])
                +"\nLargest dynamic block: "+memorySize(mem[5])
                +"\nLargest storage heap block: "+memorySize(mem[6])
                +"\n\nAndroid available RAM: "+(manager!=null?memorySize(info.availMem):"Unavailable")
                +"\n\nPalm values are reported by guest APIs, not Android. If unavailable, return to Palm Home and try again.";
            finishOperation("Memory diagnostics",detail);
        });
    }
    private NetworkInfo activeNetwork() {
        ConnectivityManager cm=(ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);
        return cm==null?null:cm.getActiveNetworkInfo();
    }
    private void syncNetwork() {
        boolean enabled=prefs.getBoolean("guestNetwork",false);
        NetworkInfo active=activeNetwork();
        boolean wifi=active!=null && active.isConnected() && active.getType()==ConnectivityManager.TYPE_WIFI;
        WORKER.post(()->Core.network(enabled,wifi));
    }
    private void toggleNetwork() {
        if(prefs.getBoolean("guestNetwork",false)) {
            prefs.edit().putBoolean("guestNetwork",false).apply();
            syncNetwork();
            message("Guest networking off. Reopen the Palm app.");
            return;
        }
        new AlertDialog.Builder(this).setTitle("Enable Palm networking?")
            .setMessage("All Palm apps in this profile can contact the internet and your local network. Android must report an active Wi-Fi connection. Traffic uses Android’s default route. Older apps may send data in plain text. Only use trusted apps.\n\nReturn to Palm Home and reopen the app after enabling.")
            .setNegativeButton("Cancel",null).setPositiveButton("Enable",(d,i)->{
                prefs.edit().putBoolean("guestNetwork",true).apply();
                syncNetwork();
                message("Guest networking enabled. Reopen the Palm app.");
            }).show();
    }
    private void networkDetails() {
        WORKER.post(()->{
            int[] n=Core.networkDiagnostics();
            String status=n[0]==0?"Disabled":n[1]==1?"Enabled on Wi-Fi":"Waiting for Wi-Fi";
            String detail=status+"\nOpen sockets: "+n[2]+"\nLookups: "+n[3]+"\nConnect calls: "+n[4]
                +"\nBytes sent: "+(n[5]&0xffffffffL)+"\nBytes received: "+(n[6]&0xffffffffL)
                +"\nNet.lib discoveries: "+(n[9]&0xffffffffL)+"\nRejected guest pointers: "+(n[10]&0xffffffffL)
                 +"\nLast error: "+(n[7]==0?"none":String.format("0x%04X at trap 0x%04X",n[7],n[8]))
                +"\n\nTotals since launch. Web Pro needs a compatible Novarra proxy. Use Net Check to test HTTP directly.";
            runOnUiThread(()->{if(!isFinishing())new AlertDialog.Builder(this).setTitle("Palm network diagnostics")
                .setMessage(detail).setPositiveButton("OK",null).show();});
        });
    }
    private void installNetCheck() {
        if(busy || !booted || switchingProfile)return;
        busy=true;updateUi();
        WORKER.post(()->{
            File tmp=null;
            try {
                tmp=File.createTempFile("net-check-",".prc",getCacheDir());
                try(InputStream in=getAssets().open("NetCheck.prc");FileOutputStream out=new FileOutputStream(tmp)) {
                    transfer(in,out,65536);
                }
                new InstallJob(tmp,"NetCheck.prc").run();
            }catch(IOException e){if(tmp!=null)tmp.delete();finishOperation("Install failed",e.getMessage());}
        });
    }
    private void networkControls(Controls m) {
        m.title="Wi-Fi and downloads";
        if(booted) {
            m.action(prefs.getBoolean("guestNetwork",false)?"Disable Palm networking":"Enable Palm networking",this::toggleNetwork);
            m.action("Install Net Check in Palm OS",this::installNetCheck);
            m.action("Palm network diagnostics",this::networkDetails);
        }
        m.action("Android Wi-Fi settings",()->{try{startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));}catch(Exception e){message("Wi-Fi settings unavailable");}});
        m.action("Open PalmDB in Android browser",()->{try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("https://palmdb.net/")));}catch(Exception e){message("No Android browser available");}});
        if(booted)m.action("Download and install PRC / PDB from URL",this::askDownload);
    }
    private void askDownload() {
        EditText input=new EditText(this);input.setSingleLine(true);input.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
        input.setHint("https://example.org/app.prc");
        new AlertDialog.Builder(this).setTitle("Download Palm application").setMessage("Enter a direct PRC or PDB URL. Uses Android networking, not Palm NetLib. HTTPS is required.").setView(input).setNegativeButton("Cancel",null).setPositiveButton("Download",(d,i)->download(input.getText().toString().trim())).show();
    }
    private void download(String address) {
        if(busy||!booted)return;
        busy=true;updateUi();
        new Thread(()->{
            File tmp=null; HttpURLConnection con=null;
            try {
                URL url=new URL(address);
                if(!"https".equalsIgnoreCase(url.getProtocol())||url.getUserInfo()!=null)throw new IOException("HTTPS URL without credentials required");
                tmp=File.createTempFile("palm-download-",".tmp",getCacheDir());
                for(int redirect=0;;redirect++){
                    con=(HttpURLConnection)url.openConnection();con.setInstanceFollowRedirects(false);con.setConnectTimeout(12000);con.setReadTimeout(12000);
                    int code=con.getResponseCode();
                    if(code>=300&&code<400){
                        String next=con.getHeaderField("Location"); con.disconnect();con=null;
                        if(next==null||redirect>=4)throw new IOException("Redirect limit");
                        url=new URL(url,next);
                        if(!"https".equalsIgnoreCase(url.getProtocol())||url.getUserInfo()!=null)throw new IOException("Unsafe redirect");
                        continue;
                    }
                    if(code!=200)throw new IOException("HTTP "+code);
                    if(con.getContentLength()>16*1024*1024)throw new IOException("Download too large");
                    try(InputStream in=con.getInputStream();FileOutputStream out=new FileOutputStream(tmp)){
                        if(transfer(in,out,16L*1024*1024)<78)throw new IOException("Not a Palm database");
                    }
                    break;
                }
                final File downloaded=tmp;tmp=null;
                WORKER.post(()->new InstallJob(downloaded,"Downloaded database").run());
            }catch(Exception e){message("Download failed: "+e.getMessage());runOnUiThread(()->{busy=false;updateUi();});}
            finally{if(con!=null)con.disconnect();if(tmp!=null)tmp.delete();}
        },"Palm download").start();
    }
    private void keyControls(Controls m) {
        m.title="Palm keys";
        String[] labels={"Application 1","Application 2","Application 3","Application 4","Up","Down","Left","Right","Select","Palm power"};
        for(int i=0;i<labels.length;i++){
            final int id=i+1;
            m.action(labels[i],()->pressKey(id));
        }
    }
    private void pressKey(int id) { if(booted) { WORKER.post(()->Core.key(id,true)); WORKER.postDelayed(()->Core.key(id,false),100); } }
    private void appControls(Controls m) {
        m.title="Apps and launchers";
        Intent launcher=new Intent(Intent.ACTION_MAIN); launcher.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> apps=new ArrayList<>(getPackageManager().queryIntentActivities(launcher,0));
        Intent home=new Intent(Intent.ACTION_MAIN); home.addCategory(Intent.CATEGORY_HOME);
        apps.addAll(getPackageManager().queryIntentActivities(home,0));
        HashSet<String> seen=new HashSet<>();
        for(ResolveInfo info:apps) {
            if(info.activityInfo.packageName.equals(getPackageName()))continue;
            if(!seen.add(info.activityInfo.packageName+"/"+info.activityInfo.name))continue;
            Intent i=new Intent(Intent.ACTION_MAIN);
            i.setClassName(info.activityInfo.packageName,info.activityInfo.name);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            m.action(info.loadLabel(getPackageManager()).toString(),()->{
                try {startActivity(i);}catch(Exception e){message("Unable to launch app");}
            });
        }
        java.util.Collections.sort(m.rows,(a,b)->a.label.compareToIgnoreCase(b.label));
        if(seen.isEmpty())m.title="No apps available";
    }
    private void updateBattery(Intent intent) {
        int level=intent.getIntExtra(BatteryManager.EXTRA_LEVEL,-1), scale=intent.getIntExtra(BatteryManager.EXTRA_SCALE,-1);
        int percent=level>=0&&scale>0?Math.min(100,(int)((100L*level)/scale)):-1;
        int voltage=intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE,0);hostBatteryVoltage=voltage;
        boolean plugged=intent.getIntExtra(BatteryManager.EXTRA_PLUGGED,0)!=0;
        hostBattery=percent<0?"Battery unavailable":"Android battery: "+percent+"%"+(plugged?" (plugged in)":"");
        if(batteryBadge!=null)batteryBadge.setText(percent<0?"Android: --%":"Android: "+percent+"%"+(plugged?" • AC":""));
        WORKER.post(()->Core.battery(percent,voltage,plugged));
    }
    private void showBatteryDetails() {
        WORKER.post(()->{
            int[] counts=Core.batteryDiagnostics();
            String detail=hostBattery+(hostBatteryVoltage>0?" ("+hostBatteryVoltage+" mV)":"")+"\n\nGuest calls since launch:\nARM battery API: "+counts[0]+"\n68K battery API: "+counts[1]
                +"\nLauncher dock checks: "+counts[6]+"\nDriver updates: "+counts[2]+"\nHAL battery API: "+counts[3]+"\nBattery V40 API: "+counts[4]
                +"\n\nROM battery driver: "+(counts[5]==1?"Supported (live Android readings)":"Not verified; guest readings unchanged")+".\nThe Palm launcher shows a bolt while connected to power. Unplug USB to see the charge level.";
            runOnUiThread(()->{if(!isFinishing())new AlertDialog.Builder(this).setTitle("Battery diagnostics").setMessage(detail).setPositiveButton("OK",null).show();});
        });
    }
    private File[] externalDirs() { File[] dirs=getExternalFilesDirs(null);return dirs==null?new File[0]:dirs; }
    private boolean cardAvailable() {
        File selected=card;
        if(selected.equals(internalCard))return true;
        for(File dir:externalDirs()) if(dir!=null && selected.equals(new File(dir,externalImageName())) && dir.isDirectory() && dir.canWrite())return true;
        return false;
    }
    private File cardMarker(File image){return romLibrary.marker(image,romSlot,compact,ramMb);}
    private boolean cardMatches() {
        if(!cardAvailable())return false;
        if(card.equals(internalCard))return true;
        File marker=cardMarker(card);
        boolean legacy=!marker.exists()&&!romSlot.isEmpty()&&ramMb==32&&!expandedHeap;
        File source=legacy?romLibrary.marker(card,"",compact,ramMb):marker;
        String id=prefs.getString("cardId","");
        try(FileInputStream in=new FileInputStream(source)) {
            byte[] bytes=new byte[64];int n=in.read(bytes);
            if(!card.isFile()||n!=32||!new String(bytes,0,n,"US-ASCII").equals(id))return false;
            if(legacy)writeCardMarker(card,id);
            return true;
        }catch(IOException e){return false;}
    }
    private void writeCardMarker(File image,String id)throws IOException {
        if(image.equals(internalCard))return;
        try(FileOutputStream out=new FileOutputStream(cardMarker(image))) {
            out.write(id.getBytes("US-ASCII"));out.getFD().sync();
        }
    }
    private List<File> removableDirs() {
        List<File> dirs=new ArrayList<>(); File[] all=externalDirs();
        for(int i=0;i<all.length;i++) if(all[i]!=null && (i>0||Environment.isExternalStorageRemovable()) && all[i].isDirectory() && all[i].canWrite()) dirs.add(all[i]);
        return dirs;
    }
    private void chooseStorage() {
        if(mounted) {message("Eject the Palm card before changing backing storage");return;}
        List<File> files=new ArrayList<>(); List<String> labels=new ArrayList<>();
        files.add(internalCard); labels.add("Internal tablet storage");
        for(File dir:removableDirs()) {files.add(new File(dir,externalImageName()));labels.add("Removable microSD: "+dir.getAbsolutePath());}
        if(files.size()==1)message("No writable removable microSD detected");
        new AlertDialog.Builder(this).setTitle("Card image storage").setItems(labels.toArray(new String[0]),(d,i)->{
            File target=files.get(i); if(target.equals(card))return;
            String detail=card.isFile()?"Copy the saved Palm card to this location. The previous copy is retained as a backup.":target.isFile()?"Use the existing image in this location (new card identity).":"Use this location for a new Palm card image.";
            if(card.isFile() && target.isFile())detail+=" The destination copy will be replaced.";
            new AlertDialog.Builder(this).setTitle("Switch storage?").setMessage(detail).setNegativeButton("Cancel",null).setPositiveButton("Switch",(x,y)->switchStorage(target)).show();
        }).setNegativeButton("Cancel",null).show();
    }
    private void switchStorage(File target) {
        busy=true;updateUi();
        WORKER.post(()->{
            try {
                if(mounted)throw new IOException("Eject card first");
                File source=card;
                String id=prefs.getString("cardId","");
                if(source.isFile()) {
                    if(!cardMatches() && !source.equals(internalCard))throw new IOException("Original microSD identity changed; reconnect the correct card");
                    CardStorage.copyImage(source,target);
                }else id=VirtualCard.newId();
                if(id.isEmpty())id=VirtualCard.newId();
                if(target.isFile())writeCardMarker(target,id);
                card=target; prefs.edit().putString("cardId",id).putString("cardPath",card.getAbsolutePath()).putBoolean("cardInserted",false).commit();
                message("Card storage selected. Insert or create the Palm card.");
            }catch(Exception e){message("Storage switch failed: "+e.getMessage());}
            finally{runOnUiThread(()->{busy=false;updateUi();});}
        });
    }
    private void cardControls(Controls m) {
        m.title=mounted?"SD card inserted":"SD card";
        if(mounted) {
            m.action("Save and eject",this::ejectCard);
            if(!card.equals(internalCard))m.action("Rescue image to internal storage",this::rescueCard);
        }
        else {
            m.action("Card storage",card.equals(internalCard)?"Internal":"microSD",this::chooseStorage);
            if(card.isFile()) m.action("Insert saved card",this::mountCard);
            m.action("Create 64 MB FAT16 card",()->confirmReplace(()->createCard()));
            m.action("Import raw SD image (up to 128 MB)",()->confirmReplace(()->pick(CARD_REQUEST)));
        }
        if(card.isFile()) m.action("Copy PRC / PDB to SD card",mounted?"Eject the card first":"",()->{
            if(mounted){message("Eject the Palm SD card first to safely copy files");return;}
            pick(COPY_APPS);
        });
        if(card.isFile()) m.action("Export card image",()->{
            Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT); i.setType("application/octet-stream"); i.addCategory(Intent.CATEGORY_OPENABLE); i.putExtra(Intent.EXTRA_TITLE,"palm-card.img");
            try {startActivityForResult(i,EXPORT_CARD);}catch(Exception e){message("No file picker available");}
        });
    }
    private void rescueCard() {
        new AlertDialog.Builder(this).setTitle("Rescue mounted card?").setMessage("Save the current Palm card contents from memory to internal storage. This replaces the previous internal image but leaves the external copy alone.").setNegativeButton("Cancel",null).setPositiveButton("Rescue",(d,i)->WORKER.post(()->{
            if(mounted && Core.snapshotCard(internalCard.getAbsolutePath())) {
                card=internalCard;prefs.edit().putString("cardPath",card.getAbsolutePath()).commit();saveOnWorker(false);message("Card rescued to internal storage");
            }else message("Card rescue failed");
        })).show();
    }
    private void confirmReplace(Runnable action) {
        if(!cardAvailable()){message("Selected storage is unavailable; reconnect microSD");return;}
        if(!card.isFile()) {action.run(); return;}
        new AlertDialog.Builder(this).setTitle("Replace saved card?").setMessage("The current card image will be replaced. Export it first if you need its files.").setNegativeButton("Cancel",null).setPositiveButton("Replace",(d,i)->action.run()).show();
    }
    private void createCard() { WORKER.post(()->{ File tmp=new File(card.getParentFile(),compact?"card-compact.new":"card.new"); try { VirtualCard.create(tmp); storeCard(tmp); } catch(Exception e){message("Card creation failed: "+e.getMessage());} finally {tmp.delete();} }); }
    private void storeCard(File tmp) throws IOException {
        if(mounted) throw new IOException("Eject card first");
        long len=tmp.length(); if(len<=0 || len>VirtualCard.MAX_BYTES || len%512!=0) throw new IOException("Image must be a raw 512-byte-sector disk (max 128 MB)");
        if(!cardAvailable())throw new IOException("Selected card storage unavailable");
        CardStorage.copyImage(tmp,card);
        String id=VirtualCard.newId();writeCardMarker(card,id);
        prefs.edit().putString("cardId",id).putBoolean("cardInserted",false).commit();
        mountCardOnWorker();
    }
    private void mountCard() { WORKER.post(this::mountCardOnWorker); }
    private void mountCardOnWorker() {
        if(!booted || mounted) return;
        if(!cardMatches()){message("Selected card image missing or microSD identity changed");return;}
        String id=prefs.getString("cardId",""); if(id.isEmpty()) {id=VirtualCard.newId(); prefs.edit().putString("cardId",id).commit();}
        mounted=Core.mountCard(card.getAbsolutePath(),id); prefs.edit().putBoolean("cardInserted",mounted).commit();
        if(mounted) saveOnWorker(false); message(mounted?"Virtual SD card inserted":"Unable to mount SD card");
    }
    private void ejectCard() { WORKER.post(()->{if(cardMatches() && Core.ejectCard(card.getAbsolutePath())) {mounted=false; prefs.edit().putBoolean("cardInserted",false).commit(); saveOnWorker(false); message("Card ejected");} else message("Card could not be saved; not ejected");}); }
    private boolean appRequest(int request){return request==APP_REQUEST||request==COPY_APPS;}
    private boolean palmFile(String name){String lower=name.toLowerCase(Locale.US);return lower.endsWith(".prc")||lower.endsWith(".pdb");}
    private void pick(int request) {
        boolean modern=Build.VERSION.SDK_INT>=23;
        String[] choices=modern?new String[]{"Android document picker","Browse Downloads / local storage","Browse removable microSD"}
                               :new String[]{"Browse Downloads / local storage","Android document picker","Browse removable microSD"};
        new AlertDialog.Builder(this).setTitle(appRequest(request)?"Choose one or more PRC / PDB files":"Choose a file").setItems(choices,(d,i)->{
            if(i==(modern?1:0)) browse(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),request);
            else if(i==2) {
                List<File> volumes=removableDirs();
                if(volumes.isEmpty()){message("No readable removable microSD found");return;}
                File dir=volumes.get(0);
                // API 19 external app dirs are <volume>/Android/data/<package>/files.
                for(int n=0;n<4 && dir.getParentFile()!=null;n++)dir=dir.getParentFile();
                browse(dir,request);
            } else {Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT); intent.setType("*/*"); intent.addCategory(Intent.CATEGORY_OPENABLE);
                if(appRequest(request))intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true);
                try {startActivityForResult(intent,request);}catch(Exception e){message("No document picker available");}}
        }).show();
    }
    private void browse(File dir,int request) {
        File[] files=dir.listFiles(); List<String> names=new ArrayList<>(); List<File> paths=new ArrayList<>();
        File parent=dir.getParentFile(); if(parent!=null) {names.add(".. (parent)");paths.add(parent);}
        if(files!=null) {Arrays.sort(files,(a,b)->a.getName().compareToIgnoreCase(b.getName())); for(File f:files) {if(!f.isHidden() && (f.isDirectory() || (f.isFile()&&(!appRequest(request)||palmFile(f.getName()))))) {names.add((f.isDirectory()?"▸ ":"")+f.getName());paths.add(f);}}}
        if(files==null) message("Folder cannot be read; try the document picker.");
        AlertDialog.Builder builder=new AlertDialog.Builder(this).setTitle(dir.getAbsolutePath())
            .setItems(names.toArray(new String[0]),(d,i)->{File f=paths.get(i);if(f.isDirectory())browse(f,request);else importFile(Uri.fromFile(f),request);})
            .setNegativeButton("Cancel",null);
        if(appRequest(request))builder.setNeutralButton("Select multiple",(d,i)->selectLocalApps(dir,paths,request));
        builder.show();
    }
    private void selectLocalApps(File dir,List<File> paths,int request){
        List<File> files=new ArrayList<>();List<String> names=new ArrayList<>();
        for(File f:paths)if(f.isFile()&&palmFile(f.getName())){files.add(f);names.add(f.getName());}
        if(files.isEmpty()){message("No PRC or PDB files in this folder");browse(dir,request);return;}
        boolean[] checked=new boolean[files.size()];
        new AlertDialog.Builder(this).setTitle("Select Palm databases")
            .setMultiChoiceItems(names.toArray(new String[0]),checked,(d,i,value)->checked[i]=value)
            .setNegativeButton("Cancel",null).setNeutralButton("Back",(d,i)->browse(dir,request))
            .setPositiveButton(request==COPY_APPS?"Copy":"Install",(d,i)->{
                List<Uri> uris=new ArrayList<>();
                for(int n=0;n<files.size();n++)if(checked[n])uris.add(Uri.fromFile(files.get(n)));
                importApps(uris,request);
            }).show();
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if(result!=RESULT_OK || data==null) return;
        if(appRequest(request)){
            List<Uri> uris=new ArrayList<>();
            ClipData clip=data.getClipData();
            if(clip!=null)for(int i=0;i<clip.getItemCount();i++){Uri uri=clip.getItemAt(i).getUri();if(uri!=null&&!uris.contains(uri))uris.add(uri);}
            if(data.getData()!=null&&!uris.contains(data.getData()))uris.add(data.getData());
            importApps(uris,request);return;
        }
        if(data.getData()==null)return;
        if(request==EXPORT_CARD) {Uri dest=data.getData(); WORKER.post(()->{
            if(!cardMatches() || !Core.saveCard(card.getAbsolutePath())) {message("Card save failed");return;}
            try(InputStream in=new FileInputStream(card);OutputStream out=getContentResolver().openOutputStream(dest)) {
                if(out==null)throw new IOException("Cannot open destination"); transfer(in,out,VirtualCard.MAX_BYTES); message("SD image exported");
            } catch(Exception e){message("Export failed: "+e.getMessage());}
        });} else if(request==ROM_REQUEST||request==APP_REQUEST||request==CARD_REQUEST) importFile(data.getData(),request);
    }
    private void importFile(Uri uri,int request) {
        if(busy||switchingProfile)return;
        if(appRequest(request)){importApps(Arrays.asList(uri),request);return;}
        if(request==CARD_REQUEST && (!booted || mounted)) return;
        if(request==ROM_REQUEST){importRom(uri);return;}
        busy=true; updateUi();
        WORKER.post(()->{
            File tmp=new File(getFilesDir(),"import.tmp");
            try {
                copy(uri,tmp,request==CARD_REQUEST?VirtualCard.MAX_BYTES:16L*1024*1024);
                if(request==CARD_REQUEST) storeCard(tmp);
            }catch(Exception e){message("Import failed: "+e.getMessage());}
            finally{tmp.delete();runOnUiThread(()->{busy=false;updateUi();});}
        });
    }
    private void finishOperation(String title,String detail){
        runOnUiThread(()->{
            busy=false;updateUi();
            if(!destroyed&&!isFinishing())new AlertDialog.Builder(this).setTitle(title)
                .setMessage(detail).setPositiveButton("OK",null).show();
        });
    }
    private void importApps(List<Uri> uris,int request){
        if(busy||switchingProfile||!booted||uris.isEmpty())return;
        if(uris.size()>MAX_BATCH){message("Select at most "+MAX_BATCH+" files at once");return;}
        if(request==COPY_APPS&&(mounted||!cardMatches())){message("Eject the correct Palm SD image first");return;}
        final List<Uri> selected=new ArrayList<>(uris);
        busy=true;updateUi();
        if(request==COPY_APPS)WORKER.post(()->copyAppsToCard(selected));
        else WORKER.post(()->new InstallJob(selected).run());
    }
    // Each failed -7 attempt occurs before any database mutation. Never retry
    // other errors or an already successful import. Yield to the normal tick
    // between attempts, including after returning from the document picker.
    private final class InstallJob implements Runnable {
        final List<Uri> sources;
        final StringBuilder report=new StringBuilder();
        int index=0,attempts=0,successes=0;
        boolean needsReset=false;
        long deadline=0;
        File staged;
        String name;
        InstallJob(List<Uri> sources){this.sources=sources;}
        InstallJob(File file,String name){this.sources=new ArrayList<>();this.staged=file;this.name=name;}
        @Override public void run(){
            if(destroyed){if(staged!=null)staged.delete();return;}
            if(staged==null){
                if(index>=sources.size()){complete();return;}
                Uri uri=sources.get(index++);
                name=selectedName(uri);
                try{
                    staged=File.createTempFile("palm-import-",".tmp",getCacheDir());
                    copy(uri,staged,16L*1024*1024);
                }catch(Exception e){record("Cannot read file: "+e.getMessage());return;}
            }
            if(deadline==0)deadline=SystemClock.uptimeMillis()+30000;
            if(!running){
                if(SystemClock.uptimeMillis()>=deadline){record("Palm OS is paused; reopen PalmOS Android and try again");return;}
                WORKER.postDelayed(this,250);return;
            }
            int code=Core.install(staged.getAbsolutePath());
            attempts++;
            if(InstallResult.retry(code,attempts)&&SystemClock.uptimeMillis()<deadline){
                if(attempts==1)message("Waiting for Palm OS. Return to Palm Home if an app or dialog is open.");
                WORKER.postDelayed(this,750);return;
            }
            if(code>=0){successes++;needsReset|=code==1;}
            record(InstallResult.describe(code));
        }
        void record(String result){
            report.append(name).append(": ").append(result).append('\n');
            if(staged!=null)staged.delete();
            staged=null;attempts=0;deadline=0;
            WORKER.postDelayed(this,100);
        }
        void complete(){
            boolean saved=successes==0||saveOnWorker(false);
            finishOperation("Palm installation — "+successes+" installed",report.toString()
                +(needsReset?"\nChoose Palm system → Soft reset.":"")
                +(saved?"":"\nSession could not be saved; check storage and save manually."));
        }
    }
    private void copyAppsToCard(List<Uri> selected){
        File stagedImage=null,source=null;File target=card;
        try{
            if(mounted||!cardMatches())throw new IOException("Eject the correct Palm SD card first");
            stagedImage=File.createTempFile("palm-sd-import-",".img",target.getParentFile());
            CardStorage.copyImage(target,stagedImage);
            for(Uri uri:selected){
                String name=selectedName(uri);
                if(!palmFile(name))throw new IOException(name+": expected a PRC or PDB file");
                source=File.createTempFile("palm-sd-file-",".tmp",getCacheDir());
                copy(uri,source,16L*1024*1024);
                int code=Core.copyToCard(stagedImage.getAbsolutePath(),source.getAbsolutePath(),name);
                if(code!=0)throw new IOException(name+": "+(code==8?"file already exists; rename it first":code==7?"card full or write denied":code==6?"filename not supported":code==13?"not a supported FAT card":"FAT operation failed (code "+code+")"));
                source.delete();source=null;
            }
            if(mounted||!target.equals(card)||!cardMatches())throw new IOException("Card identity changed; original not modified");
            if(!stagedImage.renameTo(target))throw new IOException("Could not replace card image");
            finishOperation("Copied to SD card",selected.size()+" file(s) copied to /PALM/Launcher. Insert the saved card, then open Palm's card category or FileZ.");
        }catch(Exception e){finishOperation("SD copy failed",e.getMessage()+"\nNo files from this batch committed to the original image.");}
        finally{if(stagedImage!=null)stagedImage.delete();if(source!=null)source.delete();}
    }
    private void confirmReset(boolean warm){
        new AlertDialog.Builder(this).setTitle(warm?"Warm reset Palm OS?":"Soft reset Palm OS?")
            .setMessage(warm?"Restart Palm OS while holding Up during boot to skip startup extensions where supported. Installed apps and databases are retained. Disable or remove UDMH before a normal reset. Unsaved work may be lost.":"Restart Palm OS, not Android. Installed apps, saved databases and SD files are retained. Unsaved work in the current Palm app may be lost.")
            .setNegativeButton("Cancel",null).setPositiveButton("Reset",(d,i)->{
                if(busy||!booted)return;
                busy=true;updateUi();volumeTap.reset();
                message("Saving current session before reset…");
                WORKER.post(()->{
                    Core.releaseInputs();
                    if(!Core.save(state.getAbsolutePath())){finishOperation("Reset cancelled","Could not save Palm RAM. Check available storage first.");return;}
                    if(mounted&&(!cardMatches()||!Core.saveCard(card.getAbsolutePath()))) {
                        if(!Core.backupCard(internalCard.getAbsolutePath()+".recovery")){
                            finishOperation("Reset cancelled","Palm RAM saved. Reconnect microSD or free space for a recovery image.");return;
                        }
                        message("SD backed up privately. Reconnect microSD and save to sync the live card.");
                    }
                    boolean reset=warm?Core.warmReset():Core.softReset();
                    if(reset) {
                        // Re-arm exactly one execution tick even if the old
                        // loop stopped progressing before the reset.
                        WORKER.removeCallbacks(tick);
                        if(resumed&&screenOn&&!switchingProfile&&!destroyed) {
                            running=true;lastFrameAttempt=0;lastCheckpoint=SystemClock.uptimeMillis();
                            Core.refresh();WORKER.post(tick);
                        }
                        message("Guest reset issued; waiting for Palm OS to boot");
                    }else message("Palm OS reset failed");
                    runOnUiThread(()->{busy=false;updateUi();startRunning();syncAudio();});
                });
            }).show();
    }
    private void importRom(Uri uri) {
        final String name=selectedName(uri);
        busy=true;switchingProfile=booted;updateUi();
        WORKER.post(()->{
            File tmp=null;
            boolean closing=false;
            try {
                tmp=File.createTempFile("rom-import-",".tmp",getFilesDir());
                copy(uri,tmp,16L*1024*1024);
                int check=Core.inspectRom(tmp.getAbsolutePath());
                if(check!=0)throw new IOException(check==-4?"Recognized Tungsten E2/FrankenE2 ROM; requires device-specific NAND support":check==-5?"Classic 68K Palm ROM; a separate 68K emulator core is required":"Not a supported rePalm PV ROM");
                if(!booted&&!romLibrary.exists(romSlot)) {
                    // Establish the first guest in the original profile, without overwriting a previous image.
                    if(rom.exists()||!tmp.renameTo(rom))throw new IOException("Cannot store ROM");
                    profilePrefs.edit().putString("romName-"+romSlot,name).commit();
                    runOnUiThread(()->welcome.setText("Starting PalmOS…"));bootGuest();
                }else {
                    // Store a new immutable slot before selecting it; preserve the current ROM and apps.
                    String slot=romLibrary.create(tmp,compact);
                    if(!profilePrefs.edit().putString("romName-"+slot,name).commit())throw new IOException("Cannot store ROM name");
                    running=false;WORKER.removeCallbacks(tick);
                    if(booted&&!saveOnWorker(false))throw new IOException("Current guest could not be saved. New ROM is retained in the library.");
                    selectRomAndClose(slot,compact);closing=true;
                }
            }catch(Exception e){message("ROM import failed: "+e.getMessage());}
            finally {
                if(tmp!=null)tmp.delete();
                if(!closing)runOnUiThread(()->{switchingProfile=false;busy=false;updateUi();startRunning();});
            }
        });
    }
    private void copy(Uri uri,File dest,long limit) throws IOException {
        try(InputStream in=getContentResolver().openInputStream(uri);FileOutputStream out=new FileOutputStream(dest)) {
            if(in==null)throw new IOException("Cannot open file");if(transfer(in,out,limit)==0)throw new IOException("Empty file");
        }catch(IOException e){dest.delete();throw e;}
    }
    private static long transfer(InputStream in,OutputStream out,long limit)throws IOException {
        byte[] b=new byte[32768];int n;long total=0;while((n=in.read(b))!=-1){total+=n;if(total>limit)throw new IOException("File exceeds size limit");out.write(b,0,n);}return total;
    }
    private void startGuest() {busy=true;updateUi();WORKER.post(()->{bootGuest();runOnUiThread(()->{busy=false;updateUi();});});}
    private void bootGuest() {
        boolean wantsCard=prefs.getBoolean("cardInserted",false);
        boolean insert=wantsCard&&cardMatches()&&card.isFile();
        if(wantsCard&&!insert)message("Saved SD image unavailable; reconnect microSD and insert the card manually");
        String cardPath=insert?card.getAbsolutePath():"",cardId=prefs.getString("cardId","");
        int code=expandedHeap?
            Core.startExpandedProfile(rom.getAbsolutePath(),state.getAbsolutePath(),cardPath,cardId,compact,ramMb):
            Core.startMemoryProfile(rom.getAbsolutePath(),state.getAbsolutePath(),cardPath,cardId,compact,ramMb);
        booted=code>=0; mounted=booted&&Core.cardMounted();
        if(booted)Core.performanceMode(performanceProfile.id);
        // Keep the ROM and session for recovery even if the guest fails to start.
        runOnUiThread(()->{updateUi();if(code<0)welcome.setText(code==-8?"Expanded heap unavailable. Choose Palm system → Dynamic heap → Standard.":code==-3?"Restart PalmOS Android to change guest profile":(code==-2||code==-4||code==-5)?"Unsupported ROM — rePalm PV required":"Could not read ROM");else{if(code>0){
            String warning="";
            if((code&16)!=0)warning+="Session file inaccessible. Saving blocked to protect data. ";
            if((code&1)!=0)warning+="Damaged or incompatible session retained. ";
            if((code&8)!=0)warning+="Previous checkpoint restored. ";
            if((code&4)!=0)warning+="Palm OS restarted from audio halt with RAM retained. ";
            if((code&2)!=0)warning+="Check SD image. ";
            message(warning);
        }if(resumed&&screenOn)startRunning();}});
    }
    private void saveGuest(boolean notify) {if(booted)WORKER.post(()->saveOnWorker(notify));}
    private boolean saveOnWorker(boolean notify) {
        if(!booted)return true;
        boolean cardOk=!mounted||(cardMatches()&&Core.saveCard(card.getAbsolutePath()));
        boolean ok=Core.save(state.getAbsolutePath())&&cardOk;
        if(notify||!ok)message(ok?"Session and card saved":"Save failed");
        return ok;
    }
    private void message(String text){runOnUiThread(()->Toast.makeText(this,text,Toast.LENGTH_LONG).show());}
    private void startRunning(){
        if(!booted||!resumed||!screenOn||running||switchingProfile)return;
        running=true;lastFrameAttempt=0;lastCheckpoint=SystemClock.uptimeMillis();
        WORKER.post(()->{
            // A slow guest call may have queued another tick across pause/resume.
            // Coalesce on the worker, after any in-flight tick has returned.
            WORKER.removeCallbacks(tick);
            if(running){Core.resetPerformanceSample();Core.refresh();WORKER.post(tick);}
        });
        syncAudio();
    }
    private void stopRunning(){
        volumeTap.reset();if(!running)return;running=false;WORKER.removeCallbacks(tick);syncAudio();
        if(booted)WORKER.post(()->{Core.releaseInputs();saveOnWorker(false);});
    }
    private void syncAudio(){
        if(booted)WORKER.post(()->Core.audioEnabled(running&&audioWanted));
        if(running&&audioWanted&&!audioThreadRunning){audioThreadRunning=true;new Thread(this::playAudio,"Palm audio").start();}
    }
    private void playAudio(){
        AudioTrack track=null;
        try {
            int min=AudioTrack.getMinBufferSize(44100,AudioFormat.CHANNEL_OUT_STEREO,AudioFormat.ENCODING_PCM_16BIT);
            if(min<=0)throw new IOException("Audio format unsupported");
            track=new AudioTrack(AudioManager.STREAM_MUSIC,44100,AudioFormat.CHANNEL_OUT_STEREO,AudioFormat.ENCODING_PCM_16BIT,Math.max(min,4096),AudioTrack.MODE_STREAM);
            if(track.getState()!=AudioTrack.STATE_INITIALIZED)throw new IOException("AudioTrack init failed");
            track.play();short[] buffer=new short[2048];
            while(running&&audioWanted){int n=Core.takeAudio(buffer);if(n==0){Thread.sleep(8);continue;}int off=0;while(off<n&&running&&audioWanted){int wrote=track.write(buffer,off,n-off);if(wrote<=0)break;off+=wrote;}}
        }catch(Exception e){audioWanted=false;message("Audio unavailable; emulator continues silently");}
        finally{if(track!=null){try{track.pause();track.flush();}catch(Exception ignored){}track.release();}audioThreadRunning=false;runOnUiThread(this::syncAudio);}
    }
    @Override protected void onResume(){super.onResume();syncNetwork();Intent batteryNow=registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));if(batteryNow!=null)updateBattery(batteryNow);resumed=true;screenOn=((PowerManager)getSystemService(POWER_SERVICE)).isScreenOn();updateUi();immersive();startRunning();}
    @Override protected void onPause(){resumed=false;stopRunning();super.onPause();}
    @Override protected void onDestroy(){destroyed=true;if(receiverRegistered)unregisterReceiver(screenEvents);if(mediaReceiverRegistered)unregisterReceiver(mediaEvents);super.onDestroy();}
    @Override public void onBackPressed(){showMenu();}
    @Override public boolean dispatchKeyEvent(KeyEvent e){
        int k=e.getKeyCode();
        if(k==KeyEvent.KEYCODE_MENU && e.getAction()==KeyEvent.ACTION_UP){showMenu();return true;}
        if(booted&&volumeNavigation&&(k==KeyEvent.KEYCODE_VOLUME_UP||k==KeyEvent.KEYCODE_VOLUME_DOWN)){
            int direction=k==KeyEvent.KEYCODE_VOLUME_UP?0:1;
            if(e.getAction()==KeyEvent.ACTION_DOWN)volumeTap.down(direction,e.getRepeatCount());
            else if(e.getAction()==KeyEvent.ACTION_UP && volumeTap.up(direction,e.getEventTime(),e.isCanceled()))WORKER.post(()->Core.tapKey(direction+5));
            return true;
        }
        return super.dispatchKeyEvent(e);
    }
    private final class Display extends View{
        private final Bitmap screen=Bitmap.createBitmap(WIDTH,HEIGHT,Bitmap.Config.ARGB_8888);
        private final Rect viewport=new Rect();private final Paint paint=new Paint();private boolean touching; private Runnable pendingMove;
        Display(){super(MainActivity.this);screen.eraseColor(Color.BLACK);setKeepScreenOn(true);}
        boolean update(int[] pixels,int first,int last){if(first>=0&&first<=last&&last<HEIGHT){screen.setPixels(pixels,first*WIDTH,WIDTH,0,first,WIDTH,last-first+1);invalidate();return true;}return false;}
        @Override protected void onSizeChanged(int w,int h,int oldw,int oldh){float scale=Math.min(w/(float)WIDTH,h/(float)HEIGHT);int sw=Math.round(WIDTH*scale),sh=Math.round(HEIGHT*scale);viewport.set((w-sw)/2,(h-sh)/2,(w+sw)/2,(h+sh)/2);}
        @Override protected void onDraw(Canvas c){c.drawColor(Color.BLACK);c.drawBitmap(screen,null,viewport,paint);}
        @Override public boolean onTouchEvent(MotionEvent e){
            if(!booted||switchingProfile||viewport.width()==0||viewport.height()==0)return false;int a=e.getActionMasked();
            if(a==MotionEvent.ACTION_DOWN){pendingMove=null;touching=viewport.contains((int)e.getX(),(int)e.getY());if(!touching)return false;}
            if(!touching)return false;
            if(a==MotionEvent.ACTION_UP||a==MotionEvent.ACTION_CANCEL){touching=false;WORKER.post(()->Core.pen(0,0,false));if(a==MotionEvent.ACTION_UP)performClick();return true;}
            if(a==MotionEvent.ACTION_DOWN||a==MotionEvent.ACTION_MOVE){final int x=(int)((e.getX()-viewport.left)*WIDTH/viewport.width()),y=(int)((e.getY()-viewport.top)*HEIGHT/viewport.height());if(a==MotionEvent.ACTION_MOVE){
                if(pendingMove!=null)WORKER.removeCallbacks(pendingMove);
                pendingMove=()->Core.pen(x,y,true);WORKER.post(pendingMove);
            } else WORKER.post(()->Core.pen(x,y,true));}return true;
        }
        @Override public boolean performClick(){super.performClick();return true;}
    }
}
