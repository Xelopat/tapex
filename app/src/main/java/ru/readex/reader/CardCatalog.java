package ru.readex.reader;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.net.ssl.HttpsURLConnection;

/** Only the signed APK supplies trusted URLs, layout and SHA-256 digests. */
final class CardCatalog {
    enum Album {
        COZY("book-cozy","quote-backgrounds.json",R.string.card_cozy,R.drawable.card_cozy),
        NATURE("nature","quote-backgrounds-nature.json",R.string.card_nature,R.drawable.card_nature),
        NIGHT("night","quote-backgrounds-night.json",R.string.card_night,R.drawable.card_night),
        MINIMAL("minimal","quote-backgrounds-minimal.json",R.string.card_minimal,R.drawable.card_minimal),
        SUNSETS("sunsets","quote-backgrounds-sunsets.json",R.string.card_sunsets,R.drawable.card_sunsets),
        ROMANCE("romance","quote-backgrounds-romance.json",R.string.card_romance,R.drawable.card_romance),
        SEA("sea","quote-backgrounds-sea.json",R.string.card_sea,R.drawable.card_sea),
        MELANCHOLY("melancholy","quote-backgrounds-melancholy.json",R.string.card_melancholy,R.drawable.card_melancholy),
        BOTANICAL("botanical","quote-backgrounds-botanical.json",R.string.card_botanical,R.drawable.card_botanical),
        ANIMALS("animals","quote-backgrounds-animals.json",R.string.card_animals,R.drawable.card_animals),
        CITY("city","quote-backgrounds-city.json",R.string.card_city,R.drawable.card_city),
        FANTASY("fantasy","quote-backgrounds-fantasy.json",R.string.card_fantasy,R.drawable.card_fantasy);

        final String id,asset;
        final int title,icon;

        Album(String id,String asset,int title,int icon){
            this.id=id;
            this.asset=asset;
            this.title=title;
            this.icon=icon;
        }
    }

    private static List<Entry> catalog;

    static synchronized List<Entry> entries(Context context){
        if(catalog!=null)return catalog;
        List<Entry> all=new ArrayList<>();
        for(Album album:Album.values())all.addAll(load(context,album));
        catalog=Collections.unmodifiableList(all);
        return catalog;
    }

    private static List<Entry> load(Context context,Album album){
        try(InputStream input=context.getAssets().open(album.asset)){
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            byte[] buf=new byte[4096];
            for(int n;(n=input.read(buf))!=-1;)out.write(buf,0,n);
            JSONObject root=new JSONObject(new String(out.toByteArray(),StandardCharsets.UTF_8));
            if(!album.id.equals(root.getString("category")))return Collections.emptyList();
            JSONArray items=root.getJSONArray("backgrounds");
            List<Entry> loaded=new ArrayList<>();
            File folder=new File(context.getNoBackupFilesDir(),"quote-backgrounds");
            for(int i=0;i<items.length();i++)loaded.add(new Entry(album,folder,root,items.getJSONObject(i)));
            return loaded;
        }catch(IOException|JSONException|IllegalArgumentException error){
            return Collections.emptyList();
        }
    }

    static final class Source {
        final String hash;
        final int length,width,height;

        Source(JSONObject file,JSONObject size) throws JSONException{
            hash=file.getString("sha256");
            length=file.getInt("bytes");
            width=size.getInt("width");
            height=size.getInt("height");
        }

        byte[] verified(InputStream input) throws IOException{
            byte[] data=new byte[length];
            for(int offset=0;offset<length;){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                int n=input.read(data,offset,length-offset);
                if(n<0)throw new IOException("Short background");
                offset+=n;
            }
            if(input.read()!=-1)throw new IOException("Oversized background");
            try{
                if(!hash.equals(BookContent.hex(MessageDigest.getInstance("SHA-256").digest(data))))
                    throw new IOException("Background SHA-256 mismatch");
            }catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
            return data;
        }

        byte[] download(String url) throws IOException{
            HttpsURLConnection http=(HttpsURLConnection)new URL(url).openConnection();
            http.setInstanceFollowRedirects(false);
            http.setUseCaches(false);
            http.setConnectTimeout(5000);
            http.setReadTimeout(8000);
            http.setRequestProperty("Accept-Encoding","identity");
            http.setRequestProperty("User-Agent","TapexReader/0.18 (https://tapex-reader.ru/)");
            try{
                if(http.getResponseCode()!=200)throw new IOException("Background not available");
                long size=http.getContentLengthLong();
                if(size>=0&&size!=length)throw new IOException("Unexpected background size");
                try(InputStream stream=http.getInputStream()){return verified(stream);}
            }finally{http.disconnect();}
        }
    }

    static final class Entry {
        final Album album;
        final String id,title,titleEn;
        final int top,bottom,left,width,ink,accent,minFont;
        final File file;
        final Source source;
        final String primary,mirror;

        Entry(Album album,File folder,JSONObject root,JSONObject item) throws JSONException{
            this.album=album;
            id=album.id+"-"+item.getString("id");
            title=item.getString("title");
            titleEn=item.getString("titleEn");
            int h=root.getInt("height");
            top=Math.round(h*item.getInt("topPercent")/100f);
            bottom=Math.round(h*item.getInt("bottomPercent")/100f);
            left=item.getInt("leftPx");
            width=item.getInt("widthPx");
            minFont=root.getInt("minFontPx");
            ink=Color.parseColor(item.getString("textColor"));
            accent=Color.parseColor(item.getString("accentColor"));
            file=new File(folder,id+".webp");
            source=new Source(item,root);
            primary=root.getString("baseUrl")+item.getString("file");
            mirror=item.getString("fallback");
        }

        boolean installed(){return file.length()==source.length;}

        private byte[] read() throws IOException{
            try(FileInputStream in=new FileInputStream(file)){return source.verified(in);}
        }

        Bitmap decode(int sample){
            if(!installed())return null;
            try{
                byte[] bytes=read();
                BitmapFactory.Options opts=new BitmapFactory.Options();
                opts.inSampleSize=sample;
                return BitmapFactory.decodeByteArray(bytes,0,bytes.length,opts);
            }catch(IOException invalid){return null;}
        }

        boolean validated(){
            if(!installed())return false;
            try{read();return true;}
            catch(IOException bad){return false;}
        }

        synchronized void fetch() throws IOException{
            if(validated())return;
            byte[] bytes;
            try{bytes=source.download(primary);}
            catch(IOException unavailable){
                if(Thread.currentThread().isInterrupted())throw unavailable;
                bytes=source.download(mirror);
            }
            BitmapFactory.Options bounds=new BitmapFactory.Options();
            bounds.inJustDecodeBounds=true;
            BitmapFactory.decodeByteArray(bytes,0,bytes.length,bounds);
            if(bounds.outWidth!=source.width||bounds.outHeight!=source.height||!"image/webp".equals(bounds.outMimeType))
                throw new IOException("Unexpected format");
            File dir=file.getParentFile();
            if(!dir.isDirectory()&&!dir.mkdirs()&&!dir.isDirectory())throw new IOException("Background folder");
            File tmp=File.createTempFile("card-",null,dir);
            try{
                try(FileOutputStream out=new FileOutputStream(tmp)){out.write(bytes);}
                if(Thread.currentThread().isInterrupted()||!tmp.renameTo(file))throw new IOException("Cannot install background");
            }finally{tmp.delete();}
        }

    }
}
