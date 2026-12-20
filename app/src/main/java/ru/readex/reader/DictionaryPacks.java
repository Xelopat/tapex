package ru.readex.reader;

import android.content.Context;
import android.graphics.Typeface;
import android.text.Html;
import android.text.method.LinkMovementMethod;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.io.*;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.HttpsURLConnection;
import org.json.*;

/** Only the local APK catalog can supply filenames, lengths and digests. */
final class DictionaryPacks {
    private static final String SITE="https://tapex-reader.ru/dictionaries/";
    private static final ExecutorService io=Executors.newSingleThreadExecutor();
    private static final Map<String,Pack> catalog=new LinkedHashMap<>();

    private static final class Pack {
        final String filename;
        final int title,words;
        final DictionaryArchive archive;
        volatile boolean busy;
        volatile int percent,error;

        Pack(Context context,JSONObject data,int title) throws JSONException {
            this.title=title;
            words=data.getInt("words");
            filename=data.getString("file");
            archive=new DictionaryArchive(new File(context.getNoBackupFilesDir(),filename),
                data.getLong("bytes"),data.getString("sha256"));
        }

        void download() throws IOException {
            HttpsURLConnection http=(HttpsURLConnection)new URL(SITE+filename).openConnection();
            try{
                http.setConnectTimeout(12000);
                http.setReadTimeout(20000);
                http.setInstanceFollowRedirects(false);
                http.setRequestProperty("Accept-Encoding","identity");
                if(http.getResponseCode()!=200)throw new IOException("Download unavailable");
                try(InputStream input=http.getInputStream()){
                    archive.install(input,p->percent=p);
                }
            }finally{http.disconnect();}
        }

        // Serialized independently of lookups. Closing the sheet never retains the activity.
        void run(boolean remove){run(remove,null,null);}

        void run(boolean remove,Context app,android.net.Uri uri){
            if(busy)return;
            busy=true;
            error=0;
            percent=0;
            io.execute(()->{
                try{
                    if(remove)archive.remove();
                    else if(uri==null)download();
                    else try(InputStream input=app.getContentResolver().openInputStream(uri)){
                        if(input==null)throw new IOException("Missing dictionary file");
                        archive.install(input,p->percent=p);
                    }
                }catch(IOException|RuntimeException failure){
                    error=remove?R.string.pack_remove_failed:uri!=null?R.string.pack_invalid:R.string.pack_failed;
                }finally{busy=false;}
            });
        }
    }

    private static synchronized Map<String,Pack> all(Context context){
        if(!catalog.isEmpty())return catalog;
        try(BufferedReader reader=new BufferedReader(new InputStreamReader(
                context.getAssets().open("dictionaries.json"),StandardCharsets.UTF_8))){
            StringBuilder json=new StringBuilder();
            for(String line;(line=reader.readLine())!=null;)json.append(line);
            JSONArray data=new JSONArray(json.toString());
            for(int i=0;i<data.length();i++){
                JSONObject entry=data.getJSONObject(i);
                String id=entry.getString("id");
                int title;
                switch(id){
                    case "ru":title=R.string.pack_ru;break;
                    case "en-ru":title=R.string.pack_en_ru;break;
                    case "ru-en":title=R.string.pack_ru_en;break;
                    default:continue;
                }
                catalog.put(id,new Pack(context,entry,title));
            }
        }catch(IOException|JSONException|IllegalArgumentException failure){catalog.clear();}
        return catalog;
    }

    static DictionaryArchive installed(Context context,String id){
        Pack pack=all(context).get(id);
        return pack!=null&&pack.archive.present()?pack.archive:null;
    }

    static void suggest(Surface host,LinearLayout offer,String id){
        Pack pack=all(host).get(id);
        if(pack==null||pack.busy||pack.archive.present())return;
        android.content.SharedPreferences hints=host.getSharedPreferences("dictionary-hints",0);
        if(hints.getBoolean(id,false))return;
        offer.addView(new Row(host,pack,true),-1,-2);
        hints.edit().putBoolean(id,true).apply();
    }

    static void show(Surface host){
        ScrollView scroll=new ScrollView(host);
        LinearLayout form=new LinearLayout(host);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(host.dp(20),host.dp(8),host.dp(20),0);
        scroll.addView(form);
        for(Pack pack:all(host).values())form.addView(new Row(host,pack,false));
        TextView credit=label(host,R.string.pack_source);
        credit.setPadding(0,host.dp(10),0,host.dp(4));
        credit.setTextSize(12);
        credit.setText(Html.fromHtml(host.getString(R.string.pack_source),Html.FROM_HTML_MODE_LEGACY));
        credit.setLinkTextColor(host.appearance.accent);
        credit.setMovementMethod(LinkMovementMethod.getInstance());
        form.addView(credit);
        host.showBottomDialog(host.dialog().setTitle(R.string.packs_title).setView(scroll).setPositiveButton(R.string.done,null).create());
    }

