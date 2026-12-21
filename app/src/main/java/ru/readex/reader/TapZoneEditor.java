package ru.readex.reader;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import org.json.JSONObject;

@android.annotation.SuppressLint("ViewConstructor") // Created in code with its host, never inflated from XML.
final class TapZoneEditor extends LinearLayout {
    static final int MIN_WIDTH=15, MAX_TOTAL=80, MAX_WIDTH=MAX_TOTAL-MIN_WIDTH, MIN_HAND=10;
    private final SeekBar firstBar,secondBar;
    private final TextView leftValue,rightValue,hint;
    private final View shade;
    private final ZoneSlider slider;
    private final JSONObject settings,defaults;
    private final Runnable changed;
    private int first,second;
    private String scheme;

    TapZoneEditor(Surface surface,JSONObject settings,JSONObject defaults,Runnable changed){
        super(surface);
        this.settings=settings;
        this.defaults=defaults;
        this.changed=changed;
        setOrientation(VERTICAL);
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        setPadding(0,0,0,surface.dp(8));
        shade=new View(surface){
            private final Paint paint=new Paint();
            @Override protected void onDraw(Canvas canvas){
                float a=firstX(getWidth()),b=secondX(getWidth());
                paint.setColor(surface.appearance.accent);
                paint.setAlpha(42);
                if(oneHand()){
                    canvas.drawRect(Math.min(a,b),0,Math.max(a,b),getHeight(),paint);
                    paint.setAlpha(72);
                    canvas.drawRect(rightHand()?a:0,0,rightHand()?getWidth():a,getHeight(),paint);
                }else{
                    canvas.drawRect(0,0,a,getHeight(),paint);
                    canvas.drawRect(b,0,getWidth(),getHeight(),paint);
                }
            }
        };
        shade.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        shade.setVisibility(INVISIBLE);
        slider=new ZoneSlider(surface);
        firstBar=accessibleHandle(surface,true);
        secondBar=accessibleHandle(surface,false);
        addView(slider,new LayoutParams(-1,surface.dp(56)));
        LinearLayout values=new LinearLayout(surface);
        values.setPadding(surface.dp(18),0,surface.dp(18),0);
        leftValue=new TextView(surface);
        rightValue=new TextView(surface);
        rightValue.setGravity(Gravity.END);
        for(TextView value:new TextView[]{leftValue,rightValue}){
            surface.themedText(value,Surface.MUTED,android.graphics.Typeface.NORMAL);
            values.addView(value,new LayoutParams(0,-2,1));
        }
        addView(values,new LayoutParams(-1,-2));
        hint=new TextView(surface);
        surface.themedText(hint,Surface.MUTED,android.graphics.Typeface.NORMAL);
        hint.setPadding(surface.dp(18),surface.dp(12),surface.dp(18),0);
        addView(hint,new LayoutParams(-1,-2));
        setScheme(settings.optString("tapZones"));
    }

