package ru.readex.reader;

import android.animation.ValueAnimator;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.*;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.*;
import java.util.*;
import java.util.function.Consumer;

/** Virtualized shelves. Only the positive button changes the saved order. */
@android.annotation.SuppressLint("ViewConstructor") // Created in code with its host, never inflated from XML.
final class ShelfOrderDialog extends ListView {
    private final Surface host;
    private final CoverLoader covers;
    private final CatalogRules rules;
    private final List<Item> books;
    private final BaseAdapter rows=new Rows();
    private Line floating;
    private int origin,slot;
    private float fingerY,offset;
    private long lastFrame;

    static void show(Surface host,List<Book> books,CoverLoader covers,CatalogRules rules,String focusId,Consumer<List<Book>> save){
        List<Item> items=new ArrayList<>();
        for(Book b:books)items.add(new Item(b.identity,b.displayTitle(),byline(host,b),b));
        edit(host,items,covers,rules,focusId,order->{
            List<Book> sorted=new ArrayList<>();
            for(Item item:order)sorted.add(item.cover);
            save.accept(sorted);
        });
    }
    static final class Item {
        final String key,title,detail;
        final Book cover;
        Item(String key,String title,String detail,Book cover){
            this.key=key;this.title=title;this.detail=detail;this.cover=cover;
        }
    }
    static void edit(Surface host,List<Item> books,CoverLoader covers,CatalogRules rules,String focusId,Consumer<List<Item>> save){
        ShelfOrderDialog editor=new ShelfOrderDialog(host,books,covers,rules);
        host.dialog().setTitle(R.string.arrange_shelf).setView(editor)
            .setPositiveButton(R.string.save,(d,w)->save.accept(editor.books))
            .setNegativeButton(R.string.cancel,null).show();
        if(focusId!=null)for(int i=0;i<books.size();i++){
            if(!focusId.equals(books.get(i).key))continue;
            editor.setSelectionFromTop(i,0);
            break;
        }
    }

    static String byline(Surface host,Book book){
        String author=book.author.isEmpty()?book.type():book.author;
        if(book.volume<=0)return author;
        String volume=java.text.NumberFormat.getInstance(host.getResources().getConfiguration().getLocales().get(0)).format(book.volume);
        return host.getString(R.string.volume_number,volume)+" — "+author;
    }

    private ShelfOrderDialog(Surface host,List<Item> books,CoverLoader covers,CatalogRules rules){
        super(host);
        this.host=host;
        this.covers=covers;
        this.rules=rules;
        this.books=new ArrayList<>(books);
        setAdapter(rows);
        setDividerHeight(0);
        setOnItemLongClickListener((parent,view,position,id)->{
            begin(position);
            return true;
        });
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event){
        int action=event.getActionMasked();
        fingerY=event.getY();
        if(action==MotionEvent.ACTION_DOWN){
            int pos=pointToPosition((int)event.getX(),(int)fingerY);
            // Short lists never need scrolling. On long shelves the handle grabs immediately.
            if(pos>=0&&(event.getX()>getWidth()-host.dp(56)||!canScrollList(1)&&!canScrollList(-1)))begin(pos);
        }
        if(floating==null)return super.dispatchTouchEvent(event);
        if(action==MotionEvent.ACTION_MOVE){
            position();
            if(lastFrame==0){
                lastFrame=android.os.SystemClock.uptimeMillis();
                postOnAnimation(scroll);
            }
        }else if(action==MotionEvent.ACTION_UP)finish(true);
        else if(action==MotionEvent.ACTION_CANCEL||action==MotionEvent.ACTION_POINTER_DOWN)finish(false);
        return true;
    }