    private static TextView label(Surface host,int text){
        TextView view=new TextView(host);
        host.themedText(view,Surface.MUTED,Typeface.NORMAL);
        view.setTextSize(14);
        if(text!=0)view.setText(text);
        return view;
    }

    private static final class Row extends LinearLayout implements Runnable {
        final Surface host;
        final Pack pack;
        final TextView subtitle;
        final ImageView icon;
        final String detail,size;
        final boolean inline;
        Row(Surface host,Pack pack,boolean inline){
            super(host);
            this.host=host;
            this.pack=pack;
            this.inline=inline;
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(0,inline?0:host.dp(8),0,inline?0:host.dp(8));
            setMinimumHeight(host.dp(inline?48:64));
            setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(host.appearance.pressed),null,
                new android.graphics.drawable.ColorDrawable(0xff000000)));
            LinearLayout labels=new LinearLayout(host);
            labels.setOrientation(VERTICAL);
            TextView title=new TextView(host);
            host.themedText(title,Surface.INK,Typeface.BOLD);
            title.setTextSize(16);
            title.setText(pack.title);
            if(inline)title.setVisibility(GONE);
            labels.addView(title);
            subtitle=label(host,0);
            if(inline)host.themedText(subtitle,Surface.GREEN,Typeface.NORMAL);
            else subtitle.setPadding(0,host.dp(3),0,0);
            labels.addView(subtitle);
            addView(labels,new LayoutParams(0,-2,1));
            icon=new ImageButton(host,null,android.R.attr.borderlessButtonStyle);
            icon.setColorFilter(host.appearance.accent);
            icon.setScaleType(ImageView.ScaleType.CENTER);
            addView(icon,new LayoutParams(host.dp(48),host.dp(48)));
            NumberFormat format=NumberFormat.getNumberInstance();
            format.setMaximumFractionDigits(2);
            size=host.getString(R.string.pack_mb,format.format(pack.archive.bytes/1_000_000d));
            detail=host.getResources().getQuantityString(R.plurals.pack_size,pack.words,NumberFormat.getIntegerInstance().format(pack.words),
                format.format(pack.archive.bytes/1_000_000d));
            icon.setOnClickListener(v->manage());
            setOnClickListener(v->{
                if(pack.busy)return;
                if(inline){manage();return;}
                boolean ready=pack.archive.present();
                android.app.AlertDialog.Builder details=host.dialog().setTitle(pack.title)
                    .setMessage(detail+"\n\n"+host.getString(R.string.pack_info))
                    .setNegativeButton(R.string.cancel,null);
                if(ready)details.setPositiveButton(R.string.delete,(d,i)->manage());
                else details.setPositiveButton(R.string.pack_download,(d,i)->manage())
                    .setNeutralButton(R.string.pack_file,(d,i)->importFile());
                details.show();
            });
        }

        void importFile(){
            host.pickDictionary(uri->{
                pack.run(false,host.getApplicationContext(),uri);
                run();
            });
        }

        void manage(){
            if(pack.busy)return;
            if(!pack.archive.present()){
                if(pack.error==0){pack.run(false);run();return;}
                host.dialog().setTitle(pack.title).setMessage(host.getString(R.string.pack_retry,pack.filename))
                    .setPositiveButton(R.string.pack_download,(d,i)->{pack.run(false);run();})
                    .setNeutralButton(R.string.pack_file,(d,i)->importFile())
                    .setNegativeButton(R.string.cancel,null).show();
                return;
            }
            if(inline)return;
            host.dialog().setMessage(host.getString(R.string.pack_remove,host.getString(pack.title)))
                .setPositiveButton(R.string.delete,(d,i)->{pack.run(true);run();})
                .setNegativeButton(R.string.cancel,null).show();
        }

        @Override protected void onAttachedToWindow(){super.onAttachedToWindow();run();}
        @Override protected void onDetachedFromWindow(){removeCallbacks(this);super.onDetachedFromWindow();}
        @Override public void run(){
            removeCallbacks(this);
            boolean busy=pack.busy,ready=pack.archive.present();
            setEnabled(!busy&&!(inline&&ready));
            icon.setEnabled(isEnabled());
            icon.setVisibility(busy?View.INVISIBLE:View.VISIBLE);
            icon.setImageResource(ready?R.drawable.library_checked:R.drawable.font_download);
            String status=busy?host.getString(R.string.pack_progress,pack.percent):
                pack.error!=0?host.getString(pack.error):ready?host.getString(R.string.pack_ready,size):
                inline?host.getString(R.string.pack_offer,host.getString(pack.title),size):size;
            subtitle.setText(status);
            icon.setContentDescription(inline&&ready?null:host.getString(ready?R.string.delete:R.string.pack_download)+" "+host.getString(pack.title));
            if(busy&&isAttachedToWindow())postDelayed(this,200);
        }
    }
}
