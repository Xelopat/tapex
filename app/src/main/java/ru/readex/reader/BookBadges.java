package ru.readex.reader;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

/** Recycled with the row. A late result must never mark a different book. */
@android.annotation.SuppressLint("ViewConstructor") // Created in code with its host, never inflated from XML.
final class BookBadges extends LinearLayout {
    private final TextView demo,copies;
    private Future<?> check;
    private Object bound;
    private static SharedPreferences cache(Context context){
        return context.getSharedPreferences("book-samples-v1",Context.MODE_PRIVATE);
    }
    private static String stamp(Book book){return book.modified+":"+book.size;}
    static void opened(Context context,Book book){
        if(BookSample.supports(book))cache(context).edit().putString(book.identity,"seen:"+stamp(book)).apply();
    }

    // Keep successful opens across detector upgrades. Recheck old negative results.
    static Boolean cached(Context context,Book book,ReadingStatus reading){
        if(!BookSample.supports(book))return false;
        String version=stamp(book);
        String state=cache(context).getString(book.identity,"");
        if(state.equals("seen:"+version)||state.equals("checked3:"+version))return false;
        if(state.equals("demo3:"+version))return true;
        if(state.isEmpty()&&!reading.dates(book.identity).isEmpty()){
            opened(context,book);
            return false;
        }
        return null;
    }

    BookBadges(Surface host,boolean grid){
        super(host);
        setOrientation(grid?VERTICAL:HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        demo=badge(host,grid,true);
        demo.setText(R.string.demo_label);
        copies=badge(host,grid,false);
    }

    private TextView badge(Surface host,boolean grid,boolean red){
        TextView tag=new TextView(host);
        tag.setTextSize(11);
        tag.setSingleLine();
        tag.setGravity(Gravity.CENTER);
        tag.setMinHeight(host.dp(19));
        tag.setPadding(host.dp(6),0,host.dp(6),0);
        host.bindAppearance(tag,a->{
            tag.setTypeface(a.typeface,Typeface.BOLD);
            tag.setTextColor(red?Color.WHITE:a.accent);
            GradientDrawable pill=new GradientDrawable();
            pill.setCornerRadius(host.dp(6));
            pill.setColor(red?0xffb52c32:ReadingAppearance.mix(a.paper,a.accent,.11f));
            tag.setBackground(pill);
        });
        tag.setVisibility(GONE);
        LayoutParams params=new LayoutParams(-2,-2);
        if(grid)params.topMargin=host.dp(3);else params.setMarginEnd(host.dp(5));
        addView(tag,params);
        return tag;
    }

    boolean hasBadge(){return copies.getVisibility()==VISIBLE||demo.getVisibility()==VISIBLE;}

    void reset(){
        if(check!=null)check.cancel(false);
        check=null;
        bound=null;
        demo.setVisibility(GONE);
        copies.setVisibility(GONE);
        copies.setOnClickListener(null);
        copies.setClickable(false);
    }

    void bind(LibraryActivity host,Book book,int count,Runnable manage,ExecutorService worker,CatalogRules rules,ReadingStatus reading){
        reset();
        if(count>1){
            copies.setText(host.getString(R.string.copy_badge,count));
            copies.setVisibility(VISIBLE);
            if(manage!=null){
                copies.setOnClickListener(v->manage.run());
                copies.setFocusable(false);
            }
        }
        Boolean known=cached(host,book,reading);
        if(known!=null){
            demo.setVisibility(known?VISIBLE:GONE);
            return;
        }
        String version=stamp(book);
        SharedPreferences store=cache(host);
        Object token=new Object();
        bound=token;
        check=worker.submit(()->{
            boolean sample;
            try{sample=BookSample.detect(host,book,rules);}
            catch(Exception unavailable){return;}
            host.runOnUiThread(()->{
                if(host.isDestroyed()||bound!=token||store.getString(book.identity,"").equals("seen:"+version))return;
                store.edit().putString(book.identity,(sample?"demo3:":"checked3:")+version).apply();
                demo.setVisibility(sample?VISIBLE:GONE);
            });
        });
    }
}
