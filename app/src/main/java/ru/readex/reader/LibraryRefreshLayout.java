package ru.readex.reader;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.graphics.drawable.GradientDrawable;
import android.content.res.ColorStateList;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ListView;

import java.util.function.BooleanSupplier;

@android.annotation.SuppressLint("ViewConstructor") // Created in code with its host, never inflated from XML.
final class LibraryRefreshLayout extends FrameLayout {
    private static final float PULL_RESISTANCE=.42f,TRIGGER_FRACTION=.33f;
    private static final long MIN_REFRESH_VISIBLE_MS=420;
    private final ListView books;
    private final FrameLayout indicator;
    private final ImageView arrow;
    private final BooleanSupplier canRefresh;
    private final Runnable refresh;
    private final int touchSlop,maxFingerTravel,indicatorSize,indicatorInset;
    private float downX,downY,trigger;
    private ObjectAnimator spin;
    private final Runnable hideRefresh=this::hideRefreshIndicator;
    private long refreshStarted;
    private int indicatorMessage;
    private int pointer=-1;
    private boolean dragging,refreshing,refreshRequested,signaled;

    LibraryRefreshLayout(Surface host,ListView books,FrameLayout empty,BooleanSupplier canRefresh,Runnable refresh){
        super(host);
        this.books=books;
        this.canRefresh=canRefresh;
        this.refresh=refresh;
        for(View target:new View[]{books,empty})
            androidx.core.view.ViewCompat.addAccessibilityAction(target,host.getString(R.string.refresh_library),
                (view,args)->performClick());
        touchSlop=ViewConfiguration.get(host).getScaledTouchSlop();
        maxFingerTravel=host.dp(248);
        indicatorSize=host.dp(40);
        indicatorInset=host.dp(12);

        FrameLayout content=new FrameLayout(host);
        content.addView(books,new FrameLayout.LayoutParams(-1,-1));
        content.addView(empty,new FrameLayout.LayoutParams(-1,-1));
        addView(content,new FrameLayout.LayoutParams(-1,-1));

        indicator=new FrameLayout(host);
        GradientDrawable background=new GradientDrawable();
        background.setShape(GradientDrawable.OVAL);
        indicator.setBackground(background);
        indicator.setElevation(host.dp(3));
        indicator.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        indicator.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        host.bindAppearance(indicator,a->background.setColor(a.control));
        arrow=new ImageView(host);
        arrow.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        arrow.setImageResource(R.drawable.library_refresh);
        host.bindAppearance(arrow,a->arrow.setImageTintList(ColorStateList.valueOf(a.accent)));
        indicator.addView(arrow,new FrameLayout.LayoutParams(host.dp(24),host.dp(24),Gravity.CENTER));
        addView(indicator,new FrameLayout.LayoutParams(indicatorSize,indicatorSize,Gravity.TOP|Gravity.CENTER_HORIZONTAL));
        indicator.setVisibility(INVISIBLE);
    }

    void setRefreshing(boolean running){
        if(refreshRequested==running)return;
        refreshRequested=running;
        removeCallbacks(hideRefresh);
        if(!running){
            long remaining=MIN_REFRESH_VISIBLE_MS-(SystemClock.uptimeMillis()-refreshStarted);
            if(refreshing&&isShown()&&remaining>0)postDelayed(hideRefresh,remaining);
            else hideRefreshIndicator();
            return;
        }
        refreshing=true;
        refreshStarted=SystemClock.uptimeMillis();
        move(0);
        startSpin();
    }

    private void hideRefreshIndicator(){
        refreshing=false;
        stopSpin();
        move(0);
    }

    private void startSpin(){
        if(spin!=null||!isAttachedToWindow()||!ValueAnimator.areAnimatorsEnabled())return;
        float angle=arrow.getRotation();
        spin=ObjectAnimator.ofFloat(arrow,View.ROTATION,angle,angle+360f);
        spin.setDuration(750);
        spin.setInterpolator(new LinearInterpolator());
        spin.setRepeatCount(ValueAnimator.INFINITE);
        spin.start();
    }

    private void stopSpin(){
        if(spin!=null){spin.cancel();spin=null;}
    }

    @Override protected void onAttachedToWindow(){
        super.onAttachedToWindow();
        if(refreshing)startSpin();
    }

    @Override protected void onDetachedFromWindow(){
        removeCallbacks(hideRefresh);
        if(!refreshRequested)hideRefreshIndicator();
        stopSpin();
        super.onDetachedFromWindow();
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event){
        switch(event.getActionMasked()){
            case MotionEvent.ACTION_DOWN:
                if(refreshing&&!refreshRequested){
                    removeCallbacks(hideRefresh);
                    hideRefreshIndicator();
                }
                dragging=false;
                signaled=false;
                pointer=!refreshing&&canRefresh.getAsBoolean()&&!books.canScrollVertically(-1)?event.getPointerId(0):-1;
                trigger=Math.min(maxFingerTravel,Math.max(touchSlop*2f,getHeight()*TRIGGER_FRACTION))*PULL_RESISTANCE;
                downX=event.getX();downY=event.getY();
                break;
            case MotionEvent.ACTION_MOVE:
                int index=event.findPointerIndex(pointer);
                if(index<0||!canRefresh.getAsBoolean())break;
                float dx=Math.abs(event.getX(index)-downX),dy=event.getY(index)-downY;
                if(dy< -touchSlop||dx>touchSlop&&dx>dy){pointer=-1;break;}
                if(dy>touchSlop&&dy>dx*1.5f){
                    dragging=true;
                    drag(dy);
                    return true;
                }
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                pointer=-1;
                break;
        }
        return false;
    }

    @Override public boolean performClick(){
        if(refreshing||!canRefresh.getAsBoolean())return false;
        super.performClick();
        refresh.run();
        return true;
    }

    @Override public boolean onTouchEvent(MotionEvent event){
        if(!dragging)return super.onTouchEvent(event);
        int action=event.getActionMasked(),index=event.findPointerIndex(pointer);
        if(action==MotionEvent.ACTION_MOVE&&index>=0){
            if(!refreshing)drag(event.getY(index)-downY);
        }else if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL||
            action==MotionEvent.ACTION_POINTER_DOWN||index<0){
            boolean submit=!refreshing&&action==MotionEvent.ACTION_UP&&index>=0&&
                dragDistance(event.getY(index)-downY)>=trigger&&canRefresh.getAsBoolean();
            dragging=false;pointer=-1;
            if(submit)performClick();
            if(!refreshing)move(0);
        }
        return true;
    }

    private void drag(float dy){
        float offset=dragDistance(dy);
        if(offset>=trigger&&!signaled&&canRefresh.getAsBoolean()){
            signaled=true;
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        }
        move(offset);
    }

    private float dragDistance(float dy){
        return Math.max(0,Math.min(trigger*1.3f,(dy-touchSlop)*PULL_RESISTANCE));
    }

    private void move(float offset){
        float progress=refreshing?1f:Math.min(1f,offset/Math.max(1f,trigger));
        indicator.setVisibility(progress>0?VISIBLE:INVISIBLE);
        indicator.setTranslationY(-indicatorSize+(indicatorSize+indicatorInset)*progress);
        indicator.setAlpha(.4f+.6f*progress);
        if(!refreshing)arrow.setRotation(300f*progress);
        int message=refreshing?R.string.refreshing:progress>=1f?R.string.release_to_refresh:R.string.pull_to_refresh;
        if(indicatorMessage!=message){
            indicatorMessage=message;
            indicator.setContentDescription(getContext().getString(message));
        }
    }
}
