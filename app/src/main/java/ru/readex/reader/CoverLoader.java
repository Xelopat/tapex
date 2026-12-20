package ru.readex.reader;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;

import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class CoverLoader {
    private static final class Result {
        final Bitmap bitmap;
        Result(Bitmap bitmap){this.bitmap=bitmap;}
    }
    private final Context context;
    private static final int WORKERS=2;
    private final ExecutorService worker=Executors.newFixedThreadPool(WORKERS);
    private final ArrayDeque<Book> ahead=new ArrayDeque<>(2);
    private CatalogRules aheadRules;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Map<String,List<WeakReference<ImageView>>> pending=new HashMap<>();
    private final LruCache<String,Result> cache=new LruCache<String,Result>(8*1024){
        @Override protected int sizeOf(String key,Result result){
            return result.bitmap==null?1:Math.max(1,result.bitmap.getByteCount()/1024);
        }
    };
    private boolean closed;

    CoverLoader(Context context){this.context=context.getApplicationContext();}

    private static String key(Book book,CatalogRules rules){
        String key=book.location+"\n"+book.modified+":"+book.size;
        if(book instanceof CloudLibrary.Remote)return key+":"+((CloudLibrary.Remote)book).preview;
        if(Book.extension(book.name).equals("zip"))key+="\n"+rules.extensions;
        return key;
    }

    // Replace the previous window on every change of direction or visible rows.
    // Speculative loads never queue behind visible work or need a dummy view.
    void prefetch(List<Book> books,CatalogRules rules){
        ahead.clear();
        ahead.addAll(books);
        aheadRules=rules;
        fillIdleWorkers();
    }

    private void fillIdleWorkers(){
        while(!closed&&pending.size()<WORKERS&&!ahead.isEmpty()){
            Book book=ahead.removeFirst();
            String key=key(book,aheadRules);
            if(cache.get(key)==null&&!pending.containsKey(key))load(key,book,aheadRules);
        }
    }

    void bind(ImageView image,Book book,CatalogRules rules){
        String key=key(book,rules);
        image.setTag(key);
        if(closed){display(image,null);return;}
        Result existing=cache.get(key);
        if(existing!=null){display(image,existing.bitmap);return;}
        display(image,null);
        List<WeakReference<ImageView>> waiting=pending.get(key);
        if(waiting==null)waiting=load(key,book,rules);
        waiting.add(new WeakReference<>(image));
    }

    private List<WeakReference<ImageView>> load(String identity,Book book,CatalogRules rules){
        List<WeakReference<ImageView>> waiting=new ArrayList<>();
        pending.put(identity,waiting);
        worker.execute(()->{
            Result result=new Result(BookCovers.load(context,book,rules));
            main.post(()->{
                if(closed)return;
                // Android may evict a cloud thumbnail while the library is open.
                if(result.bitmap!=null||!(book instanceof CloudLibrary.Remote))cache.put(identity,result);
                List<WeakReference<ImageView>> views=pending.remove(identity);
                if(views==null)return;
                for(WeakReference<ImageView> reference:views){
                    ImageView view=reference.get();
                    if(view!=null&&identity.equals(view.getTag()))display(view,result.bitmap);
                }
                fillIdleWorkers();
            });
        });
        return waiting;
    }
    private static void display(ImageView image,Bitmap bitmap){
        image.setImageBitmap(bitmap);
        image.setVisibility(bitmap==null?View.INVISIBLE:View.VISIBLE);
    }
    void close(){
        closed=true;
        worker.shutdownNow();
        main.removeCallbacksAndMessages(null);
        pending.clear();
        ahead.clear();
        cache.evictAll();
    }
}
