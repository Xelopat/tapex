package ru.readex.reader;

import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.ListView;
import java.util.function.IntConsumer;

/** Let the ListView own scrolling until the user deliberately drags a row left. */
final class SwipeList extends ListView {
    private final int slop;
    private IntConsumer remove;
    private View row;
    private Object item;
    private float startX,startY;
    private boolean swiping;

    SwipeList(android.content.Context host){
        super(host);
        slop=ViewConfiguration.get(host).getScaledTouchSlop();
    }
    void onRemove(IntConsumer action){
        remove=action;
        setOnItemLongClickListener((parent,view,position,id)->{
            action.accept(position);
            return true;
        });
    }
    private void reset(){
        if(row!=null&&swiping){
            row.setTranslationX(0);
            row.setAlpha(1);
            getParent().requestDisallowInterceptTouchEvent(false);
        }
        row=null;
        swiping=false;
        item=null;
    }
    @Override public boolean dispatchTouchEvent(MotionEvent event){
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            reset();
            startX=event.getX();
            startY=event.getY();
            int pos=pointToPosition((int)startX,(int)startY);
            if(pos>=0&&remove!=null){
                row=getChildAt(pos-getFirstVisiblePosition());
                item=getItemAtPosition(pos);
            }
        }
        if(row==null)return super.dispatchTouchEvent(event);
        float dx=startX-event.getX(),dy=Math.abs(event.getY()-startY);
        if(action==MotionEvent.ACTION_CANCEL||event.getPointerCount()!=1){
            boolean consumed=swiping;
            reset();
            return consumed||super.dispatchTouchEvent(event);
        }
        if(!swiping&&action==MotionEvent.ACTION_MOVE){
            if(dx>slop&&dx>dy*1.5f&&event.getEventTime()-event.getDownTime()<ViewConfiguration.getLongPressTimeout()){
                MotionEvent cancel=MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
                getParent().requestDisallowInterceptTouchEvent(true);
                swiping=true;
            }else if(dy>slop||dx< -slop)reset();
        }
        if(!swiping){
            if(action==MotionEvent.ACTION_UP)reset();
            return super.dispatchTouchEvent(event);
        }
        int pos=getPositionForView(row);
        if(pos<0||pos>=getCount()||item!=getItemAtPosition(pos)){reset();return true;}
        float distance=Math.max(0,Math.min(dx,getWidth()*.48f));
        row.setTranslationX(-distance);
        row.setAlpha(1-distance/getWidth());
        if(action==MotionEvent.ACTION_UP){
            boolean commit=dx>getWidth()*.30f&&dx>dy*1.4f;
            reset();
            if(commit)remove.accept(pos);
        }
        return true;
    }
}
