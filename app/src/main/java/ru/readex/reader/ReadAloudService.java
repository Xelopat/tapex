package ru.readex.reader;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.util.Log;
import android.widget.Toast;

import org.json.JSONObject;
import org.json.JSONException;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;

public final class ReadAloudService extends Service {
    static final String START="start", APPEND="append", FINISH="finish", STOP="stop", TIMER="timer";
    static final String STATUS=BuildConfig.APPLICATION_ID+".READ_ALOUD_STATUS";
    static final String TOGGLE="toggle", PREVIOUS="previous", NEXT="next";
    static final String REPOSITION="paragraph";
    private static final String CHANNEL="read-aloud", TAG="ReadexReadAloud";
    private static final int NOTIFICATION=22;
    private static String activeBook;
    private static SleepTimer timer;
    private static ReadAloudService active;
    static boolean readingActive(){return active!=null&&active.playing;}
    static ReadAloudService forBook(String book){return reads(book)?active:null;}

    static SleepTimer timerFor(String book){return reads(book)?timer:null;}

    static boolean reads(String book) { return activeBook!=null&&activeBook.equals(book); }

    private static SharedPreferences positions(Context context){
        return context.getSharedPreferences("read-aloud-position",Context.MODE_PRIVATE);
    }

    static String finishedPosition(Context context,String book){
        return reads(book)?null:positions(context).getString(book,null);
    }

    static void clearFinishedPosition(Context context,String book,String session){
        if(session==null||reads(book))return;
        SharedPreferences saved=positions(context);
        String position=saved.getString(book,null);
        if(position==null)return;
        try{
            if(session.equals(new JSONObject(position).optString("session")))saved.edit().remove(book).apply();
        }catch(JSONException ignored){}
    }

