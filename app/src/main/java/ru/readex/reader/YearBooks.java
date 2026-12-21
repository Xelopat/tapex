package ru.readex.reader;

import android.animation.ValueAnimator;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.PowerManager;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// Only three cards are mounted, regardless of library size. The shared bitmap
// and its count still describe individual finished books.
@android.annotation.SuppressLint("ViewConstructor") // Created in code with its host, never inflated from XML.
final class YearBooks extends FrameLayout {
    private final LibraryActivity host;
    private final List<List<Book>> pages=new ArrayList<>();
    private final Row[] rows=new Row[3];
    private static final long AUTO_DELAY_MS=4200,AFTER_TOUCH_MS=6000;
    private final Runnable advance=this::autoAdvance;
    private final int slop;
    private int index;
    private float downX,downY,origin,offset;
    private boolean manual,dragging,holding;
    private ValueAnimator slide;

    YearBooks(LibraryActivity host){
        super(host);
        this.host=host;
        slop=ViewConfiguration.get(host).getScaledTouchSlop();
        setPadding(0,host.dp(8),0,0);
        setMeasureAllChildren(true);
        for(int i=0;i<rows.length;i++){
            rows[i]=new Row();
            addView(rows[i],new LayoutParams(-1,-2,Gravity.CENTER_VERTICAL));
        }
    }
    void bind(Collection<Book> items){
        cancelSlide();
        host.yearPaging(false);
        removeCallbacks(advance);
        List<Book> ordered=new ArrayList<>();
        for(Book item:items)if(item!=null)ordered.add(host.yearBook(item));
        ordered.sort(Comparator.comparingLong((Book b)->b.openedAt).reversed()
            .thenComparing(Book::displayTitle,String.CASE_INSENSITIVE_ORDER));
        Map<String,List<Book>> series=new LinkedHashMap<>();
        for(Book book:ordered){
            String key=book.series.isEmpty()?"book:"+book.identity:"series:"+book.seriesKey();
            series.computeIfAbsent(key,k->new ArrayList<>()).add(book);
        }
        pages.clear();
        pages.addAll(series.values());
        for(List<Book> page:pages)page.sort(Comparator.comparingDouble(b->b.volume>0?b.volume:Double.MAX_VALUE));
        setVisibility(pages.isEmpty()?GONE:VISIBLE);
        if(pages.isEmpty())return;
        manual=holding=false;
        index=0;
        setClickable(pages.size()>1);
        setFocusable(pages.size()>1);
        populate();
        schedule();
    }
    private void populate(){
        for(int i=0;i<rows.length;i++){
            Row row=rows[i];
            row.setImportantForAccessibility(i==1?IMPORTANT_FOR_ACCESSIBILITY_AUTO:IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            if(i==1||pages.size()>1)row.bind(Math.floorMod(index+i-1,pages.size()));
        }
        position(0);
    }
    private boolean motion(){
        return ValueAnimator.areAnimatorsEnabled()&&!host.getSystemService(PowerManager.class).isPowerSaveMode();
    }
    private boolean canAdvance(){
        return !holding&&slide==null&&pages.size()>1&&hasWindowFocus()&&isShown()
            &&motion()&&!isTouchExplorationEnabled();
    }
    private void autoAdvance(){
        if(!canAdvance())return;
        manual=false;
        settle(1);
    }
    private void schedule(){
        removeCallbacks(advance);
        if(canAdvance())postDelayed(advance,manual?AFTER_TOUCH_MS:AUTO_DELAY_MS);
    }
    private boolean isTouchExplorationEnabled(){
        return host.getSystemService(android.view.accessibility.AccessibilityManager.class).isTouchExplorationEnabled();
    }
    @Override public void onWindowFocusChanged(boolean focused){
        super.onWindowFocusChanged(focused);
        if(focused)schedule();
        else{
            holding=false;
            removeCallbacks(advance);
        }
    }
    @Override protected void onDetachedFromWindow(){
        removeCallbacks(advance);
        cancelSlide();
        host.yearPaging(false);
        super.onDetachedFromWindow();
    }
    private void cancelSlide(){
        if(slide!=null){
            slide.removeAllListeners();
            slide.cancel();
            slide=null;
        }
    }
    private void position(float offset){
        this.offset=offset;
        for(int i=0;i<rows.length;i++){
            Row row=rows[i];
            float x=i-1-offset;
            float distance=Math.min(1,Math.abs(x));
            row.setVisibility(distance>=1?INVISIBLE:VISIBLE);
            row.setTranslationX(x*getWidth());
            row.setAlpha(1-distance*.7f);
            float scale=1-.14f*distance;
            row.cover.setScaleX(scale);
            row.cover.setScaleY(scale);
            row.lines.setTranslationX(host.dp(18)*x);
        }
    }
    private void settle(int direction){
        if(pages.size()<2)return;
        cancelSlide();
        removeCallbacks(advance);
        if(!motion()||Math.abs(offset-direction)<.002f){finish(direction);return;}
        host.yearPaging(true);
        slide=ValueAnimator.ofFloat(offset,direction);
        slide.setDuration(manual?240:530);
        slide.setInterpolator(new DecelerateInterpolator(1.45f));
        slide.addUpdateListener(a->position((float)a.getAnimatedValue()));
        slide.addListener(new android.animation.AnimatorListenerAdapter(){
            @Override public void onAnimationEnd(android.animation.Animator animation){
                slide=null;
                finish(direction);
            }
        });
        slide.start();
    }
    private void finish(int direction){
        host.yearPaging(false);
        index=Math.floorMod(index+direction,pages.size());
        if(direction!=0){
            Row old=rows[1-direction];
            rows[1-direction]=rows[1];
            rows[1]=rows[1+direction];
            rows[1+direction]=old;
        }
        populate();
        schedule();
    }
    @Override public boolean performClick(){
        if(pages.size()<2)return false;
        super.performClick();
        manual=true;
        settle(1);
        return true;
    }

    @Override public boolean onTouchEvent(MotionEvent event){
        if(pages.size()<2)return false;
        float dx=event.getX()-downX,dy=event.getY()-downY;
        switch(event.getActionMasked()){
            case MotionEvent.ACTION_DOWN:
                holding=manual=true;
                removeCallbacks(advance);
                cancelSlide();
                host.yearPaging(true);
                origin=offset;dragging=false;
                downX=event.getX();downY=event.getY();break;
            case MotionEvent.ACTION_MOVE:
                if(!dragging&&Math.abs(dx)>slop&&Math.abs(dx)>Math.abs(dy)){
                    dragging=true;
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                if(dragging&&motion())position(Math.max(-1,Math.min(1,origin-dx/getWidth())));
                break;
            case MotionEvent.ACTION_UP:
                holding=false;
                if(dragging||Math.abs(dx)>slop&&Math.abs(dx)>Math.abs(dy)){
                    float target=origin-dx/getWidth();
                    boolean flick=event.getEventTime()-event.getDownTime()<280&&Math.abs(dx)>host.dp(20);
                    settle(flick?(dx<0?1:-1):Math.abs(target)>.24f?(target>0?1:-1):0);
                }else if(Math.hypot(dx,dy)<slop)performClick();
                else settle(0);
                break;
            case MotionEvent.ACTION_CANCEL:holding=false;settle(0);break;
        }
        return true;
    }
    private final class Row extends LinearLayout {
        final TextView name,author,volumes,count;
        final LibraryCoverTile.CoverStack cover;
        final LinearLayout lines;
        List<Book> bound;
        Row(){
            super(YearBooks.this.getContext());
            setGravity(Gravity.CENTER_VERTICAL);
            cover=LibraryCoverTile.CoverStack.forReview(host);
            addView(cover,host.dp(58),host.dp(82));
            lines=new LinearLayout(host);
            lines.setOrientation(VERTICAL);
            lines.setPadding(host.dp(10),0,host.dp(6),0);
            name=label(15,Surface.INK);name.setMaxLines(2);
            author=label(12,Surface.MUTED);
            volumes=label(12,Surface.GREEN);
            lines.addView(name);lines.addView(author);lines.addView(volumes);
            addView(lines,new LinearLayout.LayoutParams(0,-2,1));
            count=label(11,Surface.MUTED);
            count.setPadding(host.dp(7),host.dp(4),host.dp(7),host.dp(4));
            GradientDrawable pill=new GradientDrawable();
            pill.setCornerRadius(host.dp(12));
            pill.setColor(ReadingAppearance.mix(host.appearance.paper,host.appearance.accent,.08f));
            count.setBackground(pill);
            addView(count);
        }
        TextView label(int size,int role){
            TextView t=new TextView(host);
            host.themedText(t,role,role==Surface.INK?Typeface.BOLD:Typeface.NORMAL);
            t.setTextSize(size);t.setMaxLines(1);t.setEllipsize(TextUtils.TruncateAt.END);
            return t;
        }
        void bind(int page){
            List<Book> books=pages.get(page);
            if(bound==books)return;
            bound=books;
            Book first=books.get(0);
            boolean group=books.size()>1;
            name.setText(group?first.series:first.displayTitle());
            author.setText(first.author);
            author.setVisibility(first.author.isEmpty()?GONE:VISIBLE);
            volumes.setVisibility(group?VISIBLE:GONE);
            if(group)volumes.setText(host.getString(R.string.volumes_count,books.size()));
            count.setVisibility(pages.size()>1?VISIBLE:GONE);
            count.setText(host.getString(R.string.number_ratio,page+1,pages.size()));
            host.yearCovers(cover,books);
        }
    }
}
