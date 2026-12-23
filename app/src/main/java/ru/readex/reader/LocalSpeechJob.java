package ru.readex.reader;

import android.os.Handler;
import android.os.Looper;
import android.content.Context;
import android.media.MediaPlayer;

import java.io.File;
import java.io.IOException;
import java.util.Locale;

/** One cancellable render at a time per client. Ownership of the file passes to the callback. */
final class LocalSpeechJob {
    static final String ENGINE="internal:articulatory-ru";
    static final String DENIS="internal:denis-ru";
    static boolean internal(String name){return ENGINE.equals(name)||DENIS.equals(name);}

    static void applyPitch(MediaPlayer player,int pitch){
        if(pitch==100)return;
        try{player.setPlaybackParams(player.getPlaybackParams().setPitch(Math.max(.5f,Math.min(2f,pitch/100f))));}
        catch(IllegalArgumentException|IllegalStateException ignored){}
    }

    private static final Runnable unload=()->new Thread(DenisVoice::release,"TapexVoiceRelease").start();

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

    void start(Context context,String engine,File file,String text,int rate,int pitch,Result callback){
        cancel();
        boolean neural=DENIS.equals(engine);
        if(neural)main.removeCallbacks(unload);
        active=new Thread(()->{
            Thread worker=Thread.currentThread();
            SpeechTiming result;
            try{
                RussianStress.open(VoicePacks.index(context));
                result=neural?DenisVoice.render(context,text,rate,file):
                    ArticulatoryVoice.render(text,rate,pitch,file);
            }catch(IOException|RuntimeException ex){
                result=null;
            }finally{
                if(neural)main.postDelayed(unload,60_000);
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
