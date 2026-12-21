package ru.readex.reader;

import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.view.animation.LinearInterpolator;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.drawable.AnimatedVectorDrawable;
import android.os.PowerManager;
import android.os.Build;
import android.view.Window;
import android.view.WindowManager;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;

import java.time.LocalDate;
import java.util.Random;

// Only the narrow string of lights needs animated paths. Snow moves cached
// sprites as a group, so Android need not rasterize a screen-sized vector.
@android.annotation.SuppressLint("ViewConstructor") // Created in code with its host, never inflated from XML.
final class WinterDecor extends FrameLayout {
    static final String SNOW="winter-snow",LIGHTS="winter-lights";
    private final View content;
    private final Window window;
    private boolean moving,paging,animating,rateRequested,cached;
    private final Runnable idle=this::requestIdleRate;
    private final SharedPreferences preferences;
    private final PowerManager power;
    private final ImageView lights;
    private final FrameLayout snow;
    private AnimatorSet snowfall=new AnimatorSet();
    private final int headerSpace;
    private boolean active,visible,catalog;

    WinterDecor(Surface host,View content){
        super(host);
        this.content=content;
        window=host.getWindow();
        preferences=host.getPreferences(Context.MODE_PRIVATE);
        power=host.getSystemService(PowerManager.class);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        headerSpace=host.dp(12);
        // Keep the moving layer out of the text column and controls.
        snow=new FrameLayout(host){
            @Override protected void dispatchDraw(Canvas canvas){
                int edge=host.dp(10);
                int checkpoint=canvas.save();
                canvas.clipOutRect(edge,0,getWidth()-edge,getHeight());
                super.dispatchDraw(canvas);
                canvas.restoreToCount(checkpoint);
            }
        };
        addView(snow,new LayoutParams(-1,-1));
        lights=new ImageView(host);
        lights.setScaleType(ImageView.ScaleType.FIT_XY);
        addView(lights,new LayoutParams(-1,host.dp(14)));
        host.bindAppearance(snow,a->{
            int color=a.dark?0xffd9efff:0xff5089a3;
            if(color!=tint){tint=color;rebuildSnow();}
        });
        refresh();
    }
    void refresh(){
        LocalDate today=LocalDate.now();
        boolean festive=LibrarySeason.festive(today)&&preferences.getBoolean(LIGHTS,true);
        boolean winter=LibrarySeason.snow(today)&&preferences.getBoolean(SNOW,true);
        snow.setVisibility(winter?VISIBLE:GONE);
        if(winter&&snow.getChildCount()==0)rebuildSnow();
        configure(lights,festive,R.drawable.winter_lights);
        content.setPadding(0,festive?headerSpace:0,0,0);
        setVisibility(festive||winter?VISIBLE:GONE);
        updateMotion();
    }
    private void configure(ImageView layer,boolean show,int resource){
        if(show&&layer.getDrawable()==null)layer.setImageResource(resource);
        layer.setVisibility(show?VISIBLE:GONE);
    }
    void resume(boolean active){
        this.active=active;
        updateMotion();
    }
    @Override public void onVisibilityAggregated(boolean visible){
        super.onVisibilityAggregated(visible);
        // A popup or bottom sheet takes focus but leaves the library visible.
        this.visible=visible;
        updateMotion();
    }
    private final BroadcastReceiver powerChanged=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){updateMotion();}
    };
    @Override protected void onAttachedToWindow(){
        super.onAttachedToWindow();
        getContext().registerReceiver(powerChanged,new IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED));
    }
    @Override protected void onDetachedFromWindow(){
        getContext().unregisterReceiver(powerChanged);
        removeCallbacks(layoutSnow);
        visible=false;
        updateMotion();
        snowfall.cancel();
        super.onDetachedFromWindow();
    }
    void catalog(boolean open){
        catalog=open;
        updateMotion();
    }
    private void updateMotion(){
        boolean run=visible&&active&&!catalog&&ValueAnimator.areAnimatorsEnabled()&&!power.isPowerSaveMode();
        if(animating!=run){
            animating=run;
            interaction();
        }
        if(run&&snow.getVisibility()==VISIBLE&&snow.getChildCount()>0){
            if(snowfall.isPaused())snowfall.resume();
            else if(!snowfall.isStarted())snowfall.start();
        }else if(snowfall.isStarted())snowfall.pause();
        AnimatedVectorDrawable effect=(AnimatedVectorDrawable)lights.getDrawable();
        if(effect==null)return;
        if(run&&lights.getVisibility()==VISIBLE){
            if(!effect.isRunning())effect.start();
        }else if(effect.isRunning())effect.stop();
    }

    // Hint only a seamless idle mode. Scrolling, flings and the reader
    // always use Android's own refresh policy, including Battery Saver.
    void scrolling(boolean moving){
        this.moving=moving;
        interaction();
    }
    void paging(boolean active){
        if(paging==active)return;
        paging=active;
        // The foreground dialog owns input. Its transitions follow system
        // vsync, while the still library underneath can keep its cached layer.
        if(active){
            removeCallbacks(idle);
            releaseRate();
        }else if(animating&&!moving&&Build.VERSION.SDK_INT>=31)postDelayed(idle,320);
    }
    void interaction(){
        removeCallbacks(idle);
        if(cached){
            content.setLayerType(LAYER_TYPE_NONE,null);
            cached=false;
        }
        releaseRate();
        if(animating&&!moving&&!paging&&Build.VERSION.SDK_INT>=31)postDelayed(idle,1600);
    }
    private void releaseRate(){
        if(!rateRequested)return;
        WindowManager.LayoutParams params=window.getAttributes();
        params.preferredRefreshRate=0;
        window.setAttributes(params);
        rateRequested=false;
    }
    private void requestIdleRate(){
        if(Build.VERSION.SDK_INT<31||!animating||moving||paging||getDisplay()==null)return;
        // Reuse static text, book covers and buttons while the snow behind
        // them moves. Drop the layer before any gesture or backgrounding.
        if(content.isHardwareAccelerated()&&content.getLayerType()==LAYER_TYPE_NONE
                &&(long)content.getWidth()*content.getHeight()<=4_000_000L){
            content.setLayerType(LAYER_TYPE_HARDWARE,null);
            cached=true;
        }
        WindowManager.LayoutParams params=window.getAttributes();
        if(params.preferredRefreshRate!=0||params.preferredDisplayModeId!=0)return;
        for(float rate:getDisplay().getMode().getAlternativeRefreshRates()){
            if(Math.abs(rate-30f)<.1f){
                params.preferredRefreshRate=rate;
                window.setAttributes(params);
                rateRequested=true;
                return;
            }
        }
    }

    private int tint;
    private final Runnable layoutSnow=this::rebuildSnow;
    @Override protected void onSizeChanged(int w,int h,int oldW,int oldH){
        super.onSizeChanged(w,h,oldW,oldH);
        // Children added inside layout would miss their first measure pass.
        removeCallbacks(layoutSnow);
        post(layoutSnow);
    }
    private void rebuildSnow(){
        int width=getWidth(),height=getHeight();
        if(width==0||height==0)return;
        if(snow.getVisibility()!=VISIBLE){
            snowfall.cancel();
            snow.removeAllViews();
            return;
        }
        snowfall.cancel();
        snowfall=new AnimatorSet();
        snow.removeAllViews();
        float dp=getResources().getDisplayMetrics().density;
        Random random=new Random(43);
        Drawable icon=getContext().getDrawable(R.drawable.winter_snow).mutate();
        icon.setTint(tint);
        icon.setAlpha(83);
        Paint dot=new Paint(Paint.ANTI_ALIAS_FLAG);
        dot.setColor(tint);
        int margin=Math.round(dp*12);
        // Rasterize a small repeating tile once per depth. Android animates
        // the three translations without walking a tree of individual flakes.
        int period=Math.max(height/2,1);
        for(int depth=0;depth<3;depth++){
            int size=Math.round(dp*(depth==2?9:2.4f+depth));
            int count=depth==2?3:5;
            Bitmap strip=Bitmap.createBitmap(width+margin*2,period,Bitmap.Config.ARGB_8888);
            Canvas canvas=new Canvas(strip);
            dot.setAlpha(43+depth*20);
            for(int i=0;i<count;i++){
                int x=margin+(i%2==0?0:width-size);
                int y=random.nextInt(Math.max(1,period-size));
                if(depth==2){
                    icon.setBounds(x,y,x+size,y+size);
                    icon.draw(canvas);
                }else canvas.drawCircle(x+size*.5f,y+size*.5f,size*.5f,dot);
            }
            BitmapDrawable tile=new BitmapDrawable(getResources(),strip);
            tile.setTileModeY(Shader.TileMode.REPEAT);
            tile.setFilterBitmap(true);
            View layer=new View(getContext());
            layer.setBackground(tile);
            LayoutParams box=new LayoutParams(width+2*margin,height+period);
            box.leftMargin=-margin;
            snow.addView(layer,box);
            layer.setTranslationY(-period);
            ObjectAnimator down=ObjectAnimator.ofFloat(layer,TRANSLATION_Y,-period,0f);
            down.setDuration(Math.max(1000,Math.round(1000*period/(dp*(15+depth*7)))));
            down.setInterpolator(new LinearInterpolator());
            down.setRepeatCount(ValueAnimator.INFINITE);
            ObjectAnimator drift=ObjectAnimator.ofFloat(layer,TRANSLATION_X,0f,dp*(depth==1?-2:2));
            drift.setDuration(5100-depth*1100);
            drift.setRepeatCount(ValueAnimator.INFINITE);
            drift.setRepeatMode(ValueAnimator.REVERSE);
            snowfall.play(down).with(drift);
        }
        updateMotion();
    }
}
