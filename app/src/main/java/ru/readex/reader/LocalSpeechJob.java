package ru.readex.reader;

import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.IOException;
import java.util.Locale;

/** One cancellable render at a time per client. Ownership of the file passes to the callback. */
final class LocalSpeechJob {
    static final String ENGINE="internal:articulatory-ru";

    static boolean supports(String tag){
        if(tag==null||tag.isEmpty())return true;
        String lang=Locale.forLanguageTag(tag.replace('_','-')).getLanguage();
        return lang.isEmpty()||lang.equals("ru")||lang.equals("rus");
    }

    interface Result {
        void finished(SpeechTiming timing);
    }

    private final Handler main=new Handler(Looper.getMainLooper());
    private Thread active;

    void start(File file,String text,int rate,int pitch,Result callback){
        cancel();
        active=new Thread(()->{
            Thread worker=Thread.currentThread();
            SpeechTiming result;
            try{
                result=ArticulatoryVoice.render(text,rate,pitch,file);
            }catch(IOException|RuntimeException ex){
                result=null;
            }
            SpeechTiming timing=result;
            main.post(()->{
                if(active!=worker){
                    file.delete();
                    return;
                }
                active=null;
                callback.finished(timing);
            });
        },"TapexSpeech");
        active.start();
    }

    void cancel(){
        if(active!=null)active.interrupt();
        active=null;
    }
}
