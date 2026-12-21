package ru.readex.reader;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.os.Process;
import android.os.SystemClock;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

/** The dialog owns the entire lifetime of this search. No work is scheduled on launch. */
final class TextSearchDialog {
    private static final class Result {
        final Book book;
        final BookTextSearch.Hit hit;
        Result(Book book,BookTextSearch.Hit hit){this.book=book;this.hit=hit;}
    }
    private final LibraryActivity host;
    private final String phrase;
    private final List<Book> books;
    private final List<Result> found=new ArrayList<>();
    private final AlertDialog dialog;
    private final TextView status;
    private final Button action;
    private final ProgressBar progress;
    private final BaseAdapter adapter;
    private Thread worker;
    private int index,skipped;

    TextSearchDialog(LibraryActivity host,String phrase,List<Book> books,BiConsumer<Book,BookTextSearch.Hit> open){
        this.host=host;
        this.phrase=phrase;
        this.books=books;
        LinearLayout form=new LinearLayout(host);
        form.setOrientation(LinearLayout.VERTICAL);
        dialog=host.dialog().setView(form).create();
        LinearLayout header=new LinearLayout(host);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(host.dp(20),host.dp(8),host.dp(6),0);
        TextView heading=text(18,Surface.INK,Typeface.BOLD);
        heading.setText(host.getString(R.string.text_search_title,phrase));
        heading.setMaxLines(2);
        heading.setEllipsize(android.text.TextUtils.TruncateAt.END);
        header.addView(heading,new LinearLayout.LayoutParams(0,-2,1));
        header.addView(host.iconButton(R.drawable.library_close,host.getString(R.string.close),dialog::dismiss),
            host.dp(48),host.dp(48));
        form.addView(header);
        progress=new ProgressBar(host,null,android.R.attr.progressBarStyleHorizontal);
        progress.setMax(Math.max(1,books.size()));
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(host.appearance.accent));
        form.addView(progress,-1,host.dp(10));
        LinearLayout controls=new LinearLayout(host);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        controls.setPadding(host.dp(20),0,host.dp(12),0);
        status=text(13,Surface.MUTED,Typeface.NORMAL);
        status.setMinHeight(host.dp(48));
        status.setGravity(Gravity.CENTER_VERTICAL);
        controls.addView(status,new LinearLayout.LayoutParams(0,-2,1));
        action=new Button(host,null,android.R.attr.borderlessButtonStyle);
        action.setAllCaps(false);
        host.themedText(action,Surface.GREEN,Typeface.BOLD);
        action.setOnClickListener(v->{if(worker==null)start();else pause();});
        controls.addView(action);
        form.addView(controls);
        ListView list=new ListView(host);
        list.setDivider(null);
        int height=Math.min(440,Math.max(150,host.getResources().getConfiguration().screenHeightDp-280));
        form.addView(list,new LinearLayout.LayoutParams(-1,host.dp(height),1));
        adapter=new BaseAdapter(){
            public int getCount(){return found.size();}
            public Result getItem(int i){return found.get(i);}
            public long getItemId(int i){return i;}
            public View getView(int i,View recycled,ViewGroup parent){
                LinearLayout row=(LinearLayout)recycled;
                if(row==null){
                    row=new LinearLayout(host);
                    row.setOrientation(LinearLayout.VERTICAL);
                    row.setPadding(host.dp(20),host.dp(10),host.dp(20),host.dp(10));
                    TextView name=text(16,Surface.INK,Typeface.BOLD);
                    name.setMaxLines(2);
                    name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    row.addView(name);
                    TextView sample=text(15,Surface.INK,Typeface.NORMAL);
                    sample.setPadding(0,host.dp(4),0,0);
                    row.addView(sample);
                }
                Result r=getItem(i);
                ((TextView)row.getChildAt(0)).setText(r.book.displayTitle());
                SpannableString snippet=new SpannableString(r.hit.excerpt);
                snippet.setSpan(new StyleSpan(Typeface.BOLD),r.hit.start,r.hit.end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                snippet.setSpan(new ForegroundColorSpan(host.appearance.accent),r.hit.start,r.hit.end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                ((TextView)row.getChildAt(1)).setText(snippet);
                return row;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent,v,i,id)->{
            pause();
            Result r=found.get(i);
            open.accept(r.book,r.hit);
        });
    }

    private TextView text(int size,int color,int style){
        TextView label=new TextView(host);
        host.themedText(label,color,style);
        label.setTextSize(size);
        return label;
    }

    void show(Runnable closed){
        dialog.setOnDismissListener(d->{pause();closed.run();});
        host.showBottomDialog(dialog);
        start();
    }
    void close(){dialog.dismiss();pause();}
    void pause(){
        if(worker==null)return;
        worker.interrupt();
        worker=null;
        update();
    }
    private void update(){
        boolean finished=index==books.size();
        progress.setProgress(index);
        progress.setVisibility(finished?View.INVISIBLE:View.VISIBLE);
        action.setVisibility(finished?View.GONE:View.VISIBLE);
        action.setText(worker==null?R.string.text_search_resume:R.string.text_search_pause);
        String message=finished&&found.isEmpty()?host.getString(R.string.no_matches):
            host.getString(R.string.text_search_progress,index,books.size(),found.size());
        if(skipped>0)message+="\n"+host.getString(R.string.text_search_skipped,skipped);
        status.setText(message);
    }

    private void start(){
        if(index==books.size()){update();return;}
        int first=index;
        worker=new Thread(()->scan(first),"tapex-text-search");
        worker.start();
        update();
    }

    private void scan(int first){
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
        Thread owner=Thread.currentThread();
        long started=SystemClock.elapsedRealtime(),last=started,bytes=0;
        int missing=0;
        List<Result> batch=new ArrayList<>();
        BookTextSearch search=new BookTextSearch(phrase);
        for(int i=first;i<books.size();i++){
            if(owner.isInterrupted())return;
            Book b=books.get(i);
            try{
                if(!BookTextSearch.supports(Book.extension(b.name)))missing++;
                else{
                    BookTextSearch.Hit hit=search.search(host.getApplicationContext(),b);
                    bytes+=search.bytes;
                    if(hit!=null)batch.add(new Result(b,hit));
                }
            }catch(java.io.IOException|RuntimeException ex){missing++;}
            if(owner.isInterrupted())return;
            long now=SystemClock.elapsedRealtime();
            boolean stop=i+1==books.size()||bytes>=64L*1024*1024||now-started>=8000;
            if(stop||now-last>=125){
                int next=i+1,failed=missing;
                List<Result> results=new ArrayList<>(batch);
                batch.clear();
                missing=0;
                last=now;
                host.runOnUiThread(()->{
                    if(worker!=owner||!dialog.isShowing())return;
                    index=next;
                    skipped+=failed;
                    if(!results.isEmpty()){found.addAll(results);adapter.notifyDataSetChanged();}
                    if(stop)worker=null;
                    update();
                });
            }
            if(stop)return;
        }
    }
}