    private final Handler main=new Handler(Looper.getMainLooper());
    private final SentenceQueue<Speech> queue=new SentenceQueue<>();
    private final Runnable speechTimeout=()->fail(getString(R.string.tts_timeout));
    private final Runnable inputTimeout=()->fail(getString(R.string.prepare_speech_failed));
    private final Runnable sleepTimeout=this::checkSleepTimer;
    private final BroadcastReceiver headphones=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){
            Log.i(TAG,"Audio output disconnected");
            pause();
        }
    };
    private MediaSession media;
    private AudioAttributes attributes;
    private AudioManager audio;
    private AudioFocusRequest focus;
    private PowerManager.WakeLock wake;
    private TextToSpeech speech;
    private final LocalSpeechJob local=new LocalSpeechJob();
    private String session, title, utterance, language;
    private File synthesizing, ready, playingFile;
    private Speech synthesizingSpeech, readySpeech, playingSpeech, lastSpoken;
    private MediaPlayer player;
    private boolean prepared, playerStarted;
    private boolean initialized, initFailed, playing, inputEnded, inputFailed, focused, focusInterrupted, foreground;
    private int sequence, state=-1;
    private int playingIndex,readyIndex,synthesizingIndex,lastMarker=-1;
    private SpeechTiming synthesizingTiming,readyTiming,playingTiming;
    private boolean canPrevious,canNext;

    private long completedAt;
    private final Runnable afterBreak=this::advance;
    private int engineGeneration;
    private String engineName;
    private boolean naturalBreaks;

    // Count preparation time towards the gap. A late clip must start immediately.
    static long remainingBreak(boolean chapter,boolean paragraph,long elapsed){
        return Math.max(0,(chapter?620:paragraph?180:0)-elapsed);
    }

    private static final class Speech {
        final String text, language, entry, cfi;
        final int index, chapter;
        final boolean paragraphStart;
        Speech(String text,String language,String entry,int index,int chapter,String cfi,boolean paragraphStart){
            this.paragraphStart=paragraphStart;
            this.chapter=chapter;
            this.text=text;this.language=language;this.entry=entry;this.index=index;this.cfi=cfi;
        }
    }

    @Override public void onCreate(){
        super.onCreate();
        File[] stale=getCacheDir().listFiles((dir,name)->name.startsWith("read-aloud-")&&name.endsWith(".wav"));
        if(stale!=null)for(File file:stale)file.delete();
        audio=getSystemService(AudioManager.class);
        attributes=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
        focus=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes)
            .setWillPauseWhenDucked(true).setOnAudioFocusChangeListener(this::onAudioFocusChanged,main).build();
        wake=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"Readex:ReadAloud");
        wake.setReferenceCounted(false);
        NotificationChannel channel=new NotificationChannel(CHANNEL,getString(R.string.reading_aloud),NotificationManager.IMPORTANCE_LOW);
        getSystemService(NotificationManager.class).createNotificationChannel(channel);
        media=new MediaSession(this,"ReadexReadAloud");
        media.setPlaybackToLocal(attributes);
        media.setCallback(new MediaSession.Callback(){
            @Override public void onPlay(){ play(); }
            @Override public void onPause(){ pause(); }
            @Override public void onSkipToPrevious(){ skip(false); }
            @Override public void onSkipToNext(){ skip(true); }
            @Override public void onStop(){ stopReading(); }
            @Override public void onCustomAction(String action,android.os.Bundle extras){
                if(STOP.equals(action))stopReading();
            }
        },main);
        IntentFilter filter=new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        if(Build.VERSION.SDK_INT>=33)registerReceiver(headphones,filter,Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(headphones,filter);
        loadEngine();
    }

    private void loadEngine(){
        int token=++engineGeneration;
        if(speech!=null){speech.shutdown();speech=null;}
        initialized=initFailed=false;
        language=null;
        engineName=SpeechSettings.resolvedEngine(this);
        if(LocalSpeechJob.internal(engineName)){
            initialized=true;
            return;
        }
        speech=new TextToSpeech(this,status->main.post(()->{
            if(speech==null||token!=engineGeneration)return;
            initialized=status==TextToSpeech.SUCCESS;
            initFailed=!initialized;
            if(initialized){
                speech.setAudioAttributes(attributes);
                SpeechSettings.apply(this,speech);
                speech.setOnUtteranceProgressListener(progress);
            }
            advance();
        }),engineName.isEmpty()?null:engineName);
    }

    @Override public int onStartCommand(Intent intent,int flags,int startId){
        String action=intent==null?null:intent.getAction();
        if(START.equals(action)){
            saveSpokenPosition();
            clearAudio();
            naturalBreaks=SpeechSettings.breaks(this);
            if(!SpeechSettings.resolvedEngine(this).equals(engineName))loadEngine();
            language=null;
            if(initialized&&speech!=null)SpeechSettings.apply(this,speech);
            queue.clear();
            inputEnded=inputFailed=false;
            sequence=0;
            session=intent.getStringExtra("session");
            timer=new SleepTimer();
            activeBook=intent.getStringExtra("book");
            active=this;
            if(activeBook!=null)positions(this).edit().remove(activeBook).apply();
            title=intent.getStringExtra("title");
            state=-1;
            media.setMetadata(new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE,title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST,getString(R.string.app_name)).build());
            media.setActive(true);
            playing=true;
            publish(PlaybackState.STATE_BUFFERING);
            advance();
        }else if(session==null){
            stopSelf(startId);
        }else if(REPOSITION.equals(action)&&reads(intent.getStringExtra("book"))){
            if(timer.expired(SystemClock.elapsedRealtime())){stopReading();return START_NOT_STICKY;}
            // Replace the input stream, leaving pause, audio focus and the sleep deadline intact.
            clearClips();
            queue.clear();
            lastSpoken=null;
            lastTiming=null;
            lastMarker=-1;
            inputEnded=inputFailed=false;
            sequence=0;
            session=intent.getStringExtra("session");
            state=-1;
            publish(playing&&!focusInterrupted?PlaybackState.STATE_BUFFERING:PlaybackState.STATE_PAUSED);
            advance();
        }else if(TIMER.equals(action)&&reads(intent.getStringExtra("book"))){
            if(timer.expired(SystemClock.elapsedRealtime()))stopReading();
            else{
                timer.set(intent.getIntExtra(TIMER,SleepTimer.OFF),SystemClock.elapsedRealtime());
                checkSleepTimer();
                broadcastStatus();
            }
        }else if(intent!=null&&(session.equals(intent.getStringExtra("session"))||
                (TOGGLE.equals(action)||PREVIOUS.equals(action)||NEXT.equals(action))&&reads(intent.getStringExtra("book")))){
            if(APPEND.equals(action)){
                String locale=intent.getStringExtra("language");
                String entry=intent.getStringExtra("entry");
                int index=intent.getIntExtra("index",-1);
                int chapter=intent.getIntExtra("chapter",index);
                ArrayList<String> parts=intent.getStringArrayListExtra("parts");
                ArrayList<String> anchors=intent.getStringArrayListExtra("anchors");
                int continuations=intent.getIntExtra("continuations",0);
                int paragraphs=intent.getIntExtra("paragraphs",0);
                boolean history=intent.getBooleanExtra("history",false);
                if(!inputEnded&&parts!=null&&anchors!=null&&parts.size()==anchors.size()&&entry!=null&&index>=0){
                    for(int i=0;i<parts.size();i++)queue.append(new Speech(parts.get(i),locale,entry,index,chapter,anchors.get(i),(paragraphs&(1<<i))!=0),
                        (continuations&(1<<i))!=0,history);
                    if(!history&&lastSpoken==null&&!queue.isEmpty()&&(!playing||focusInterrupted)){
                        lastSpoken=queue.select(queue.nextIndex());
                        broadcastStatus();
                    }
                }
                advance();
                if(session!=null)publish(state);
            }else if(FINISH.equals(action)){
                inputEnded=true;
                inputFailed=intent.getBooleanExtra("error",false);
                advance();
            }else if(TOGGLE.equals(action)){
                if(playing&&!focusInterrupted)pause();else play();
            }else if(PREVIOUS.equals(action)||NEXT.equals(action))skip(NEXT.equals(action));
            else if(STOP.equals(action))stopReading();
        }else if(STOP.equals(action)&&reads(intent.getStringExtra("book")))stopReading();
        return START_NOT_STICKY;
    }

    private void checkSleepTimer(){
        main.removeCallbacks(sleepTimeout);
        if(session==null||timer.mode()<=0)return;
        long now=SystemClock.elapsedRealtime();
        if(timer.expired(now))stopReading();
        else main.postDelayed(sleepTimeout,timer.remaining(now));
    }

    private boolean reachesChapterEnd(Speech next){
        return lastSpoken!=null&&next!=null&&timer.crossesChapter(lastSpoken.chapter,next.chapter);
    }

    private void skip(boolean forward){
        if(session==null)return;
        if(timer.expired(SystemClock.elapsedRealtime())){stopReading();return;}
        int target=queue.target(forward);
        if(target<0)return;
        Speech selected=queue.select(target);
        if(reachesChapterEnd(selected)){stopReading();return;}
        if(focusInterrupted)pause();
        clearClips();
        // While skipping, wait for the new clip's word markers before publishing its text.
        if(playing)advance();
        else{
            lastSpoken=selected;
            lastMarker=-1;
            publish(PlaybackState.STATE_PAUSED);
        }
        broadcastStatus();
    }

    private void advance(){
        if(session==null||!playing||focusInterrupted)return;
        // A paused device may have slept through the Handler deadline.
        if(timer.expired(SystemClock.elapsedRealtime())){stopReading();return;}
        if(player==null&&reachesChapterEnd(readySpeech!=null?readySpeech:
                synthesizingSpeech!=null?synthesizingSpeech:queue.peek())){stopReading();return;}
        // Keep the CPU awake through synthesis and player handoffs while the display is off.
        if(!wake.isHeld())wake.acquire(120_000);
        main.removeCallbacks(inputTimeout);
        if(initFailed){
            sendBroadcast(new Intent(STATUS).setPackage(getPackageName()).putExtra("missing-engine",activeBook));
            stopReading();
            return;
        }
        if(player==null&&ready!=null){
            if(!openAudio())return;
        }
        if(prepared&&!playerStarted){
            if(reachesChapterEnd(playingSpeech)){stopReading();return;}
            main.removeCallbacks(afterBreak);
            if(naturalBreaks&&completedAt>0&&lastSpoken!=null){
                long gap=remainingBreak(lastSpoken.chapter!=playingSpeech.chapter,playingSpeech.paragraphStart,
                    SystemClock.elapsedRealtime()-completedAt);
                if(gap>0){main.postDelayed(afterBreak,gap);return;}
            }
            completedAt=0;
            if(!focused){
                focused=audio.requestAudioFocus(focus)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
                if(!focused){pause();return;}
            }
            wake.acquire(120_000);
            player.start();
            if(LocalSpeechJob.DENIS.equals(engineName))LocalSpeechJob.applyPitch(player,SpeechSettings.pitch(this));
            playerStarted=true;
            queue.started(playingIndex);
            lastSpoken=playingSpeech;
            rememberMarker();
            if(state==PlaybackState.STATE_PLAYING)broadcastStatus();
            publish(PlaybackState.STATE_PLAYING);
        }
        if(initialized&&synthesizing==null&&ready==null&&!queue.isEmpty()&&!reachesChapterEnd(queue.peek())){
            synthesizingIndex=queue.nextIndex();
            synthesize(queue.take());
        }
        if(session==null||player!=null)return;
        if(synthesizing!=null){publish(PlaybackState.STATE_BUFFERING);return;}
        if(inputEnded&&queue.isEmpty()){
            if(inputFailed)fail(getString(R.string.prepare_speech_failed));
            else if(sequence==0)fail(getString(R.string.no_text_to_read));
            else stopReading();
        }else{
            publish(PlaybackState.STATE_BUFFERING);
            main.postDelayed(inputTimeout,30_000);
        }
    }

    private boolean openAudio(){
        playingFile=ready;
        ready=null;
        playingSpeech=readySpeech;
        playingIndex=readyIndex;
        playingTiming=readyTiming;
        readyTiming=null;
        readySpeech=null;
        MediaPlayer clip=new MediaPlayer();
        player=clip;
        clip.setAudioAttributes(attributes);
        clip.setOnPreparedListener(preparedClip->{
            if(preparedClip!=player)return;
            prepared=true;
            advance();
        });
        clip.setOnCompletionListener(completed->{
            if(completed!=player)return;
            rememberMarker();
            completedAt=SystemClock.elapsedRealtime();
            closePlayer();
            advance();
        });
        clip.setOnErrorListener((failed,what,extra)->{
            if(failed==player)fail(getString(R.string.speech_playback_failed));
            return true;
        });
        try(FileInputStream input=new FileInputStream(playingFile)){
            clip.setDataSource(input.getFD());
            clip.prepareAsync();
            return true;
        }catch(IOException|IllegalStateException e){
            fail(getString(R.string.speech_playback_failed));
            return false;
        }
    }

    private void synthesize(Speech next){
        String tag=next.language==null?"":next.language;
        if(!tag.equals(language)){
            if(speech==null&&!LocalSpeechJob.supports(tag)){
                fail(getString(R.string.speech_local_language));return;
            }
            if(speech!=null&&!SpeechSettings.selectLanguage(speech,tag,SpeechSettings.voice(this))){
                fail(getString(R.string.book_voice_unavailable));return;
            }
            language=tag;
        }
        try{synthesizing=File.createTempFile("read-aloud-",".wav",getCacheDir());}
        catch(IOException e){fail(getString(R.string.prepare_speech_audio_failed));return;}
        synthesizingSpeech=next;
        synthesizingTiming=new SpeechTiming();
        utterance=session+":"+(++sequence);
        wake.acquire(120_000);
        main.postDelayed(speechTimeout,120_000);
        if(speech==null){
            String id=utterance;
            local.start(this,engineName,synthesizing,next.text,SpeechSettings.rate(this),SpeechSettings.pitch(this),timing->{
                if(timing==null){progress.onError(id);return;}
                synthesizingTiming=timing;
                progress.onDone(id);
            });
        }else if(speech.synthesizeToFile(next.text,null,synthesizing,utterance)==TextToSpeech.ERROR)
            fail(getString(R.string.speak_text_failed));
    }

    private final UtteranceProgressListener progress=new UtteranceProgressListener(){
        @Override public void onStart(String id){}
        @Override public void onBeginSynthesis(String id,int hz,int format,int channels){
            main.post(()->{if(id.equals(utterance))synthesizingTiming.sampleRate(hz);});
        }
        @Override public void onRangeStart(String id,int start,int end,int frame){
            main.post(()->{if(id.equals(utterance))synthesizingTiming.add(start,end,frame);});
        }
        @Override public void onDone(String id){ main.post(()->{
            if(!id.equals(utterance))return;
            main.removeCallbacks(speechTimeout);
            utterance=null;
            ready=synthesizing;
            synthesizing=null;
            readySpeech=synthesizingSpeech;
            readyIndex=synthesizingIndex;
            readyTiming=synthesizingTiming;
            readyTiming.finish(readySpeech.text.length());
            synthesizingTiming=null;
            synthesizingSpeech=null;
            advance();
        }); }
        @Override public void onError(String id){ main.post(()->{
            if(id.equals(utterance))fail(getString(R.string.speak_text_failed));
        }); }
        @Override public void onError(String id,int code){ onError(id); }
    };

    private Object settingsPause;
    static Runnable pauseForSettings(){
        ReadAloudService service=active;
        if(service==null||!service.playing||service.focusInterrupted)return ()->{};
        service.pause();
        Object token=new Object();
        service.settingsPause=token;
        return ()->{
            if(active==service&&service.settingsPause==token)service.play();
        };
    }

    private void play(){
        settingsPause=null;
        if(session==null||(playing&&!focusInterrupted))return;
        if(focusInterrupted)abandonFocus();
        playing=true;
        advance();
    }

    private void onAudioFocusChanged(int change){
        if(!focused||!playing)return;
        if(change==AudioManager.AUDIOFOCUS_GAIN){
            if(focusInterrupted){ focusInterrupted=false;advance(); }
        }else if(change==AudioManager.AUDIOFOCUS_LOSS){
            Log.i(TAG,"Audio focus lost");
            pause();
        }else if(change==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT||
                change==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK){
            Log.i(TAG,"Audio focus interrupted");
            focusInterrupted=true;
            pausePlayer();
            publish(PlaybackState.STATE_PAUSED);
        }
    }

    private void pause(){
        settingsPause=null;
        if(session==null||!playing)return;
        playing=false;
        pausePlayer();
        abandonFocus();
        publish(PlaybackState.STATE_PAUSED);
    }

    private void pausePlayer(){
        main.removeCallbacks(afterBreak);
        rememberMarker();
        if(playerStarted){ player.pause();playerStarted=false; }
        main.removeCallbacks(inputTimeout);
        releaseWake();
    }

    private void closePlayer(){
        prepared=playerStarted=false;
        playingSpeech=null;
        if(player!=null){ player.release();player=null; }
        if(playingFile!=null){ playingFile.delete();playingFile=null; }
    }

    private void clearAudio(){
        settingsPause=null;
        main.removeCallbacks(sleepTimeout);
        clearClips();
        abandonFocus();
    }

    private void clearClips(){
        main.removeCallbacks(afterBreak);
        completedAt=0;
        main.removeCallbacks(inputTimeout);
        cancelPreparation();
        closePlayer();
        playingTiming=null;
        releaseWake();
    }

    static void settingsChanged(){
        if(active!=null)active.refreshSpeechSettings();
    }

    private void refreshSpeechSettings(){
        if(session==null)return;
        naturalBreaks=SpeechSettings.breaks(this);
        language=null;
        if(readySpeech!=null||synthesizingSpeech!=null){
            queue.retry(readySpeech!=null?readyIndex:synthesizingIndex);
            cancelPreparation();
        }
        if(!SpeechSettings.resolvedEngine(this).equals(engineName)||initFailed)loadEngine();
        else if(initialized&&speech!=null)SpeechSettings.apply(this,speech);
        advance();
    }

    private void cancelPreparation(){
        main.removeCallbacks(speechTimeout);
        utterance=null;
        local.cancel();
        if(initialized&&speech!=null)speech.stop();
        if(synthesizing!=null){ synthesizing.delete();synthesizing=null; }
        if(ready!=null){ ready.delete();ready=null; }
        synthesizingSpeech=readySpeech=null;
        readyTiming=synthesizingTiming=null;
    }

    private void abandonFocus(){
        focusInterrupted=false;
        if(focused){ audio.abandonAudioFocusRequest(focus);focused=false; }
    }

    private void releaseWake(){ if(wake.isHeld())wake.release(); }

    // Only the active MediaSession's MediaStyle notification is posted here.
    // Android exempts media session notifications from POST_NOTIFICATIONS.
    @android.annotation.SuppressLint("NotificationPermission")
    private void publish(int next){
        if(next!=PlaybackState.STATE_PLAYING&&next!=PlaybackState.STATE_BUFFERING&&next!=PlaybackState.STATE_PAUSED)return;
        boolean previous=queue.target(false)>=0,following=queue.target(true)>=0;
        if(state==next&&canPrevious==previous&&canNext==following)return;
        canPrevious=previous;
        canNext=following;
        state=next;
        broadcastStatus();
        boolean canPause=playing&&!focusInterrupted;
        long actions=PlaybackState.ACTION_STOP|PlaybackState.ACTION_PLAY_PAUSE|
            (canPause?PlaybackState.ACTION_PAUSE:PlaybackState.ACTION_PLAY);
        if(canPrevious)actions|=PlaybackState.ACTION_SKIP_TO_PREVIOUS;
        if(canNext)actions|=PlaybackState.ACTION_SKIP_TO_NEXT;
        media.setPlaybackState(new PlaybackState.Builder().setActions(actions)
            .setState(next==PlaybackState.STATE_PLAYING?PlaybackState.STATE_PLAYING:
                next==PlaybackState.STATE_PAUSED?PlaybackState.STATE_PAUSED:PlaybackState.STATE_BUFFERING,
                PlaybackState.PLAYBACK_POSITION_UNKNOWN,next==PlaybackState.STATE_PLAYING?1f:0f)
            .addCustomAction(STOP,getString(R.string.stop),android.R.drawable.ic_menu_close_clear_cancel).build());
        int icon=canPause?android.R.drawable.ic_media_pause:android.R.drawable.ic_media_play;
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,LibraryHomeActivity.class)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_IMMUTABLE);
        Notification notification=new Notification.Builder(this,CHANNEL).setSmallIcon(ru.readex.reader.R.drawable.book)
            .setContentTitle(title).setContentText(state==PlaybackState.STATE_BUFFERING?getString(R.string.preparing_text):getString(R.string.reading_aloud))
            .setContentIntent(open).setOngoing(canPause).setOnlyAlertOnce(true).setDeleteIntent(command(STOP))
            .addAction(new Notification.Action.Builder(android.R.drawable.ic_media_previous,getString(R.string.previous_sentence),command(PREVIOUS)).build())
            .addAction(new Notification.Action.Builder(icon,canPause?getString(R.string.pause):getString(R.string.resume),command(TOGGLE)).build())
            .addAction(new Notification.Action.Builder(android.R.drawable.ic_media_next,getString(R.string.next_sentence),command(NEXT)).build())
            .addAction(new Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel,getString(R.string.stop),command(STOP)).build())
            .setStyle(new Notification.MediaStyle().setMediaSession(media.getSessionToken()).setShowActionsInCompactView(0,1,2))
            .build();
        if(!foreground){startForeground(NOTIFICATION,notification);foreground=true;}
        else getSystemService(NotificationManager.class).notify(NOTIFICATION,notification);
    }

    private PendingIntent command(String action){
        Intent intent=new Intent(this,ReadAloudService.class).setAction(action).putExtra("session",session);
        return PendingIntent.getService(this,0,intent,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private void fail(String message){
        Log.w(TAG,message);
        Toast.makeText(this,message,Toast.LENGTH_SHORT).show();
        stopReading();
    }

    private void broadcastStatus(){ sendBroadcast(new Intent(STATUS).setPackage(getPackageName())); }

    private SpeechTiming lastTiming;
    private int rememberMarker(){
        if(!playerStarted||playingSpeech!=lastSpoken)return 0;
        int millis=player.getCurrentPosition();
        lastTiming=playingTiming;
        lastMarker=playingTiming.at(millis);
        return millis;
    }
    long updateReader(WebProgress sink){
        int millis=rememberMarker();
        sink.show(playing&&!focusInterrupted,canPrevious,canNext,lastSpoken==null?null:cursor());
        return playerStarted?playingTiming.nextDelay(lastMarker,millis):0;
    }
    interface WebProgress {void show(boolean playing,boolean previous,boolean next,String cursor);}
    private String cursor(){
        int start=lastMarker<0?0:lastTiming.start(lastMarker);
        int end=lastMarker<0?lastSpoken.text.length():lastTiming.end(lastMarker);
        return "{\"index\":"+lastSpoken.index+",\"entry\":"+JSONObject.quote(lastSpoken.entry)+
            ",\"cfi\":"+JSONObject.quote(lastSpoken.cfi)+",\"session\":"+JSONObject.quote(session)+
            ",\"start\":"+start+",\"end\":"+end+"}";
    }
    private void saveSpokenPosition(){
        if(activeBook==null||lastSpoken==null)return;
        rememberMarker();
        positions(this).edit().putString(activeBook,cursor()).apply();
        lastSpoken=null;
        lastTiming=null;
        lastMarker=-1;
    }

    private void stopReading(){
        saveSpokenPosition();
        clearAudio();
        session=null;
        activeBook=null;
        active=null;
        timer=null;
        playing=false;
        queue.clear();
        media.setActive(false);
        if(foreground){ stopForeground(STOP_FOREGROUND_REMOVE);foreground=false; }
        broadcastStatus();
        stopSelf();
    }

    @Override public IBinder onBind(Intent intent){ return null; }

    @Override public void onDestroy(){
        if(session!=null)stopReading();
        main.removeCallbacksAndMessages(null);
        unregisterReceiver(headphones);
        if(speech!=null){ speech.shutdown();speech=null; }
        media.release();
        super.onDestroy();
    }
}
