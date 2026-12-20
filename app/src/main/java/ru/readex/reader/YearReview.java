package ru.readex.reader;

import android.app.Dialog;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;

final class YearReview {
    private static final class Totals {
        long ms;
        int days;
        boolean incomplete;
        final Map<String,Book> finished=new HashMap<>();
    }

    private final LibraryActivity host;
    private final Dialog dialog;
    private final ExecutorService worker;
    private final SharedPreferences preferences;
    private final TreeMap<Integer,Totals> totals=new TreeMap<>();
    private final TextView message,title;
    private final LinearLayout body,bar;
    private final Button previous,next,action;
    private YearCard card;
    private YearBooks carousel;
    private int year;
    private boolean busy;

    static void show(LibraryActivity host,ReadingStatus status,Map<String,Book> books,ExecutorService worker){
        YearReview review=new YearReview(host,worker);
        ReadingBackup.annualReading(host,result->{
            if(!review.visible())return;
            try{
                review.load(new JSONObject(result==null?"":result),status.backup(),books);
            }catch(JSONException failure){
                review.message.setText(R.string.year_error);
            }
        });
    }

    private YearReview(LibraryActivity host,ExecutorService worker){
        this.host=host;
        this.worker=worker;
        preferences=host.getPreferences(0);
        dialog=new Dialog(host);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCanceledOnTouchOutside(true);
        ScrollView scroll=new ScrollView(host);
        body=new LinearLayout(host);
        body.setOrientation(LinearLayout.VERTICAL);
        int edge=host.dp(14);
        body.setPadding(edge,edge/2,edge,edge);
        scroll.addView(body);
        bar=new LinearLayout(host);bar.setGravity(Gravity.CENTER_VERTICAL);
        title=label(R.string.year_review,17);
        host.themedText(title,Surface.INK,Typeface.BOLD);
        title.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        title.setPadding(host.dp(3),0,0,0);
        bar.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        previous=icon("‹",R.string.year_previous,()->select(totals.lowerKey(year)));
        next=icon("›",R.string.year_next,()->select(totals.higherKey(year)));
        previous.setVisibility(View.GONE);next.setVisibility(View.GONE);
        icon("×",R.string.close,dialog::dismiss);
        body.addView(bar,new LinearLayout.LayoutParams(-1,host.dp(48)));
        message=label(R.string.year_loading,13);
        message.setPadding(0,host.dp(10),0,host.dp(10));
        body.addView(message,-1,-2);
        action=host.button("",true,v->activate());
        action.setVisibility(View.GONE);
        body.addView(action,-1,host.dp(48));
        dialog.setContentView(scroll);
        GradientDrawable panel=new GradientDrawable();
        panel.setColor(host.appearance.paper);panel.setCornerRadius(host.dp(20));
        dialog.getWindow().setBackgroundDrawable(panel);
        dialog.show();
        int width=Math.min(380,host.getResources().getConfiguration().screenWidthDp-24);
        dialog.getWindow().setLayout(host.dp(width),-2);
    }

