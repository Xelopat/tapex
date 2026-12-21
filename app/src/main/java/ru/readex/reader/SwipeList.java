package ru.readex.reader;

import android.app.AlertDialog;
import android.database.DataSetObserver;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.view.*;
import android.widget.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntFunction;

/** The two collections share one contextual toolbar and the same gestures. */
@android.annotation.SuppressLint("ViewConstructor") // Created in code with its host, never inflated from XML.
final class SwipeList<T> extends ListView {
    @android.annotation.SuppressLint("ViewConstructor") // Created in code with its host, never inflated from XML.
    static final class SelectionBar extends LinearLayout {
        private final View tabs;
        private final TextView count;
        private final ImageButton all,more;
        private SwipeList<?> active;

        SelectionBar(Surface host,LinearLayout content,View tabs,AlertDialog dialog){
            super(host);
            this.tabs=tabs;
            setVisibility(GONE);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(tabs.getPaddingLeft(),tabs.getPaddingTop(),tabs.getPaddingRight(),tabs.getPaddingBottom());
            content.addView(this,content.indexOfChild(tabs)+1);
            button(host,R.drawable.library_close,R.string.clear_selection,v->active.finishSelection());
            count=new TextView(host);
            host.themedText(count,Surface.INK,android.graphics.Typeface.BOLD);
            count.setTextSize(15);
            count.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
            addView(count,new LinearLayout.LayoutParams(0,-2,1));
            all=button(host,R.drawable.library_unchecked,R.string.select_all,v->active.toggleAll());
            more=button(host,R.drawable.library_more,R.string.text_selection_more,v->active.showActions(host,v));
            button(host,R.drawable.library_trash,R.string.delete,v->active.deleteSelection())
                .setColorFilter(host.appearance.danger);
            dialog.setOnKeyListener((d,key,event)->{
                if(key!=KeyEvent.KEYCODE_BACK||active==null)return false;
                if(event.getAction()==KeyEvent.ACTION_UP)active.finishSelection();
                return true;
            });
        }
        private ImageButton button(Surface host,int icon,int label,OnClickListener click){
            ImageButton button=new ImageButton(host,null,android.R.attr.borderlessButtonStyle);
            button.setImageResource(icon);
            button.setContentDescription(host.getString(label));
            button.setTooltipText(button.getContentDescription());
            button.setColorFilter(host.appearance.accent);
            button.setOnClickListener(v->{if(active!=null)click.onClick(v);});
            addView(button,host.dp(48),host.dp(48));
            return button;
        }
        void show(SwipeList<?> list){
            active=list;
            tabs.setVisibility(GONE);
            setVisibility(VISIBLE);
            int n=list.getCheckedItemCount();
            String description=getContext().getString(R.string.files_selected_count,n);
            count.setContentDescription(description);
            count.setText(String.format(getResources().getConfiguration().getLocales().get(0),"%d",n));
            boolean full=n==list.getCount();
            all.setImageResource(full?R.drawable.library_checked:R.drawable.library_unchecked);
            all.setContentDescription(getContext().getString(full?R.string.unselect_all:R.string.select_all));
            all.setTooltipText(all.getContentDescription());
        }
        void hide(){
            active=null;
            setVisibility(GONE);
            tabs.setVisibility(VISIBLE);
        }
    }

    private final int slop,iconSize;
    private final SelectionBar bar;
    private final Drawable trash;
    private final Paint fill=new Paint();
    private final int selectedColor,danger;
    private IntFunction<T> itemAt;
    private Consumer<List<T>> remove;
    private View row;
    private Object item;
    private float startX,startY;
    private boolean swiping,armed;

