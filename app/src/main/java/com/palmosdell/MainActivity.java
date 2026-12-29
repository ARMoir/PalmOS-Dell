package com.palmosdell;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MainActivity extends Activity {
    static final int WIDTH=480, HEIGHT=720, ROM_REQUEST=1, APP_REQUEST=2;
    private static final HandlerThread EMULATOR = new HandlerThread("PalmOS emulation");
    static { EMULATOR.start(); }
    private static final Handler WORKER = new Handler(EMULATOR.getLooper());
    private static volatile boolean booted;
    private volatile boolean resumed;
    private final AtomicBoolean frameQueued=new AtomicBoolean();
    private File rom, state;
    private TextView status;
    private Button open, install, save;
    private Display display;
    private final Runnable tick=new Runnable() {
        public void run() {
            if(!resumed || !booted) return;
            int[] frame=Core.tick();
            if(frame!=null && frameQueued.compareAndSet(false,true)) runOnUiThread(() -> {
                try { if(resumed) display.update(frame); } finally { frameQueued.set(false); }
            });
            WORKER.postDelayed(this, 12);
        }
    };
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        rom=new File(getFilesDir(),"guest.rom"); state=new File(getFilesDir(),"guest.session");
        LinearLayout root=new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xff151a20);
        status=new TextView(this); status.setTextColor(Color.WHITE); status.setPadding(12,8,12,8);
        status.setText("PalmOS Dell — select a rePalm PV ROM"); root.addView(status);
        display=new Display(); root.addView(display,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout controls=new LinearLayout(this); root.addView(controls);
        open=button(controls,"Open ROM",v->pick(ROM_REQUEST));
        install=button(controls,"Install PRC",v->pick(APP_REQUEST));
        save=button(controls,"Save",v->saveGuest(true));
        LinearLayout keys=new LinearLayout(this); root.addView(keys);
        key(keys,"1",1); key(keys,"2",2); key(keys,"3",3); key(keys,"4",4); key(keys,"▲",5); key(keys,"▼",6); key(keys,"OK",9); key(keys,"Power",10);
        setContentView(root); updateControls();
        if(rom.isFile() && !booted) startGuest();
    }
    private Button button(LinearLayout row,String label,View.OnClickListener click) {
        Button b=new Button(this); b.setText(label); b.setTextSize(14); b.setAllCaps(false);
        b.setMinWidth(0); b.setMinimumWidth(0); b.setPadding(0,0,0,0);
        b.setOnClickListener(click); row.addView(b,new LinearLayout.LayoutParams(0,-2,1)); return b;
    }
    private void key(LinearLayout row,String title,int id) {
        Button b=button(row,title,v->{}); b.setTextSize(12);
        b.setOnTouchListener((v,event)-> {
            if(!booted) return false;
            int action=event.getActionMasked();
            if(action==MotionEvent.ACTION_DOWN || action==MotionEvent.ACTION_UP || action==MotionEvent.ACTION_CANCEL) {
                boolean down=action==MotionEvent.ACTION_DOWN;
                WORKER.post(()->Core.key(id,down));
                if(action==MotionEvent.ACTION_UP) v.performClick();
                return true;
            }
            return true;
        });
    }
    private void updateControls() {
        open.setEnabled(!booted); install.setEnabled(booted); save.setEnabled(booted);
        if(booted) status.setText("PalmOS Dell — 480 × 720 · rePalm PV");
    }
    private void pick(int request) {
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT); intent.setType("*/*"); intent.addCategory(Intent.CATEGORY_OPENABLE);
        try { startActivityForResult(intent,request); }
        catch(android.content.ActivityNotFoundException ex) { message("No document picker available. Install a local file manager."); }
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if(result!=RESULT_OK || data==null || data.getData()==null || (request!=ROM_REQUEST && request!=APP_REQUEST)) return;
        final Uri uri=data.getData();
        if(request==ROM_REQUEST) {
            if(booted) return;
            open.setEnabled(false); status.setText("Importing ROM…");
            WORKER.post(()-> {
                try {
                    File tmp=new File(getFilesDir(),"import.tmp"); copy(uri,tmp);
                    if(!tmp.renameTo(rom)) { tmp.delete(); throw new IOException("Cannot store ROM"); }
                    bootGuest();
                } catch(Exception e) { runOnUiThread(()->{ updateControls(); status.setText("ROM import failed: "+e.getMessage()); }); }
            });
        } else {
            WORKER.post(()-> {
                File tmp=new File(getFilesDir(),"install.tmp");
                try {
                    copy(uri,tmp); int code=Core.install(tmp.getAbsolutePath());
                    message(code==0 ? "Palm application installed" : code==1 ? "Installed; guest reports reset required" : "Install failed (Palm installer code "+code+")");
                    if(code>=0) saveGuest(false);
                } catch(Exception e) { message("Import failed: "+e.getMessage()); }
                finally { tmp.delete(); }
            });
        }
    }
    private void copy(Uri uri,File dest) throws IOException {
        try(InputStream source=getContentResolver().openInputStream(uri); FileOutputStream out=new FileOutputStream(dest)) {
            if(source==null) throw new IOException("Cannot open document");
            byte[] bytes=new byte[32768]; int n; long total=0;
            while((n=source.read(bytes))!=-1) { total+=n; if(total>16L*1024*1024) throw new IOException("16 MB import limit exceeded"); out.write(bytes,0,n); }
            if(total==0) throw new IOException("Empty file");
        } catch(IOException e) { dest.delete(); throw e; }
    }
    private void startGuest() { open.setEnabled(false); WORKER.post(this::bootGuest); }
    private void bootGuest() {
        int code=Core.start(rom.getAbsolutePath(),state.getAbsolutePath()); booted=code>=0;
        if(!booted) rom.delete();
        if(booted && resumed) { WORKER.removeCallbacks(tick); WORKER.post(tick); }
        runOnUiThread(()->{
            updateControls();
            if(code<0) status.setText(code==-2 ? "Unsupported ROM — rePalm paravirtualized ROM required" : "Could not read ROM");
            else if(code==1) message("Saved session could not be restored; guest reset or fresh boot");
        });
    }
    private void saveGuest(boolean notify) {
        if(!booted) return;
        WORKER.post(()->{ boolean ok=Core.save(state.getAbsolutePath()); if(notify || !ok) message(ok?"Session saved":"Session save failed"); });
    }
    private void message(String text) { runOnUiThread(()->Toast.makeText(this,text,Toast.LENGTH_LONG).show()); }
    @Override protected void onResume() {
        super.onResume(); resumed=true; updateControls(); WORKER.removeCallbacks(tick); WORKER.post(tick);
    }
    @Override protected void onPause() {
        resumed=false; WORKER.removeCallbacks(tick);
        if(booted) { WORKER.post(()->Core.pen(0,0,false)); saveGuest(false); }
        super.onPause();
    }
    private final class Display extends View {
        private final Bitmap screen=Bitmap.createBitmap(WIDTH,HEIGHT,Bitmap.Config.ARGB_8888);
        private final Rect viewport=new Rect(); private final Paint paint=new Paint();
        private boolean touching;
        Display() { super(MainActivity.this); screen.eraseColor(Color.BLACK); setKeepScreenOn(true); }
        void update(int[] pixels) { if(pixels.length==WIDTH*HEIGHT) { screen.setPixels(pixels,0,WIDTH,0,0,WIDTH,HEIGHT); invalidate(); } }
        @Override protected void onSizeChanged(int w,int h,int oldw,int oldh) {
            float scale=Math.min(w/(float)WIDTH,h/(float)HEIGHT);
            int sw=Math.round(WIDTH*scale), sh=Math.round(HEIGHT*scale);
            viewport.set((w-sw)/2,(h-sh)/2,(w+sw)/2,(h+sh)/2);
        }
        @Override protected void onDraw(Canvas canvas) { canvas.drawColor(Color.BLACK); canvas.drawBitmap(screen,null,viewport,paint); }
        @Override public boolean onTouchEvent(MotionEvent e) {
            if(!booted || viewport.width()==0 || viewport.height()==0) return false;
            int a=e.getActionMasked();
            if(a==MotionEvent.ACTION_DOWN) { touching=viewport.contains((int)e.getX(),(int)e.getY()); if(!touching) return false; }
            if(!touching) return false;
            if(a==MotionEvent.ACTION_UP || a==MotionEvent.ACTION_CANCEL) { touching=false; WORKER.post(()->Core.pen(0,0,false)); if(a==MotionEvent.ACTION_UP) performClick(); return true; }
            if(a==MotionEvent.ACTION_DOWN || a==MotionEvent.ACTION_MOVE) {
                final int x=(int)((e.getX()-viewport.left)*WIDTH/viewport.width()), y=(int)((e.getY()-viewport.top)*HEIGHT/viewport.height());
                WORKER.post(()->Core.pen(x,y,true));
            }
            return true;
        }
        @Override public boolean performClick() { super.performClick(); return true; }
    }
}
