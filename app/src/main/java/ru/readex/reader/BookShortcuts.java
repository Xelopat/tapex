package ru.readex.reader;

import android.content.*;
import android.content.pm.*;
import android.graphics.*;
import android.graphics.drawable.Icon;
import android.widget.Toast;
import org.json.*;
import java.io.IOException;
import java.util.*;

final class BookShortcuts {
    private static final String ACTION=BuildConfig.APPLICATION_ID+".OPEN_PINNED_BOOK";
    static final String EXTRA="book-shortcut";
    private static final String PREFS="book-shortcuts";

    static boolean isShortcut(Intent intent){return ACTION.equals(intent.getAction());}

    static Pin prepare(Context context,Book source,Book display,CatalogRules rules){
        try{
            String id=BookContent.hashForOpening(context,source,"");
            Bitmap cover=BookCovers.load(context,display,rules);
            Icon icon=cover==null?Icon.createWithResource(context,R.mipmap.pochitay_open_book):
                coverIcon(context,cover);
            Intent intent=new Intent(ACTION).setClassName(context,"ru.readex.reader.BookShortcut")
                .putExtra(EXTRA,id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP);
            ShortcutInfo info=new ShortcutInfo.Builder(context,"book-"+id).setIntent(intent)
                .setShortLabel(display.displayTitle()).setIcon(icon).build();
            return new Pin(id,source,info);
        }catch(IOException|RuntimeException failure){return null;}
    }
    private static Icon coverIcon(Context context,Bitmap cover){
        // Adaptive icons expose the middle 72 of 108 dp. Fill the bleed with
        // edge pixels so launcher masks never add a second white frame.
        ShortcutManager manager=context.getSystemService(ShortcutManager.class);
        int size=manager==null?324:Math.max(108,Math.min(512,Math.round(manager.getIconMaxWidth()*1.5f)));
        Bitmap square=Bitmap.createBitmap(size,size,Bitmap.Config.ARGB_8888);
        Canvas canvas=new Canvas(square);
        canvas.drawColor(Color.WHITE);
        float visible=size*2f/3f;
        float scale=Math.min(visible/cover.getWidth(),visible/cover.getHeight());
        Matrix transform=new Matrix();
        transform.setScale(scale,scale);
        transform.postTranslate((size-cover.getWidth()*scale)/2,(size-cover.getHeight()*scale)/2);
        BitmapShader bleed=new BitmapShader(cover,Shader.TileMode.CLAMP,Shader.TileMode.CLAMP);
        bleed.setLocalMatrix(transform);
        Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG);
        paint.setShader(bleed);
        canvas.drawPaint(paint);
        return Icon.createWithAdaptiveBitmap(square);
    }

    static final class Pin {
        final String id;
        final Book source;
        final ShortcutInfo info;
        Pin(String id,Book source,ShortcutInfo info){this.id=id;this.source=source;this.info=info;}
        void request(Context context){
            ShortcutManager manager=context.getSystemService(ShortcutManager.class);
            try{
                if(manager!=null&&manager.isRequestPinShortcutSupported()){
                    remember(context,id,source);
                    for(ShortcutInfo pinned:manager.getPinnedShortcuts()){
                        if(info.getId().equals(pinned.getId())){
                            if(!manager.updateShortcuts(Collections.singletonList(info)))break;
                            Toast.makeText(context,R.string.shortcut_updated,Toast.LENGTH_SHORT).show();
                            return;
                        }
                    }
                    if(manager.requestPinShortcut(info,null))return;
                }
            }catch(RuntimeException unavailable){/* Launcher may change while the cover loads. */}
            Toast.makeText(context,R.string.shortcut_unavailable,Toast.LENGTH_LONG).show();
        }
    }

    static void remember(Context context,String id,Book book){
        context.getSharedPreferences(PREFS,0).edit().putString(id,book.json().toString()).apply();
    }
    static Book lookup(Context context,String id){
        // Never accept a path or URI supplied by another application.
        if(id==null||!id.matches("[0-9a-f]{64}"))return null;
        String raw=context.getSharedPreferences(PREFS,0).getString(id,null);
        if(raw==null)return null;
        try{return Book.read(new JSONArray(raw));}catch(JSONException invalid){return null;}
    }
    static Book resolve(Context context,String id,Book previous,List<Book> candidates,boolean picked){
        if(!picked&&matches(context,id,previous)){
            for(Book book:candidates)if(previous.location.equals(book.location))return book;
            return previous;
        }
        for(Book book:candidates){
            if(Thread.currentThread().isInterrupted())break;
            if(!picked&&book.location.equals(previous.location))continue;
            if(!Book.extension(book.name).equals(Book.extension(previous.name)))continue;
            if(book.size>=0&&previous.size>=0&&book.size!=previous.size)continue;
            if(matches(context,id,book))return book;
        }
        return null;
    }
    private static boolean matches(Context context,String id,Book book){
        try{return id.equals(BookContent.hashForOpening(context,book,""));}
        catch(IOException|RuntimeException unavailable){return false;}
    }
}
