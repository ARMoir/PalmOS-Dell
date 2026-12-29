package com.palmosdell;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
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
import android.os.Environment;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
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
import java.util.HashSet;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MainActivity extends Activity {
    static final int WIDTH=480, HEIGHT=720, ROM_REQUEST=1, APP_REQUEST=2, CARD_REQUEST=3, EXPORT_CARD=4;
    private static final HandlerThread EMULATOR=new HandlerThread("PalmOS emulation");
    static { EMULATOR.start(); }
    private static final Handler WORKER=new Handler(EMULATOR.getLooper());
    private static volatile boolean booted, mounted;
    private volatile boolean running, resumed, screenOn=true, audioWanted=true;
    private volatile boolean audioThreadRunning;
    private final AtomicBoolean frameQueued=new AtomicBoolean();
    private File rom,state,internalCard;
    private volatile File card;
    private final int[] frameBuffer=new int[WIDTH*HEIGHT];
    private boolean fastMode;
    private volatile String hostBattery="Battery unavailable";
    private boolean mediaReceiverRegistered;
    private final BroadcastReceiver mediaEvents=new BroadcastReceiver() {
        @Override public void onReceive(Context context,Intent intent) {
            if(!card.equals(internalCard) && !cardAvailable()) message("microSD unavailable: eject from PalmOS before removing; unsaved changes remain in memory");
        }
    };
    private SharedPreferences prefs;
    private Display display;
    private TextView welcome;
    private Button menu;
    private boolean busy, volumeNavigation=true;
    private boolean receiverRegistered;
    private long lastCheckpoint;
    private final BroadcastReceiver screenEvents=new BroadcastReceiver() {
        @Override public void onReceive(Context context,Intent intent) {
            if(Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) { screenOn=false; stopRunning(); }
            else if(Intent.ACTION_SCREEN_ON.equals(intent.getAction())) { screenOn=true; if(resumed) startRunning(); }
            else if(Intent.ACTION_BATTERY_CHANGED.equals(intent.getAction())) updateBattery(intent);
        }
    };
    private final Runnable tick=new Runnable() {
        public void run() {
            if(!running || !booted) return;
            long begin=SystemClock.uptimeMillis();
            int dirty=Core.stepInto(frameQueued.get()?null:frameBuffer);
            if(dirty>=0 && frameQueued.compareAndSet(false,true)) runOnUiThread(()->{
                try { if(running) display.update(frameBuffer,dirty>>>16,dirty&0xffff); } finally { frameQueued.set(false); }
            });
            // Checkpoint dirty SD contents periodically; guest state saves on pause or request.
            if(begin-lastCheckpoint>=60000) { lastCheckpoint=begin; if(mounted && (!cardMatches() || !Core.saveCard(card.getAbsolutePath()))) message("SD checkpoint failed; reconnect the card and save"); }
            if(running) WORKER.postDelayed(this,Math.max(1,16-(SystemClock.uptimeMillis()-begin)));
        }
    };
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs=getSharedPreferences("palm-settings",MODE_PRIVATE);
        audioWanted=prefs.getBoolean("audio",true); volumeNavigation=prefs.getBoolean("volumeNav",true);
        rom=new File(getFilesDir(),"guest.rom"); state=new File(getFilesDir(),"guest.session");
        internalCard=new File(getFilesDir(),"card.img"); card=new File(prefs.getString("cardPath",internalCard.getAbsolutePath()));
        fastMode=prefs.getBoolean("fastMode",false);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        screenOn=((PowerManager)getSystemService(POWER_SERVICE)).isScreenOn();
        FrameLayout root=new FrameLayout(this); root.setBackgroundColor(Color.BLACK);
        display=new Display(); root.addView(display,new FrameLayout.LayoutParams(-1,-1));
        welcome=new TextView(this); welcome.setTextColor(Color.WHITE); welcome.setTextSize(17); welcome.setGravity(Gravity.CENTER); welcome.setPadding(24,24,24,24);
        welcome.setText("PalmOS Dell\n\nTap the menu to open a rePalm ROM."); root.addView(welcome,new FrameLayout.LayoutParams(-1,-1));
        menu=new Button(this); menu.setText("⋮"); menu.setTextSize(22); menu.setTextColor(Color.WHITE); menu.setBackgroundColor(0x88303942); menu.setPadding(0,0,0,0);
        menu.setContentDescription("PalmOS controls"); FrameLayout.LayoutParams mp=new FrameLayout.LayoutParams(dp(38),dp(38),Gravity.TOP|Gravity.RIGHT); mp.setMargins(0,dp(4),dp(4),0); root.addView(menu,mp);
        menu.setOnClickListener(v->showMenu()); setContentView(root); updateUi(); immersive();
        IntentFilter filter=new IntentFilter(); filter.addAction(Intent.ACTION_SCREEN_OFF); filter.addAction(Intent.ACTION_SCREEN_ON); filter.addAction(Intent.ACTION_BATTERY_CHANGED);
        registerReceiver(screenEvents,filter); receiverRegistered=true;
        IntentFilter media=new IntentFilter(); media.addAction(Intent.ACTION_MEDIA_REMOVED); media.addAction(Intent.ACTION_MEDIA_EJECT); media.addAction(Intent.ACTION_MEDIA_UNMOUNTED); media.addDataScheme("file");
        registerReceiver(mediaEvents,media); mediaReceiverRegistered=true;
        if(rom.isFile() && !booted) startGuest();
    }
    private int dp(int value) { return Math.round(value*getResources().getDisplayMetrics().density); }
    private void updateUi() { welcome.setVisibility(booted?View.GONE:View.VISIBLE); menu.setEnabled(!busy); }
    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY|View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }
    @Override public void onWindowFocusChanged(boolean focused) { super.onWindowFocusChanged(focused); if(focused) immersive(); }
    private void showMenu() {
        if(busy){message("Operation in progress");return;}
        List<String> labels=new ArrayList<>(); List<Runnable> actions=new ArrayList<>();
        if(!booted) add(labels,actions,"Open ROM",()->pick(ROM_REQUEST));
        if(booted) {
            add(labels,actions,"Install PRC / PDB",()->pick(APP_REQUEST));
            add(labels,actions,"Save session",()->saveGuest(true));
            add(labels,actions,"Palm hardware keys",this::showKeys);
            add(labels,actions,audioWanted?"Mute audio":"Enable audio",()->{audioWanted=!audioWanted; prefs.edit().putBoolean("audio",audioWanted).apply(); syncAudio();});
            add(labels,actions,volumeNavigation?"Volume buttons: Palm navigation (change)":"Volume buttons: Android volume (change)",()->{volumeNavigation=!volumeNavigation; prefs.edit().putBoolean("volumeNav",volumeNavigation).apply(); message(volumeNavigation?"Volume buttons now navigate PalmOS":"Volume buttons now control Android audio");});
            add(labels,actions,"SD card / microSD",this::showCardMenu);
            add(labels,actions,fastMode?"Performance: fast (change)":"Performance: balanced (change)",()->{
                fastMode=!fastMode; prefs.edit().putBoolean("fastMode",fastMode).apply();
                final boolean fast=fastMode; WORKER.post(()->Core.performance(fast));
                message(fast?"Fast mode: higher CPU load":"Balanced performance");
            });
        }
        add(labels,actions,"Wi-Fi and downloads",this::showNetworkMenu);
        add(labels,actions,hostBattery,()->message(hostBattery));
        add(labels,actions,"Android apps",this::showAndroidApps);
        add(labels,actions,"Android settings / default Home",()->{ try { startActivity(new Intent(Settings.ACTION_SETTINGS)); } catch(Exception e) { message("Settings unavailable"); } });
        new AlertDialog.Builder(this).setTitle("PalmOS controls").setItems(labels.toArray(new String[0]),(d,i)->actions.get(i).run()).setNegativeButton("Close",null).show();
    }
    private static void add(List<String> labels,List<Runnable> actions,String label,Runnable action) { labels.add(label); actions.add(action); }
    private void showNetworkMenu() {
        ConnectivityManager cm=(ConnectivityManager)getSystemService(CONNECTIVITY_SERVICE);
        NetworkInfo active=cm==null?null:cm.getActiveNetworkInfo();
        String status=active!=null&&active.isConnected()?active.getTypeName()+" connected":"No Android network connection";
        List<String> options=new ArrayList<>(); List<Runnable> actions=new ArrayList<>();
        add(options,actions,"Android Wi-Fi settings",()->{try{startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));}catch(Exception e){message("Wi-Fi settings unavailable");}});
        add(options,actions,"Open PalmDB in Android browser",()->{try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("https://palmdb.net/")));}catch(Exception e){message("No Android browser available");}});
        if(booted)add(options,actions,"Download and install PRC / PDB from URL",this::askDownload);
        add(options,actions,"Guest Web Pro networking not supported",()->message("Palm OS 5 NetLib bridge is not implemented. Downloads use Android Wi-Fi."));
        new AlertDialog.Builder(this).setTitle(status).setItems(options.toArray(new String[0]),(d,i)->actions.get(i).run()).setNegativeButton("Close",null).show();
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
                WORKER.post(()->{
                    try {int code=Core.install(downloaded.getAbsolutePath());message(code>=0?"Palm download installed (code "+code+")":"Download is not installable (code "+code+")");if(code>=0)saveOnWorker(false);}
                    finally {downloaded.delete();runOnUiThread(()->{busy=false;updateUi();});}
                });
            }catch(Exception e){message("Download failed: "+e.getMessage());runOnUiThread(()->{busy=false;updateUi();});}
            finally{if(con!=null)con.disconnect();if(tmp!=null)tmp.delete();}
        },"Palm download").start();
    }
    private void showKeys() {
        String[] labels={"Application 1","Application 2","Application 3","Application 4","Up","Down","Left","Right","Select","Palm power"};
        new AlertDialog.Builder(this).setTitle("Palm hardware keys").setItems(labels,(d,i)->pressKey(i+1)).setNegativeButton("Close",null).show();
    }
    private void pressKey(int id) { if(booted) { WORKER.post(()->Core.key(id,true)); WORKER.postDelayed(()->Core.key(id,false),100); } }
    private void showAndroidApps() {
        Intent launcher=new Intent(Intent.ACTION_MAIN); launcher.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> apps=new ArrayList<>(getPackageManager().queryIntentActivities(launcher,0));
        Intent home=new Intent(Intent.ACTION_MAIN); home.addCategory(Intent.CATEGORY_HOME);
        apps.addAll(getPackageManager().queryIntentActivities(home,0));
        List<String> names=new ArrayList<>(); List<Intent> intents=new ArrayList<>(); HashSet<String> seen=new HashSet<>();
        for(ResolveInfo info:apps) {
            if(info.activityInfo.packageName.equals(getPackageName())) continue;
            Intent i=new Intent(Intent.ACTION_MAIN); i.setClassName(info.activityInfo.packageName,info.activityInfo.name); i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if(seen.add(info.activityInfo.packageName+"/"+info.activityInfo.name)) { names.add(info.loadLabel(getPackageManager()).toString()); intents.add(i); }
        }
        new AlertDialog.Builder(this).setTitle("Android apps and launchers").setItems(names.toArray(new String[0]),(d,i)->{try {startActivity(intents.get(i));}catch(Exception e){message("Unable to launch app");}}).setNegativeButton("Close",null).show();
    }
    private void updateBattery(Intent intent) {
        int level=intent.getIntExtra(BatteryManager.EXTRA_LEVEL,-1), scale=intent.getIntExtra(BatteryManager.EXTRA_SCALE,-1);
        int percent=level>=0&&scale>0?Math.min(100,(int)((100L*level)/scale)):-1;
        int voltage=intent.getIntExtra(BatteryManager.EXTRA_VOLTAGE,0);
        boolean plugged=intent.getIntExtra(BatteryManager.EXTRA_PLUGGED,0)!=0;
        hostBattery=percent<0?"Battery unavailable":"Dell battery: "+percent+"%"+(plugged?" (plugged in)":"");
        WORKER.post(()->Core.battery(percent,voltage,plugged));
    }
    private File[] externalDirs() { File[] dirs=getExternalFilesDirs(null);return dirs==null?new File[0]:dirs; }
    private boolean cardAvailable() {
        File selected=card;
        if(selected.equals(internalCard))return true;
        for(File dir:externalDirs()) if(dir!=null && selected.equals(new File(dir,"palm-card.img")) && dir.isDirectory() && dir.canWrite())return true;
        return false;
    }
    private File cardMarker(File image){return new File(image.getParentFile(),"palm-card.id");}
    private boolean cardMatches() {
        if(!cardAvailable()) return false;
        if(card.equals(internalCard))return true;
        try(FileInputStream in=new FileInputStream(cardMarker(card))) {
            byte[] bytes=new byte[64];int n=in.read(bytes);
            return card.isFile()&&n==32&&new String(bytes,0,n,"US-ASCII").equals(prefs.getString("cardId",""));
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
        for(File dir:removableDirs()) {files.add(new File(dir,"palm-card.img"));labels.add("Removable microSD: "+dir.getAbsolutePath());}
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
    private void showCardMenu() {
        List<String> labels=new ArrayList<>(); List<Runnable> actions=new ArrayList<>();
        if(mounted) {
            add(labels,actions,"Eject card (save changes)",this::ejectCard);
            if(!card.equals(internalCard))add(labels,actions,"Rescue image to internal storage",this::rescueCard);
        }
        else {
            add(labels,actions,"Choose backing storage (internal / microSD)",this::chooseStorage);
            if(card.isFile()) add(labels,actions,"Insert saved card",this::mountCard);
            add(labels,actions,"Create 64 MB FAT16 card",()->confirmReplace(()->createCard()));
            add(labels,actions,"Import raw SD image (up to 128 MB)",()->confirmReplace(()->pick(CARD_REQUEST)));
        }
        if(card.isFile()) add(labels,actions,"Export card image",()->{
            Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT); i.setType("application/octet-stream"); i.addCategory(Intent.CATEGORY_OPENABLE); i.putExtra(Intent.EXTRA_TITLE,"palm-card.img");
            try {startActivityForResult(i,EXPORT_CARD);}catch(Exception e){message("No file picker available");}
        });
        new AlertDialog.Builder(this).setTitle((mounted?"Palm SD inserted":"Palm SD ejected")+" — "+(card.equals(internalCard)?"internal":"microSD")).setItems(labels.toArray(new String[0]),(d,i)->actions.get(i).run()).setNegativeButton("Close",null).show();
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
    private void createCard() { WORKER.post(()->{ File tmp=new File(card.getParentFile(),"card.new"); try { VirtualCard.create(tmp); storeCard(tmp); } catch(Exception e){message("Card creation failed: "+e.getMessage());} finally {tmp.delete();} }); }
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
    private void pick(int request) {
        String[] choices={"Browse Downloads / local storage","Android document picker","Browse removable microSD"};
        new AlertDialog.Builder(this).setTitle("Choose a file").setItems(choices,(d,i)->{
            if(i==0) browse(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),request);
            else if(i==2) {
                List<File> volumes=removableDirs();
                if(volumes.isEmpty()){message("No readable removable microSD found");return;}
                File dir=volumes.get(0);
                // API 19 external app dirs are <volume>/Android/data/<package>/files.
                for(int n=0;n<4 && dir.getParentFile()!=null;n++)dir=dir.getParentFile();
                browse(dir,request);
            } else {Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT); intent.setType("*/*"); intent.addCategory(Intent.CATEGORY_OPENABLE);
                try {startActivityForResult(intent,request);}catch(Exception e){message("No document picker available");}}
        }).show();
    }
    private void browse(File dir,int request) {
        File[] files=dir.listFiles(); List<String> names=new ArrayList<>(); List<File> paths=new ArrayList<>();
        File parent=dir.getParentFile(); if(parent!=null) {names.add(".. (parent)");paths.add(parent);}
        if(files!=null) {Arrays.sort(files,(a,b)->a.getName().compareToIgnoreCase(b.getName())); for(File f:files) {if(!f.isHidden() && (f.isDirectory() || f.isFile())) {names.add((f.isDirectory()?"▸ ":"")+f.getName());paths.add(f);}}}
        if(files==null) message("Folder cannot be read; try the document picker.");
        new AlertDialog.Builder(this).setTitle(dir.getAbsolutePath()).setItems(names.toArray(new String[0]),(d,i)->{File f=paths.get(i);if(f.isDirectory())browse(f,request);else importFile(Uri.fromFile(f),request);}).setNegativeButton("Cancel",null).show();
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if(result!=RESULT_OK || data==null || data.getData()==null) return;
        if(request==EXPORT_CARD) {Uri dest=data.getData(); WORKER.post(()->{
            if(!cardMatches() || !Core.saveCard(card.getAbsolutePath())) {message("Card save failed");return;}
            try(InputStream in=new FileInputStream(card);OutputStream out=getContentResolver().openOutputStream(dest)) {
                if(out==null)throw new IOException("Cannot open destination"); transfer(in,out,VirtualCard.MAX_BYTES); message("SD image exported");
            } catch(Exception e){message("Export failed: "+e.getMessage());}
        });} else if(request==ROM_REQUEST||request==APP_REQUEST||request==CARD_REQUEST) importFile(data.getData(),request);
    }
    private void importFile(Uri uri,int request) {
        if(request==ROM_REQUEST && booted) return;
        if(request==APP_REQUEST && !booted) return;
        if(request==CARD_REQUEST && (!booted || mounted)) return;
        busy=true; updateUi();
        WORKER.post(()->{
            File tmp=new File(getFilesDir(),"import.tmp");
            try {
                copy(uri,tmp,request==CARD_REQUEST?VirtualCard.MAX_BYTES:16L*1024*1024);
                if(request==ROM_REQUEST) { if(!tmp.renameTo(rom))throw new IOException("Cannot store ROM"); bootGuest(); }
                else if(request==CARD_REQUEST) storeCard(tmp);
                else {int code=Core.install(tmp.getAbsolutePath());message(code==0?"Palm application installed":code==1?"Installed; guest reports reset required":"Install failed (code "+code+")"); if(code>=0)saveOnWorker(false);}
            }catch(Exception e){message("Import failed: "+e.getMessage());}
            finally{tmp.delete();runOnUiThread(()->{busy=false;updateUi();});}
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
        int code=Core.startWithCard(rom.getAbsolutePath(),state.getAbsolutePath(),insert?card.getAbsolutePath():"",prefs.getString("cardId",""));
        booted=code>=0; mounted=booted&&Core.cardMounted();
        if(booted)Core.performance(fastMode);
        if(!booted)rom.delete();
        runOnUiThread(()->{updateUi();if(code<0)welcome.setText(code==-2?"Unsupported ROM — rePalm PV required":"Could not read ROM");else{if(code>0)message("Guest session or SD image could not be fully restored");if(resumed&&screenOn)startRunning();}});
    }
    private void saveGuest(boolean notify) {if(booted)WORKER.post(()->saveOnWorker(notify));}
    private void saveOnWorker(boolean notify) {
        if(!booted)return;
        boolean cardOk=!mounted||(cardMatches()&&Core.saveCard(card.getAbsolutePath()));
        boolean ok=cardOk&&Core.save(state.getAbsolutePath());
        if(notify||!ok)message(ok?"Session and card saved":"Save failed");
    }
    private void message(String text){runOnUiThread(()->Toast.makeText(this,text,Toast.LENGTH_LONG).show());}
    private void startRunning(){
        if(!booted||!resumed||!screenOn||running)return;
        running=true;lastCheckpoint=SystemClock.uptimeMillis();WORKER.removeCallbacks(tick);WORKER.post(()->{Core.refresh();WORKER.post(tick);});syncAudio();
    }
    private void stopRunning(){
        if(!running)return;running=false;WORKER.removeCallbacks(tick);syncAudio();
        if(booted)WORKER.post(()->{Core.pen(0,0,false);for(int i=1;i<=10;i++)Core.key(i,false);saveOnWorker(false);});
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
    @Override protected void onResume(){super.onResume();resumed=true;screenOn=((PowerManager)getSystemService(POWER_SERVICE)).isScreenOn();updateUi();immersive();startRunning();}
    @Override protected void onPause(){resumed=false;stopRunning();super.onPause();}
    @Override protected void onDestroy(){if(receiverRegistered)unregisterReceiver(screenEvents);if(mediaReceiverRegistered)unregisterReceiver(mediaEvents);super.onDestroy();}
    @Override public void onBackPressed(){showMenu();}
    @Override public boolean dispatchKeyEvent(KeyEvent e){
        int k=e.getKeyCode();
        if(k==KeyEvent.KEYCODE_MENU && e.getAction()==KeyEvent.ACTION_UP){showMenu();return true;}
        if(booted&&volumeNavigation&&(k==KeyEvent.KEYCODE_VOLUME_UP||k==KeyEvent.KEYCODE_VOLUME_DOWN)){
            int id=k==KeyEvent.KEYCODE_VOLUME_UP?5:6;boolean down=e.getAction()==KeyEvent.ACTION_DOWN;
            if(e.getRepeatCount()==0||!down)WORKER.post(()->Core.key(id,down));return true;
        }
        return super.dispatchKeyEvent(e);
    }
    private final class Display extends View{
        private final Bitmap screen=Bitmap.createBitmap(WIDTH,HEIGHT,Bitmap.Config.ARGB_8888);
        private final Rect viewport=new Rect();private final Paint paint=new Paint();private boolean touching; private Runnable pendingMove;
        Display(){super(MainActivity.this);screen.eraseColor(Color.BLACK);setKeepScreenOn(true);}
        void update(int[] pixels,int first,int last){if(first>=0&&first<=last&&last<HEIGHT){screen.setPixels(pixels,first*WIDTH,WIDTH,0,first,WIDTH,last-first+1);invalidate();}}
        @Override protected void onSizeChanged(int w,int h,int oldw,int oldh){float scale=Math.min(w/(float)WIDTH,h/(float)HEIGHT);int sw=Math.round(WIDTH*scale),sh=Math.round(HEIGHT*scale);viewport.set((w-sw)/2,(h-sh)/2,(w+sw)/2,(h+sh)/2);}
        @Override protected void onDraw(Canvas c){c.drawColor(Color.BLACK);c.drawBitmap(screen,null,viewport,paint);}
        @Override public boolean onTouchEvent(MotionEvent e){
            if(!booted||viewport.width()==0||viewport.height()==0)return false;int a=e.getActionMasked();
            if(a==MotionEvent.ACTION_DOWN){touching=viewport.contains((int)e.getX(),(int)e.getY());if(!touching)return false;}
            if(!touching)return false;
            if(a==MotionEvent.ACTION_UP||a==MotionEvent.ACTION_CANCEL){touching=false;WORKER.post(()->Core.pen(0,0,false));if(a==MotionEvent.ACTION_UP)performClick();return true;}
            if(a==MotionEvent.ACTION_DOWN||a==MotionEvent.ACTION_MOVE){final int x=(int)((e.getX()-viewport.left)*WIDTH/viewport.width()),y=(int)((e.getY()-viewport.top)*HEIGHT/viewport.height());WORKER.post(()->Core.pen(x,y,true));}return true;
        }
        @Override public boolean performClick(){super.performClick();return true;}
    }
}
