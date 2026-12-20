package ru.readex.reader;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class ReadingFonts {
    static final String CATALOG="font-catalog.json";
    private static final String PREFIX="catalog-";
    private static final String SOURCE="https://raw.githubusercontent.com/google/fonts/";
    private static final Pattern ID=Pattern.compile("catalog-[a-z]+(?:-[a-z]+)*");
    private static JSONObject catalog;

    static boolean isCatalogId(String id){return ID.matcher(id).matches();}

    static synchronized JSONObject catalog(Context context) throws IOException {
        if(catalog!=null)return catalog;
        try(InputStream asset=context.getAssets().open(CATALOG)){
            ByteArrayOutputStream content=new ByteArrayOutputStream();
            byte[] buffer=new byte[4096];
            for(int count;(count=asset.read(buffer))!=-1;)content.write(buffer,0,count);
            return catalog=new JSONObject(new String(content.toByteArray(),StandardCharsets.UTF_8));
        }catch(JSONException invalid){throw new IOException(invalid);}
    }

    static JSONObject entry(Context context,String id) throws IOException {
        JSONArray fonts=catalog(context).optJSONArray("fonts");
        for(int i=0;fonts!=null&&i<fonts.length();i++){
            JSONObject font=fonts.optJSONObject(i);
            if((PREFIX+font.optString("id")).equals(id))return font;
        }
        throw new IOException("Unknown catalog font");
    }

    // Keep the verified descriptor open so replacing the file cannot switch
    // the bytes between the digest check and WebView or Typeface loading.
    static FileInputStream open(Context context,String id) throws IOException {
        return open(context,id,ReadingMedia.file(context,ReadingMedia.FONT,id));
    }

    private static FileInputStream open(Context context,String id,File file) throws IOException {
        JSONObject font=entry(context,id);
        FileInputStream stream=new FileInputStream(file);
        try{
            if(stream.getChannel().size()!=font.optLong("bytes")||
                !font.optString("sha256").equals(ReadingMedia.sha256(stream)))
                throw new IOException("Catalog font does not match");
            stream.getChannel().position(0);
            return stream;
        }catch(IOException|RuntimeException failure){
            stream.close();
            throw failure;
        }
    }

    static boolean installed(Context context,String id){
        if(!ReadingMedia.file(context,ReadingMedia.FONT,id).isFile())return false;
        try(FileInputStream verified=open(context,id)){return true;}
        catch(IOException invalid){return false;}
    }

    static void validate(Context context,String id,File file) throws IOException {
        try(FileInputStream verified=open(context,id,file)){/* verified on open */}
    }

    static void download(Context context,String id) throws IOException {
        if(installed(context,id))return;
        JSONObject font=entry(context,id);
        long length=font.optLong("bytes");
        String path=SOURCE+catalog(context).optString("revision")+"/ofl/"+font.optString("path");
        HttpsURLConnection connection=(HttpsURLConnection)new URL(path).openConnection();
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(8000);
        connection.setInstanceFollowRedirects(false);
        File temporary=null;
        try{
            if(connection.getResponseCode()!=HttpsURLConnection.HTTP_OK)throw new IOException("Font download failed");
            temporary=File.createTempFile("font-",null,ReadingMedia.directory(context));
            try(InputStream in=connection.getInputStream();FileOutputStream out=new FileOutputStream(temporary)){
                byte[] buffer=new byte[32*1024];
                long remaining=length;
                for(int count;(count=in.read(buffer))!=-1;){
                    if(count>remaining)throw new IOException("Font exceeds expected size");
                    out.write(buffer,0,count);
                    remaining-=count;
                }
            }
            validate(context,id,temporary);
            ReadingMedia.validateFont(context,temporary);
            File target=ReadingMedia.file(context,ReadingMedia.FONT,id);
            if(!temporary.renameTo(target)&&!installed(context,id))throw new IOException("Cannot save font");
        }finally{
            if(temporary!=null)temporary.delete();
            connection.disconnect();
        }
    }
}
