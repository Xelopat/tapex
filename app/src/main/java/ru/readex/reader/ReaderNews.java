package ru.readex.reader;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import org.json.JSONObject;
import javax.net.ssl.HttpsURLConnection;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** One opt-in public bulletin. No background service, user account, links or read receipts. */
final class ReaderNews {
    private static final long DAY=86_400_000L;
    private static final String URL_NEWS="https://xelopat.ru/tapex-news";
    private static int generation;
    private ReaderNews(){}

    private static SharedPreferences prefs(Context context){
        return context.getSharedPreferences("tapex-news",Context.MODE_PRIVATE);
    }

    static boolean enabled(Context context){return prefs(context).getBoolean("enabled",false);}

    static void enable(Context context,boolean value){
        generation++;
        if(value)prefs(context).edit().putBoolean("enabled",true).apply();
        else prefs(context).edit().clear().apply();
    }

    static String current(Context context){
        SharedPreferences p=prefs(context);
        if(!enabled(context)||p.getLong("expires",0)<=System.currentTimeMillis())return "";
        return p.getString("text","");
    }

    static boolean unread(Context context){
        SharedPreferences p=prefs(context);
        return !current(context).isEmpty()&&!p.getString("id","").equals(p.getString("seen",""));
    }

    static void markSeen(Context context){
        SharedPreferences p=prefs(context);
        if(unread(context))p.edit().putString("seen",p.getString("id","")).apply();
    }

    // Called on the main thread only. Reserve the day before requesting, even on failure.
    static void check(Context context,Runnable updated){
        if(!enabled(context))return;
        SharedPreferences p=prefs(context);
        long now=System.currentTimeMillis(),last=p.getLong("checked",0);
        if(now>=last&&now-last<DAY)return;
        p.edit().putLong("checked",now).apply();
        int request=++generation;
        new Thread(()->{
            HttpsURLConnection http=null;
            try{
                http=(HttpsURLConnection)new URL(URL_NEWS).openConnection();
                http.setInstanceFollowRedirects(false);
                http.setConnectTimeout(5000);
                http.setReadTimeout(7000);
                http.setRequestProperty("User-Agent","TapexReader");
                if(http.getResponseCode()!=200)return;
                ByteArrayOutputStream data=new ByteArrayOutputStream();
                try(InputStream in=http.getInputStream()){
                    byte[] buf=new byte[1024];
                    for(int n;(n=in.read(buf))!=-1;){
                        if(data.size()+n>4096)return;
                        data.write(buf,0,n);
                    }
                }
                JSONObject message=new JSONObject(new String(data.toByteArray(),StandardCharsets.UTF_8));
                String id=message.optString("id",""),text=message.optString("text","").trim();
                long expires=message.optLong("expires",0);
                if(message.length()!=0&&(!id.matches("[0-9a-f]{24}")||text.isEmpty()||
                        text.codePointCount(0,text.length())>500||expires<=0||expires>(now+15*DAY)/1000))return;
                new Handler(Looper.getMainLooper()).post(()->{
                    if(request!=generation||!p.getBoolean("enabled",false))return;
                    p.edit().putString("id",id).putString("text",text).putLong("expires",expires*1000).apply();
                    updated.run();
                });
            }catch(java.io.IOException|org.json.JSONException ignored){
                // Keep the last valid bulletin until expiry.
            }finally{
                if(http!=null)http.disconnect();
            }
        },"Tapex news").start();
    }
}
