package org.mio.wide;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.PixelCopy;
import android.view.View;
import android.view.WindowManager;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class Bench extends Activity {
    static { System.loadLibrary("widebench"); }
    static native void load(String path);
    static native String next(int index);
    final ExecutorService worker = Executors.newSingleThreadExecutor();
    final Handler main = new Handler(Looper.getMainLooper());
    final Bitmap sample = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888);
    Bar bar;
    int index;
    String text = "";
    int marker;
    long start, computed, received, submitted;
    final class Bar extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        Bar() { super(Bench.this); }
        @Override protected void onDraw(Canvas c) {
            c.drawColor(Color.rgb(245,247,251));
            p.setColor(Color.rgb(26,34,47));
            p.setTextSize(42);
            c.drawText("Mio  ·  零键联想",40,125,p);
            p.setTextSize(31);
            c.drawText("第 " + index + " 次上屏",40,195,p);
            p.setColor(Color.WHITE);
            c.drawRoundRect(32,260,getWidth()-32,430,22,22,p);
            p.setColor(Color.rgb(21,81,106));
            p.setTextSize(38);
            c.drawText(text,55,355,p);
            // This marker and the candidates must be submitted in the same draw.
            p.setColor(marker);
            c.drawRect(48,390,72,414,p);
        }
    }
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        bar=new Bar();
        setContentView(bar);
        worker.execute(()->{
            long t=System.nanoTime();
            load(getFilesDir().getAbsolutePath());
            Log.i("MioWide","load_us "+(System.nanoTime()-t)/1000);
            main.postDelayed(this::issue,500);
        });
    }
    void issue() {
        if(isDestroyed())return;
        if(index>=650) {
            Log.i("MioWide","done");
            finish();
            return;
        }
        final int ix=index;
        start=System.nanoTime();
        worker.execute(()->{
            String result=next(ix);
            computed=System.nanoTime();
            main.post(()->show(result));
        });
    }
    void show(String result) {
        received=System.nanoTime();
        if(isDestroyed())return;
        text=result;
        marker=Color.rgb(20+((index*97)%213),20+((index*47)%209),119);
        bar.getViewTreeObserver().registerFrameCommitCallback(()->{
            submitted=System.nanoTime();
            int[] xy=new int[2];
            bar.getLocationInWindow(xy);
            Rect rect=new Rect(xy[0]+56,xy[1]+398,xy[0]+60,xy[1]+402);
            PixelCopy.request(getWindow(),rect,sample,this::copied,main);
        });
        bar.invalidate();
    }
    void copied(int result) {
        long end=System.nanoTime();
        boolean ok=result==PixelCopy.SUCCESS && sample.getPixel(1,1)==marker;
        Log.i("MioWide","sample "+index+" "+(text.isEmpty()?0:1)+" "+(computed-start)/1000
            +" "+(received-start)/1000+" "+(submitted-start)/1000+" "+(end-start)/1000+" "+(ok?1:0));
        index++;
        // Vary the phase relative to vsync. Only one outstanding request.
        main.postDelayed(this::issue,(index*7)%19);
    }
    @Override public void onDestroy(){
        worker.shutdown();
        super.onDestroy();
    }
}