    private void begin(int position){
        Line row=(Line)getChildAt(position-getFirstVisiblePosition());
        if(row==null||floating!=null)return;
        getParent().requestDisallowInterceptTouchEvent(true);
        origin=slot=position;
        offset=fingerY-row.getTop();
        floating=new Line();
        floating.bind(position);
        GradientDrawable paper=new GradientDrawable();
        paper.setColor(ReadingAppearance.mix(host.appearance.paper,host.appearance.accent,.11f));
        paper.setCornerRadius(host.dp(12));
        floating.setBackground(paper);
        floating.setElevation(host.dp(6));
        floating.measure(MeasureSpec.makeMeasureSpec(row.getWidth(),MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(row.getHeight(),MeasureSpec.EXACTLY));
        floating.layout(row.getLeft(),row.getTop(),row.getRight(),row.getBottom());
        getOverlay().add(floating);
        row.setAlpha(0f);
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
    }

    private final Runnable scroll=new Runnable(){
        public void run(){
            if(floating==null)return;
            int edge=Math.min(host.dp(64),getHeight()/3);
            float speed=fingerY<edge?fingerY-edge:Math.max(0,fingerY-getHeight()+edge);
            if(speed==0||!canScrollList(speed>0?1:-1)){lastFrame=0;return;}
            long now=android.os.SystemClock.uptimeMillis();
            float frame=Math.min(32,Math.max(1,now-lastFrame))/1000f;
            lastFrame=now;
            float fraction=Math.min(1,Math.abs(speed)/Math.max(1,edge));
            scrollListBy((speed>0?1:-1)*Math.max(1,Math.round(frame*host.dp(680)*fraction)));
            position();
            postOnAnimation(this);
        }
    };

    private void position(){
        if(getChildCount()==0)return;
        int height=floating.getHeight();
        float top=Math.max(0,Math.min(fingerY-offset,getHeight()-height));
        floating.setTranslationY(top-floating.getTop());
        int first=getFirstVisiblePosition();
        int target=first+Math.round((top-getChildAt(0).getTop())/height);
        target=Math.max(first,Math.min(target,getLastVisiblePosition()));
        if(target==slot)return;
        move(slot,target);
        slot=target;
        floating.number.setText(String.valueOf(slot+1));
    }

    private void move(int from,int to){
        books.add(to,books.remove(from));
        // Retarget only crossed neighbours. Their old screen positions include any unfinished animation.
        int first=getFirstVisiblePosition();
        Map<Item,Float> tops=new HashMap<>();
        for(int i=0;i<getChildCount();i++){
            Line row=(Line)getChildAt(i);
            tops.put(row.book,row.getY());
        }
        for(int i=0;i<getChildCount();i++){
            int index=first+i;
            if(index<Math.min(from,to)||index>Math.max(from,to))continue;
            Line row=(Line)getChildAt(i);
            row.bind(index);
            if(row.getAlpha()>0)row.slideFrom(tops.getOrDefault(row.book,(float)row.getTop()));
        }
    }

    private void finish(boolean drop){
        if(floating==null)return;
        removeCallbacks(scroll);
        lastFrame=0;
        if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(false);
        float y=floating.getY();
        getOverlay().remove(floating);
        floating=null;
        if(!drop&&slot!=origin){
            books.add(origin,books.remove(slot));
            rows.notifyDataSetChanged();
        }else{
            Line row=(Line)getChildAt(slot-getFirstVisiblePosition());
            if(row!=null){row.setAlpha(1f);row.slideFrom(y);}
        }
    }
    @Override protected void onDetachedFromWindow(){
        finish(false);
        super.onDetachedFromWindow();
    }

    private final class Rows extends BaseAdapter {
        public int getCount(){return books.size();}
        public Item getItem(int position){return books.get(position);}
        public long getItemId(int position){return position;}
        public View getView(int position,View recycled,ViewGroup parent){
            Line line=recycled==null?new Line():(Line)recycled;
            line.bind(position);
            return line;
        }
    }

    private final class Line extends LinearLayout {
        final TextView name,number,author;
        final ImageView cover;
        Item book;
        Line(){
            super(host);
            setGravity(Gravity.CENTER_VERTICAL);
            setOrientation(HORIZONTAL);
            FrameLayout jacket=new FrameLayout(host);
            number=new TextView(host);
            number.setGravity(Gravity.CENTER);
            host.themedText(number,Surface.GREEN,Typeface.BOLD);
            jacket.addView(number,-1,-1);
            cover=new ImageView(host);
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            jacket.addView(cover,-1,-1);
            LayoutParams box=new LayoutParams(host.dp(33),host.dp(46));
            box.setMargins(host.dp(18),0,host.dp(14),0);
            addView(jacket,box);
            LinearLayout labels=new LinearLayout(host);
            labels.setOrientation(VERTICAL);
            name=label(16,Surface.INK,Typeface.BOLD);
            author=label(13,Surface.MUTED,Typeface.NORMAL);
            labels.addView(name);labels.addView(author);
            addView(labels,new LayoutParams(0,-2,1));
            ImageView grip=new ImageView(host);
            grip.setImageResource(R.drawable.selection_grip);
            grip.setScaleType(ImageView.ScaleType.CENTER);
            grip.setColorFilter(host.appearance.muted);
            grip.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(grip,host.dp(56),host.dp(48));
            setMinimumHeight(Math.max(host.dp(68),name.getLineHeight()+author.getLineHeight()+host.dp(20)));
        }
        private TextView label(int size,int role,int style){
            TextView label=new TextView(host);
            label.setTextSize(size);label.setSingleLine();label.setEllipsize(TextUtils.TruncateAt.END);
            host.themedText(label,role,style);
            return label;
        }
        void bind(int index){
            animate().cancel();setTranslationY(0);
            book=books.get(index);
            setAlpha(floating!=null&&floating!=this&&floating.book==book?0f:1f);
            number.setText(String.valueOf(index+1));
            name.setText(book.title);
            author.setText(book.detail);
            if(book.cover!=null)covers.bind(cover,book.cover,rules);
            else {cover.setTag(null);cover.setImageDrawable(null);}
            setContentDescription((index+1)+". "+book.title+", "+author.getText());
        }
        void slideFrom(float top){
            if(!ValueAnimator.areAnimatorsEnabled())return;
            setTranslationY(top-getTop());
            animate().translationY(0).setDuration(125).start();
        }
        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info){
            super.onInitializeAccessibilityNodeInfo(info);
            int i=getPositionForView(this);
            if(i>0)info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.string.shelf_move_up,host.getString(R.string.shelf_move_up)));
            if(i>=0&&i+1<books.size())info.addAction(new AccessibilityNodeInfo.AccessibilityAction(R.string.shelf_move_down,host.getString(R.string.shelf_move_down)));
        }
        @Override public boolean performAccessibilityAction(int action,Bundle args){
            if(action!=R.string.shelf_move_up&&action!=R.string.shelf_move_down)
                return super.performAccessibilityAction(action,args);
            int i=getPositionForView(this),to=i+(action==R.string.shelf_move_up?-1:1);
            if(i<0||to<0||to>=books.size())return false;
            move(i,to);
            smoothScrollToPosition(to);
            announceForAccessibility(books.get(to).title+", "+(to+1));
            return true;
        }
    }
}
