package ru.readex.reader;

import android.content.Context;
import android.graphics.Typeface;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

final class ThirdPartyLicenses {
    static final class Entry {
        final String name;
        final String[] files;

        Entry(String name,String... files){this.name=name;this.files=files;}
    }

    static List<Entry> entries(Context context){
        List<Entry> entries=new ArrayList<>(Arrays.asList(
            new Entry(context.getString(R.string.app_name),"licenses/Pochitay-NOTICE.txt","licenses/Pochitay-GPL-3.0.txt"),
            new Entry("Lucide","licenses/Lucide.txt"),
            new Entry("RUAccent","licenses/RUAccent.txt"),
            new Entry("DjVu.js","licenses/DjVu.js-NOTICE.txt","vendor/djvu/LICENSE.md","vendor/djvu/GNU_GPL_v2"),
            new Entry("CHMLib","licenses/CHMLib-NOTICE.txt","licenses/CHMLib-LGPL-2.1.txt"),
            new Entry("foliate-js","vendor/fol/LICENSE"),
            new Entry("zip.js","vendor/fol/vendor/zip.LICENSE"),
            new Entry("fflate","vendor/fol/vendor/fflate.LICENSE"),
            new Entry("bitjs","vendor/bitjs/LICENSE"),
            new Entry("SheetJS CFB","vendor/cfb/LICENSE"),
            new Entry("S Pen Remote Open SDK","licenses/S-Pen-Remote-Open-SDK.txt"),
            new Entry("OkHttp, Okio, AndroidX","licenses/Cloud-NOTICE.txt","vendor/cfb/LICENSE"),
            new Entry("PDF.js","vendor/pdfjs/NOTICE","vendor/pdfjs/LICENSE"),
            new Entry("Google Play services","licenses/Google-Play.txt"),
            new Entry("Google Play services — Third-party notices","licenses/Google-Third-Party.txt"),
            new Entry("Kotlin standard library","licenses/Kotlin-stdlib.txt")));
        if(DenisVoice.AVAILABLE)entries.add(new Entry("Piper Denis, ONNX Runtime","licenses/Denis.txt","licenses/ONNX.txt"));
        List<String> fonts=new ArrayList<>();
        try{
            String[] bundled=context.getAssets().list("fonts/licenses");
            if(bundled!=null){
                Arrays.sort(bundled);
                for(String file:bundled)if(file.endsWith(".txt"))fonts.add("fonts/licenses/"+file);
            }
            String[] root=context.getAssets().list("");
            if(root!=null&&Arrays.asList(root).contains("font-licenses.txt"))fonts.add("font-licenses.txt");
        }catch(IOException ignored){}
        if(!fonts.isEmpty())entries.add(new Entry(context.getString(R.string.font_licenses),fonts.toArray(new String[0])));
        return entries;
    }

    static void show(Surface host,Entry entry){
        TextView view=new TextView(host);
        view.setTextSize(14);
        view.setTextIsSelectable(true);
        host.themedText(view,Surface.INK,Typeface.NORMAL);
        view.setPadding(host.dp(20),host.dp(8),host.dp(20),host.dp(12));
        StringBuilder text=new StringBuilder();
        for(String file:entry.files){
            if(text.length()>0)text.append("\n\n");
            try(Reader source=new InputStreamReader(host.getAssets().open(file),StandardCharsets.UTF_8)){
                char[] buffer=new char[4096];
                for(int count;(count=source.read(buffer))!=-1;)text.append(buffer,0,count);
            }catch(IOException failure){text.append(host.getString(R.string.license_read_failed));}
        }
        view.setText(text);
        ScrollView scroll=new ScrollView(host);
        scroll.addView(view);
        host.dialog().setTitle(entry.name).setView(scroll).setPositiveButton(R.string.done,null).show();
    }
}
