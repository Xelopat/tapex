package ru.readex.reader;

import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.widget.Button;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;

/** A separate TTS client and transient audio focus keep a preview out of the book queue. */
final class SpeechPreview {
    private final ReadingSettingsActivity host;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final AudioManager audio;
    private TextToSpeech engine;
    private final LocalSpeechJob local=new LocalSpeechJob();
    private File clip;
    private MediaPlayer player;
    private AudioFocusRequest focus;
    private Button button;
    private int generation;
    private CharSequence idleLabel;

    SpeechPreview(ReadingSettingsActivity host){
        this.host=host;
        audio=host.getSystemService(AudioManager.class);
    }

    void toggle(Button listen,String pkg,String voice,int rate,int pitch){
        if(button==listen){stop();return;}
        if(button!=null)stop();
        button=listen;
        idleLabel=button.getText();
        button.setText(host.getString(R.string.speech_listen).contentEquals(idleLabel)?
            R.string.speech_preview_short_stop:R.string.speech_preview_stop);
        int token=++generation;
        main.postDelayed(()->finish(token,R.string.tts_timeout),45000);
        AudioAttributes attributes=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
        focus=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes).setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(change->{if(change<0)finish(token,0);},main).build();
        if(LocalSpeechJob.internal(pkg)){
            previewLocal(token,attributes,rate,pitch,pkg);
            return;
        }
        String resolved=SpeechSettings.resolve(host,pkg);
        engine=new TextToSpeech(host,status->main.post(()->{
            if(token!=generation)return;
            if(status!=TextToSpeech.SUCCESS){finish(token,R.string.tts_unavailable);return;}
            if(!SpeechSettings.selectLanguage(engine,host.getIntent().getStringExtra("speechLanguage"),voice)){
                finish(token,R.string.book_voice_unavailable);
                return;
            }
            engine.setSpeechRate(rate/100f);
            engine.setPitch(pitch/100f);
            engine.setAudioAttributes(attributes);
            engine.setOnUtteranceProgressListener(new UtteranceProgressListener(){
                @Override public void onStart(String id){}
                @Override public void onDone(String id){main.post(()->finish(token,0));}
                @Override public void onError(String id){main.post(()->finish(token,R.string.speak_text_failed));}
                @Override public void onStop(String id,boolean interrupted){main.post(()->finish(token,0));}
            });
            String sample=host.getIntent().getStringExtra("speechText");
            if(sample==null||sample.isEmpty())sample=host.getString(R.string.speech_sample);
            if(audio.requestAudioFocus(focus)!=AudioManager.AUDIOFOCUS_REQUEST_GRANTED||
                    engine.speak(sample,TextToSpeech.QUEUE_FLUSH,null,"sample")==TextToSpeech.ERROR)
                finish(token,R.string.speak_text_failed);
        }),resolved.isEmpty()?null:resolved);
    }

    private void previewLocal(int token,AudioAttributes attributes,int rate,int pitch,String pkg){
        String text=host.getIntent().getStringExtra("speechText");
        if(text==null||text.isEmpty()||!LocalSpeechJob.supports(host.getIntent().getStringExtra("speechLanguage"))
                ||!java.util.regex.Pattern.compile("[а-яА-ЯёЁ]").matcher(text).find())
            text=host.getString(R.string.speech_local_sample);
        try{clip=File.createTempFile("voice-preview-",".wav",host.getCacheDir());}
        catch(IOException e){finish(token,R.string.prepare_speech_audio_failed);return;}
        local.start(host.getApplicationContext(),pkg,clip,text,rate,pitch,timing->{
            if(timing==null){finish(token,R.string.speak_text_failed);return;}
            try(FileInputStream input=new FileInputStream(clip)){
                player=new MediaPlayer();
                player.setAudioAttributes(attributes);
                player.setDataSource(input.getFD());
                player.setOnPreparedListener(p->{
                    if(token!=generation)return;
                    if(audio.requestAudioFocus(focus)!=AudioManager.AUDIOFOCUS_REQUEST_GRANTED){
                        finish(token,R.string.speak_text_failed);return;
                    }
                    p.start();
                    if(LocalSpeechJob.DENIS.equals(pkg))LocalSpeechJob.applyPitch(p,pitch);
                });
                player.setOnCompletionListener(p->finish(token,0));
                player.setOnErrorListener((p,what,extra)->{finish(token,R.string.speech_playback_failed);return true;});
                player.prepareAsync();
            }catch(IOException|IllegalStateException e){finish(token,R.string.speech_playback_failed);}
        });
    }

    private void finish(int token,int error){
        if(token!=generation)return;
        stop();
        if(error!=0)Toast.makeText(host,error,Toast.LENGTH_SHORT).show();
    }

    void stop(){
        if(button==null)return;
        generation++;
        main.removeCallbacksAndMessages(null);
        local.cancel();
        if(player!=null){player.release();player=null;}
        if(clip!=null){clip.delete();clip=null;}
        if(engine!=null){engine.stop();engine.shutdown();engine=null;}
        if(focus!=null){audio.abandonAudioFocusRequest(focus);focus=null;}
        button.setText(idleLabel);
        button=null;
    }
}