    // The painted thumbs share the overlay coordinates. Keep Android range controls
    // for keyboard/TalkBack without letting theme-specific thumb offsets shift them.
    private SeekBar accessibleHandle(Surface surface,boolean primary){
        SeekBar bar=new SeekBar(surface);
        bar.setProgressDrawable(null);
        bar.setThumb(null);
        bar.setBackground(null);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            @Override public void onProgressChanged(SeekBar bar,int progress,boolean fromUser){
                if(fromUser)moveWidth(primary,progress);
            }
            @Override public void onStartTrackingTouch(SeekBar bar){}
            @Override public void onStopTrackingTouch(SeekBar bar){}
        });
        slider.addView(bar,new FrameLayout.LayoutParams(surface.dp(36),-1));
        return bar;
    }

    View overlay(){return shade;}
    private String firstKey(){return oneHand()?"tapZoneNextWidth":"tapZoneLeftWidth";}
    private String secondKey(){return oneHand()?"tapZonePreviousWidth":"tapZoneRightWidth";}
    private boolean rightHand(){return "right".equals(scheme);}
    private boolean oneHand(){return rightHand()||"left".equals(scheme);}
    private int minimum(){return oneHand()?MIN_HAND:MIN_WIDTH;}
    private float firstX(int width){return width*(rightHand()?100-first:first)/100f;}
    private float secondX(int width){
        int boundary=oneHand()?first+second:100-second;
        return width*(rightHand()?100-boundary:boundary)/100f;
    }
    boolean isDefault(){return first==defaults.optInt(firstKey())&&second==defaults.optInt(secondKey());}
    void reset(){setWidths(defaults.optInt(firstKey()),defaults.optInt(secondKey()));}

    @Override public void onWindowFocusChanged(boolean hasWindowFocus){
        super.onWindowFocusChanged(hasWindowFocus);
        if(!hasWindowFocus&&slider!=null)slider.endDrag();
    }

    private int clamp(int width){return Math.max(minimum(),Math.min(MAX_TOTAL-minimum(),width));}
    private void setWidths(int a,int b){
        first=clamp(a);
        second=Math.min(clamp(b),MAX_TOTAL-first);
        try{settings.put(firstKey(),first).put(secondKey(),second);}
        catch(org.json.JSONException e){throw new IllegalArgumentException(e);}
        refreshWidths();
        changed.run();
    }
    private void moveWidth(boolean primary,int width){
        width=clamp(width);
        if(primary)setWidths(width,Math.min(second,MAX_TOTAL-width));
        else setWidths(Math.min(first,MAX_TOTAL-width),width);
    }
    void setScheme(String scheme){
        this.scheme=scheme;
        first=clamp(settings.optInt(firstKey(),defaults.optInt(firstKey())));
        second=Math.min(clamp(settings.optInt(secondKey(),defaults.optInt(secondKey()))),MAX_TOTAL-first);
        firstBar.setContentDescription(getResources().getString(oneHand()?R.string.tap_zone_next:R.string.tap_zone_left));
        secondBar.setContentDescription(getResources().getString(oneHand()?R.string.tap_zone_previous:R.string.tap_zone_right));
        for(SeekBar bar:new SeekBar[]{firstBar,secondBar}){
            bar.setMin(minimum());
            bar.setMax(MAX_TOTAL-minimum());
        }
        hint.setText(oneHand()?R.string.tap_zone_hand_hint:R.string.tap_zone_standard_hint);
        refreshWidths();
    }
    private void refreshWidths(){
        firstBar.setProgress(first);
        secondBar.setProgress(second);
        String a=first+"%",b=second+"%";
        if(oneHand()){
            a=getResources().getString(R.string.tap_zone_forward_label)+" "+a;
            b=getResources().getString(R.string.tap_zone_back_label)+" "+b;
        }
        leftValue.setText(rightHand()?b:a);
        rightValue.setText(rightHand()?a:b);
        slider.invalidate();
        shade.invalidate();
    }

    private final class ZoneSlider extends FrameLayout {
        private final Surface surface;
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int touchSlop;
        private int pointer=-1;
        private float downX,grabOffset;
        private boolean moveFirst,dragging;

        ZoneSlider(Surface surface){
            super(surface);
            this.surface=surface;
            touchSlop=ViewConfiguration.get(surface).getScaledTouchSlop();
            setWillNotDraw(false);
            setClipChildren(false);
        }

        @Override protected void onDraw(Canvas canvas){
            float a=firstX(getWidth()),b=secondX(getWidth()),y=getHeight()/2f;
            firstBar.setX(a-firstBar.getWidth()/2f);
            secondBar.setX(b-secondBar.getWidth()/2f);
            float start=surface.dp(18),end=getWidth()-start;
            paint.setStrokeWidth(surface.dp(3));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(surface.appearance.line);
            canvas.drawLine(start,y,end,y,paint);
            paint.setColor(surface.appearance.accent);
            if(oneHand()){
                canvas.drawLine(rightHand()?end:start,y,a,y,paint);
                paint.setAlpha(120);
                canvas.drawLine(a,y,b,y,paint);
                paint.setAlpha(255);
            }else{
                canvas.drawLine(start,y,a,y,paint);
                canvas.drawLine(b,y,end,y,paint);
            }
            canvas.drawCircle(a,y,surface.dp(7),paint);
            canvas.drawCircle(b,y,surface.dp(7),paint);
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent event){return true;}

        @Override public boolean onTouchEvent(MotionEvent event){
            int action=event.getActionMasked();
            if(action==MotionEvent.ACTION_DOWN){
                pointer=event.getPointerId(0);
                downX=event.getX();
                float leftX=firstX(getWidth()),rightX=secondX(getWidth());
                moveFirst=Math.abs(downX-leftX)<=Math.abs(downX-rightX);
                float offset=downX-(moveFirst?leftX:rightX);
                grabOffset=Math.abs(offset)<=surface.dp(24)?offset:0;
                dragging=false;
                return true;
            }
            if(action==MotionEvent.ACTION_CANCEL||action==MotionEvent.ACTION_POINTER_DOWN){
                endDrag();
                return true;
            }
            int index=event.findPointerIndex(pointer);
            if(index<0){
                endDrag();
                return true;
            }
            float x=event.getX(index);
            if(action==MotionEvent.ACTION_MOVE){
                if(!dragging&&Math.abs(x-downX)>touchSlop){
                    dragging=true;
                    getParent().requestDisallowInterceptTouchEvent(true);
                    shade.setVisibility(VISIBLE);
                }
                if(dragging)moveTo(x);
            }else if(action==MotionEvent.ACTION_UP||
                action==MotionEvent.ACTION_POINTER_UP&&event.getActionIndex()==index){
                if(dragging||grabOffset==0)moveTo(x);
                if(!dragging)performClick();
                endDrag();
            }
            return true;
        }

        private void moveTo(float x){
            if(getWidth()==0)return;
            int percent=Math.round((x-grabOffset)*100/getWidth());
            if(!oneHand()){moveWidth(moveFirst,moveFirst?percent:100-percent);return;}
            int fromEdge=rightHand()?100-percent:percent;
            if(moveFirst){
                int inner=clamp(fromEdge);
                setWidths(inner,Math.max(MIN_HAND,first+second-inner));
            }else{
                int total=Math.min(MAX_TOTAL,Math.max(2*MIN_HAND,fromEdge));
                int inner=Math.min(first,total-MIN_HAND);
                setWidths(inner,total-inner);
            }
        }

        private void endDrag(){
            shade.setVisibility(INVISIBLE);
            pointer=-1;
            dragging=false;
        }

        @Override public boolean performClick(){return super.performClick();}
    }
}
