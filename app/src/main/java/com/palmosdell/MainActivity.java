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
    private File rom,state,card;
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
        }
    };
    private final Runnable tick=new Runnable() {
        public void run() {
            if(!running || !booted) return;
            long begin=SystemClock.uptimeMillis();
            int[] frame=Core.step(!frameQueued.get());
            if(frame!=null && frameQueued.compareAndSet(false,true)) runOnUiThread(()->{
                try { if(running) display.update(frame); } finally { frameQueued.set(false); }
            });
            // Checkpoint dirty SD contents periodically; guest state saves on pause or request.
            if(begin-lastCheckpoint>=60000) { lastCheckpoint=begin; if(mounted) Core.saveCard(card.getAbsolutePath()); }
            if(running) WORKER.postDelayed(this,Math.max(1,16-(SystemClock.uptimeMillis()-begin)));
        }
    };
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs=getSharedPreferences("palm-settings",MODE_PRIVATE);
        audioWanted=prefs.getBoolean("audio",true); volumeNavigation=prefs.getBoolean("volumeNav",true);
        rom=new File(getFilesDir(),"guest.rom"); state=new File(getFilesDir(),"guest.session"); card=new File(getFilesDir(),"card.img");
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
        IntentFilter filter=new IntentFilter(); filter.addAction(Intent.ACTION_SCREEN_OFF); filter.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiver(screenEvents,filter); receiverRegistered=true;
        if(rom.isFile() && !booted) startGuest();
    }
    private int dp(int value) { return Math.round(value*getResources().getDisplayMetrics().density); }
    private void updateUi() { welcome.setVisibility(booted?View.GONE:View.VISIBLE); menu.setEnabled(!busy); }
    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY|View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }
    @Override public void onWindowFocusChanged(boolean focused) { super.onWindowFocusChanged(focused); if(focused) immersive(); }
    private void showMenu() {
        List<String> labels=new ArrayList<>(); List<Runnable> actions=new ArrayList<>();
        if(!booted) add(labels,actions,"Open ROM",()->pick(ROM_REQUEST));
        if(booted) {
            add(labels,actions,"Install PRC / PDB",()->pick(APP_REQUEST));
            add(labels,actions,"Save session",()->saveGuest(true));
            add(labels,actions,"Palm hardware keys",this::showKeys);
            add(labels,actions,audioWanted?"Mute audio":"Enable audio",()->{audioWanted=!audioWanted; prefs.edit().putBoolean("audio",audioWanted).apply(); syncAudio();});
            add(labels,actions,volumeNavigation?"Volume buttons: Palm navigation (change)":"Volume buttons: Android volume (change)",()->{volumeNavigation=!volumeNavigation; prefs.edit().putBoolean("volumeNav",volumeNavigation).apply(); message(volumeNavigation?"Volume buttons now navigate PalmOS":"Volume buttons now control Android audio");});
            add(labels,actions,"Virtual SD card",this::showCardMenu);
        }
        add(labels,actions,"Android apps",this::showAndroidApps);
        add(labels,actions,"Android settings / default Home",()->{ try { startActivity(new Intent(Settings.ACTION_SETTINGS)); } catch(Exception e) { message("Settings unavailable"); } });
        new AlertDialog.Builder(this).setTitle("PalmOS controls").setItems(labels.toArray(new String[0]),(d,i)->actions.get(i).run()).setNegativeButton("Close",null).show();
    }
    private static void add(List<String> labels,List<Runnable> actions,String label,Runnable action) { labels.add(label); actions.add(action); }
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
    private void showCardMenu() {
        List<String> labels=new ArrayList<>(); List<Runnable> actions=new ArrayList<>();
        if(mounted) add(labels,actions,"Eject card (save changes)",this::ejectCard);
        else {
            if(card.isFile()) add(labels,actions,"Insert saved card",this::mountCard);
            add(labels,actions,"Create 64 MB FAT16 card",()->confirmReplace(()->createCard()));
            add(labels,actions,"Import raw SD image (up to 128 MB)",()->confirmReplace(()->pick(CARD_REQUEST)));
        }
        if(card.isFile()) add(labels,actions,"Export card image",()->{
            Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT); i.setType("application/octet-stream"); i.addCategory(Intent.CATEGORY_OPENABLE); i.putExtra(Intent.EXTRA_TITLE,"palm-card.img");
            try {startActivityForResult(i,EXPORT_CARD);}catch(Exception e){message("No file picker available");}
        });
        new AlertDialog.Builder(this).setTitle(mounted?"Virtual SD card inserted":"Virtual SD card ejected").setItems(labels.toArray(new String[0]),(d,i)->actions.get(i).run()).setNegativeButton("Close",null).show();
    }
    private void confirmReplace(Runnable action) {
        if(!card.isFile()) {action.run(); return;}
        new AlertDialog.Builder(this).setTitle("Replace saved card?").setMessage("The current card image will be replaced. Export it first if you need its files.").setNegativeButton("Cancel",null).setPositiveButton("Replace",(d,i)->action.run()).show();
    }
    private void createCard() { WORKER.post(()->{ File tmp=new File(getFilesDir(),"card.new"); try { VirtualCard.create(tmp); storeCard(tmp); } catch(Exception e){message("Card creation failed: "+e.getMessage());} finally {tmp.delete();} }); }
    private void storeCard(File tmp) throws IOException {
        if(mounted) throw new IOException("Eject card first");
        long len=tmp.length(); if(len<=0 || len>VirtualCard.MAX_BYTES || len%512!=0) throw new IOException("Image must be a raw 512-byte-sector disk (max 128 MB)");
        if(!tmp.renameTo(card)) throw new IOException("Unable to store card image");
        prefs.edit().putString("cardId",VirtualCard.newId()).putBoolean("cardInserted",false).commit();
        mountCardOnWorker();
    }
    private void mountCard() { WORKER.post(this::mountCardOnWorker); }
    private void mountCardOnWorker() {
        if(!booted || mounted) return;
        String id=prefs.getString("cardId",""); if(id.isEmpty()) {id=VirtualCard.newId(); prefs.edit().putString("cardId",id).commit();}
        mounted=Core.mountCard(card.getAbsolutePath(),id); prefs.edit().putBoolean("cardInserted",mounted).commit();
        if(mounted) saveOnWorker(false); message(mounted?"Virtual SD card inserted":"Unable to mount SD card");
    }
    private void ejectCard() { WORKER.post(()->{if(Core.ejectCard(card.getAbsolutePath())) {mounted=false; prefs.edit().putBoolean("cardInserted",false).commit(); saveOnWorker(false); message("Card ejected");} else message("Card could not be saved; not ejected");}); }
    private void pick(int request) {
        String[] choices={"Browse Downloads / local storage","Android document picker"};
        new AlertDialog.Builder(this).setTitle("Choose a file").setItems(choices,(d,i)->{
            if(i==0) browse(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),request);
            else {Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT); intent.setType("*/*"); intent.addCategory(Intent.CATEGORY_OPENABLE);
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
            if(!Core.saveCard(card.getAbsolutePath())) {message("Card save failed");return;}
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
        boolean insert=prefs.getBoolean("cardInserted",false)&&card.isFile();
        int code=Core.startWithCard(rom.getAbsolutePath(),state.getAbsolutePath(),insert?card.getAbsolutePath():"",prefs.getString("cardId",""));
        booted=code>=0; mounted=booted&&Core.cardMounted();
        if(!booted)rom.delete();
        runOnUiThread(()->{updateUi();if(code<0)welcome.setText(code==-2?"Unsupported ROM — rePalm PV required":"Could not read ROM");else{if(code>0)message("Guest session or SD image could not be fully restored");if(resumed&&screenOn)startRunning();}});
    }
    private void saveGuest(boolean notify) {if(booted)WORKER.post(()->saveOnWorker(notify));}
    private void saveOnWorker(boolean notify) {
        if(!booted)return;
        boolean ok=Core.saveCard(card.getAbsolutePath())&&Core.save(state.getAbsolutePath());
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
    @Override protected void onDestroy(){if(receiverRegistered)unregisterReceiver(screenEvents);super.onDestroy();}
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
        private final Rect viewport=new Rect();private final Paint paint=new Paint();private boolean touching;
        Display(){super(MainActivity.this);screen.eraseColor(Color.BLACK);setKeepScreenOn(true);}
        void update(int[] pixels){if(pixels.length==WIDTH*HEIGHT){screen.setPixels(pixels,0,WIDTH,0,0,WIDTH,HEIGHT);invalidate();}}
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