    SwipeList(Surface host,SelectionBar bar){
        super(host);
        this.bar=bar;
        slop=ViewConfiguration.get(host).getScaledTouchSlop();
        selectedColor=host.appearance.pressed;
        danger=host.appearance.danger;
        iconSize=host.dp(24);
        trash=host.getDrawable(R.drawable.library_trash).mutate();
        trash.setTint(danger);
    }
    void actions(IntFunction<T> itemAt,Consumer<T> open,Consumer<List<T>> remove){
        this.itemAt=itemAt;
        this.remove=remove;
        getAdapter().registerDataSetObserver(new DataSetObserver(){
            // The checked positions refer only to this particular filtered result.
            @Override public void onChanged(){reset();finishSelection();}
        });
        setOnItemLongClickListener((parent,view,position,id)->{
            reset();
            setChoiceMode(CHOICE_MODE_MULTIPLE);
            setItemChecked(position,!isItemChecked(position));
            updateSelection();
            return true;
        });
        setOnItemClickListener((parent,view,position,id)->{
            // ListView toggles checked rows before dispatching this callback.
            if(getChoiceMode()==CHOICE_MODE_MULTIPLE)updateSelection();
            else open.accept(itemAt.apply(position));
        });
    }
    private void updateSelection(){
        if(getCheckedItemCount()==0)finishSelection();
        else bar.show(this);
        invalidate();
    }
    private void toggleAll(){
        if(getCheckedItemCount()==getCount()){finishSelection();return;}
        for(int i=0;i<getCount();i++)setItemChecked(i,true);
        updateSelection();
    }
    private Consumer<List<T>> tag,export;
    void extraActions(Consumer<List<T>> tag,Consumer<List<T>> export){
        this.tag=tag;
        this.export=export;
    }
    private void showActions(Surface host,View anchor){
        PopupMenu menu=new PopupMenu(host.menuContext(),anchor);
        menu.getMenu().add(R.string.batch_tags).setOnMenuItemClickListener(i->{withSelection(tag);return true;});
        menu.getMenu().add(R.string.batch_export).setOnMenuItemClickListener(i->{withSelection(export);return true;});
        menu.show();
    }
    private void deleteSelection(){withSelection(remove);}
    private void withSelection(Consumer<List<T>> action){
        List<T> selected=new ArrayList<>();
        for(int i=0;i<getCount();i++)if(isItemChecked(i))selected.add(itemAt.apply(i));
        if(!selected.isEmpty())action.accept(selected);
    }
    void finishSelection(){
        if(getChoiceMode()==CHOICE_MODE_NONE)return;
        clearChoices();
        setChoiceMode(CHOICE_MODE_NONE);
        bar.hide();
        invalidate();
    }
    @Override protected void dispatchDraw(Canvas canvas){
        if(getCheckedItemCount()>0){
            fill.setColor(selectedColor);
            for(int i=0;i<getChildCount();i++)if(isItemChecked(getFirstVisiblePosition()+i)){
                View child=getChildAt(i);
                canvas.drawRect(0,child.getTop(),getWidth(),child.getBottom(),fill);
            }
        }
        super.dispatchDraw(canvas);
        if(!swiping||row==null)return;
        int distance=Math.round(-row.getTranslationX());
        if(distance<=0)return;
        int save=canvas.save();
        canvas.clipRect(getWidth()-distance,row.getTop(),getWidth(),row.getBottom());
        canvas.drawColor((danger&0xffffff)|(armed?0x32000000:0x16000000));
        int x=getWidth()-Math.min(distance/2,iconSize*3/2),y=(row.getTop()+row.getBottom())/2;
        int half=iconSize/2;
        trash.setBounds(x-half,y-half,x+half,y+half);
        trash.setAlpha(armed?255:190);
        trash.draw(canvas);
        canvas.restoreToCount(save);
    }
    private void reset(){
        if(row!=null&&swiping){
            row.setTranslationX(0);
            row.setAlpha(1);
            if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(false);
            invalidate();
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
            if(pos>=0&&remove!=null&&isEnabled()&&getChoiceMode()==CHOICE_MODE_NONE){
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
        armed=dx>getWidth()*.30f&&dx>dy*1.4f;
        invalidate();
        if(action==MotionEvent.ACTION_UP){
            reset();
            if(armed)remove.accept(Collections.singletonList(itemAt.apply(pos)));
        }
        return true;
    }
}