    private boolean visible(){return dialog.isShowing()&&!host.isDestroyed()&&!host.isFinishing();}
    private Button icon(String text,int description,Runnable click){
        Button b=host.button(text,false,v->click.run());
        b.setBackground(null);b.setTextSize(24);b.setMinWidth(0);b.setPadding(0,0,0,0);
        b.setContentDescription(host.getString(description));bar.addView(b,host.dp(42),host.dp(44));
        return b;
    }
    private TextView label(int text,int size){
        TextView value=new TextView(host);
        value.setText(text);value.setTextSize(size);value.setGravity(Gravity.CENTER);
        host.themedText(value,Surface.MUTED,Typeface.NORMAL);
        return value;
    }
    private void finish(int year,Book book,String id){
        String volume=book==null?"file:"+id:LibraryActivity.volumeKey(book);
        totals.computeIfAbsent(year,y->new Totals()).finished.putIfAbsent(volume,book);
    }
    private void load(JSONObject years,JSONObject statuses,Map<String,Book> books) throws JSONException {
        LocalDate today=LocalDate.now();
        for(Iterator<String> it=years.keys();it.hasNext();){
            String key=it.next();
            JSONObject data=years.getJSONObject(key);
            Totals item=new Totals();
            item.ms=data.getLong("ms");item.days=data.getInt("days");item.incomplete=data.optBoolean("incomplete");
            totals.put(Integer.parseInt(key),item);
        }
        // Collapse copies and rereads of the same volume within each year.
        for(Iterator<String> it=statuses.keys();it.hasNext();){
            String key=it.next();
            if(key.startsWith(ReadingStatus.DATES)){
                String id=key.substring(ReadingStatus.DATES.length());
                for(ReadingDates.Period period:ReadingDates.periods(statuses.getString(key))){
                    if(period.end!=null&&!period.end.isAfter(today))
                        finish(period.end.getYear(),books.get(id),id);
                    else if(period.finished&&period.end==null)finish(2026,books.get(id),id);
                }
            }else{
                // Pre-calendar versions shipped in 2026. Preserve their completed
                // statuses without writing a fictitious day into reading history.
                String id;
                if(key.startsWith(ReadingStatus.PROGRESS)&&statuses.optInt(key)==100)
                    id=key.substring(ReadingStatus.PROGRESS.length());
                else if(key.startsWith(ReadingStatus.READ)&&statuses.optBoolean(key))
                    id=key.substring(ReadingStatus.READ.length());
                else continue;
                if(!statuses.has(ReadingStatus.DATES+id)&&books.containsKey(id))finish(2026,books.get(id),id);
            }
        }
        if(totals.isEmpty()){message.setText(R.string.year_empty);return;}
        card=new YearCard(host);
        GradientDrawable shape=new GradientDrawable();shape.setColor(host.appearance.paper);shape.setCornerRadius(host.dp(10));
        card.setBackground(shape);card.setClipToOutline(true);
        body.addView(card.preview(host,true),1,new LinearLayout.LayoutParams(-1,-2));
        if(totals.size()>1){previous.setVisibility(View.VISIBLE);next.setVisibility(View.VISIBLE);}
        message.setVisibility(View.GONE);
        carousel=new YearBooks(host);
        body.addView(carousel,2,new LinearLayout.LayoutParams(-1,-2));
        ((LinearLayout.LayoutParams)action.getLayoutParams()).topMargin=host.dp(10);
        action.setVisibility(View.VISIBLE);
        int gift=LibrarySeason.giftYear(today);
        select(totals.containsKey(gift)&&!unwrapped(gift)?gift:totals.lastKey());
    }
    private boolean unwrapped(int at){return preferences.getBoolean("year-open-"+at,false);}
    private void select(Integer at){
        if(at==null||busy)return;
        year=at;
        renderCard();
        carousel.bind(card.wrapped()?java.util.Collections.emptyList():totals.get(year).finished.values());
    }
    private void renderCard(){
        Totals item=totals.get(year);
        long minutes=item.ms/60000;
        String time=item.ms==0?"—":minutes==0?host.getString(R.string.year_short):
            minutes<60?host.getString(R.string.year_minutes,minutes):
                host.getString(R.string.year_hours,minutes/60,minutes%60);
        boolean gift=year==LibrarySeason.giftYear(LocalDate.now())&&!unwrapped(year);
        String days=item.days==0?"—":item.days+(item.incomplete?"+":"");
        card.render(year,time,days,item.finished.size(),gift);
        String description=host.getString(R.string.year_heading)+" "+year+", "+
            host.getString(R.string.year_time)+" "+time+", "+host.getString(R.string.year_days)+" "+days+
            ", "+host.getString(R.string.year_books)+" "+item.finished.size();
        card.setTag(description);
        updateControls();
    }
    private void updateControls(){
        previous.setEnabled(!busy&&totals.lowerKey(year)!=null);
        next.setEnabled(!busy&&totals.higherKey(year)!=null);
        action.setEnabled(!busy);
        action.setText(card.wrapped()?R.string.year_unwrap:R.string.year_share);
        card.setEnabled(!busy);
        if(card.wrapped())card.setOnClickListener(v->activate());
        else card.onChange(this::renderCard);
        card.setContentDescription(card.wrapped()?host.getString(R.string.year_unwrap)+" "+year:
            card.getTag()+", "+card.designName()+". "+host.getString(R.string.year_switch));
    }
    private void activate(){
        if(busy)return;
        busy=true;
        updateControls();
        if(card.wrapped()){
            card.reveal(()->{
                preferences.edit().putBoolean("year-open-"+year,true).apply();
                busy=false;
                carousel.bind(totals.get(year).finished.values());
                updateControls();
                card.announceForAccessibility(card.getContentDescription());
            });
            return;
        }
        Bitmap image=card.image();
        int sharedYear=year;
        worker.execute(()->{
            try{
                BookShare.Transfer share=BookShare.shareCard(host,image,sharedYear);
                host.runOnUiThread(()->{
                    busy=false;
                    if(!visible()){share.discard(host);return;}
                    updateControls();
                    share.choose(host,R.string.year_share);
                });
            }catch(IOException|SecurityException failure){
                host.runOnUiThread(()->{
                    if(!visible())return;
                    busy=false;
                    updateControls();
                    Toast.makeText(host,R.string.prepare_share_failed,Toast.LENGTH_SHORT).show();
                });
            }
        });
    }
}
