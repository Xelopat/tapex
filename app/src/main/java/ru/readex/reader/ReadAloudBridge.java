package ru.readex.reader;

import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.SharedPreferences;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.UUID;

final class ReadAloudBridge {
    private final ReaderActivity host;
    private final WebView web;
    private final String book, title;
    private WebMessagePort port;
    private String session;
    private AlertDialog timerDialog;
    private boolean visible;
    private String lastPlayback;
    private final Runnable tick=this::syncPlayback;
    private final BroadcastReceiver status=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){
            ReadAloudService service=ReadAloudService.forBook(book);
            if(service==null)closePort();
            if(visible)refresh();
            if(book.equals(intent.getStringExtra("missing-engine"))){
                if(!visible||host.isFinishing()){
                    android.widget.Toast.makeText(host,R.string.tts_unavailable,android.widget.Toast.LENGTH_SHORT).show();
                    return;
                }
                host.dialog().setTitle(R.string.tts_unavailable).setMessage(R.string.speech_retry_hint)
                    .setPositiveButton(R.string.speech_setup,(d,w)->SpeechSettings.openSystem(host))
                    .setNeutralButton(R.string.net_retry,(d,w)->toggle())
                    .setNegativeButton(android.R.string.cancel,null).show();
            }
        }
    };

    ReadAloudBridge(ReaderActivity host,WebView web,String book,String title){
        this.host=host;this.web=web;this.book=book;this.title=title;
        IntentFilter filter=new IntentFilter(ReadAloudService.STATUS);
        androidx.core.content.ContextCompat.registerReceiver(host,status,filter,
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED);
    }

    void refresh(){
        lastPlayback=null;
        SleepTimer timer=ReadAloudService.timerFor(book);
        if(timer==null&&timerDialog!=null)timerDialog.dismiss();
        web.evaluateJavascript("globalThis.setReadAloudActive?.("+(timer!=null)+","+
            (timer!=null&&timer.mode()!=SleepTimer.OFF)+")",null);
        syncPlayback();
        String position=ReadAloudService.finishedPosition(host,book);
        if(position!=null)web.evaluateJavascript("globalThis.resumeAfterSpeech?.(JSON.parse("+JSONObject.quote(position)+"))",null);
    }

    void setVisible(boolean value){
        visible=value;
        lastPlayback=null;
        syncPlayback();
    }

    private void syncPlayback(){
        web.removeCallbacks(tick);
        ReadAloudService service=ReadAloudService.forBook(book);
        if(!visible||service==null)return;
        long delay=service.updateReader((playing,previous,next,cursor)->{
            String playback="globalThis.speechPlayback?.("+playing+","+previous+","+next+","+cursor+")";
            if(!playback.equals(lastPlayback))web.evaluateJavascript(playback,null);
            lastPlayback=playback;
        });
        if(delay>0)web.postDelayed(tick,delay);
    }

    void touch(boolean pressed){
        if(visible&&ReadAloudService.reads(book))
            web.evaluateJavascript("globalThis.speechTouch?.("+pressed+")",null);
    }

    void transport(String action){
        if("paragraph".equals(action)&&ReadAloudService.reads(book)){
            closePort();
            prepare(true);
            return;
        }
        if(ReadAloudService.reads(book)&&(ReadAloudService.PREVIOUS.equals(action)||
            ReadAloudService.NEXT.equals(action)||ReadAloudService.TOGGLE.equals(action)))submit(command(action));
    }

    void chooseSleepTimer(){
        SleepTimer timer=ReadAloudService.timerFor(book);
        if(timer==null||timerDialog!=null)return;
        SharedPreferences prefs=host.getSharedPreferences("read-aloud",Context.MODE_PRIVATE);
        boolean enabled=timer.mode()!=SleepTimer.OFF;
        int selected=SleepTimer.optionIndex(enabled?timer.mode():prefs.getInt("lastTimer",30));
        String[] options=new String[SleepTimer.OPTIONS.length];
        for(int i=0;i<options.length;i++){
            int choice=SleepTimer.OPTIONS[i];
            options[i]=choice==SleepTimer.CHAPTER?host.getString(R.string.sleep_chapter):host.getString(R.string.short_minutes,choice);
        }
        String heading=host.getString(R.string.sleep_timer);
        if(timer.mode()>0)heading=host.getString(R.string.sleep_remaining,
            (timer.remaining(SystemClock.elapsedRealtime())+59_999)/60_000);
        AlertDialog.Builder builder=host.dialog().setTitle(heading)
            .setSingleChoiceItems(options,Math.max(0,selected),null)
            .setNegativeButton(R.string.cancel,null)
            .setPositiveButton(enabled?R.string.sleep_restart:R.string.sleep_start,(dialog,which)->{
                if(timer!=ReadAloudService.timerFor(book))return;
                int choice=SleepTimer.OPTIONS[((AlertDialog)dialog).getListView().getCheckedItemPosition()];
                prefs.edit().putInt("lastTimer",choice).apply();
                submit(command(ReadAloudService.TIMER).putExtra(ReadAloudService.TIMER,choice));
            });
        if(enabled)builder.setNeutralButton(R.string.sleep_disable,(dialog,which)->{
            if(timer==ReadAloudService.timerFor(book))
                submit(command(ReadAloudService.TIMER).putExtra(ReadAloudService.TIMER,SleepTimer.OFF));
        });
        timerDialog=builder.show();
        timerDialog.setOnDismissListener(dialog->timerDialog=null);
    }

    void positionApplied(String session){
        ReadAloudService.clearFinishedPosition(host,book,session);
    }

    void toggle(){
        if(ReadAloudService.reads(book)||port!=null){
            submit(command(ReadAloudService.STOP));
            closePort();
            return;
        }
        prepare(false);
    }

    private void prepare(boolean reposition){
        session=UUID.randomUUID().toString();
        try{
            if(reposition)host.startService(command(ReadAloudService.REPOSITION));
            else host.startForegroundService(command(ReadAloudService.START).putExtra("title",title));
            WebMessagePort[] channel=web.createWebMessageChannel();
            port=channel[0];
            port.setWebMessageCallback(new WebMessagePort.WebMessageCallback(){
                @Override public void onMessage(WebMessagePort source,WebMessage message){
                    if(source==port)receive(message.getData());
                }
            });
            web.postWebMessage(new WebMessage(reposition?"readex-seek-tts":"readex-start-tts",new WebMessagePort[]{channel[1]}),Uri.parse(ReaderActivity.ROOT));
        }catch(IllegalArgumentException|IllegalStateException|SecurityException e){
            submit(command(ReadAloudService.STOP));
            closePort();
            Toast.makeText(host,host.getString(R.string.start_read_aloud_failed),Toast.LENGTH_SHORT).show();
        }
    }

    private void receive(String data){
        try{
            if(data==null||data.length()>200_000)throw new JSONException("Invalid speech batch");
            JSONObject message=new JSONObject(data);
            if(message.optBoolean("done")){
                finish(message.optBoolean("error"));
                return;
            }
            JSONArray parts=message.getJSONArray("parts");
            if(parts.length()>12)throw new JSONException("Too many utterances");
            ArrayList<String> text=new ArrayList<>(parts.length());
            ArrayList<String> anchors=new ArrayList<>(parts.length());
            String entry=message.getString("entry");
            int index=message.getInt("index");
            int chapter=message.optInt("chapter",index);
            int continuations=0,paragraphs=0;
            if(index<0||entry.length()>16_384)throw new JSONException("Invalid speech location");
            for(int i=0;i<parts.length();i++){
                JSONObject utterance=parts.getJSONObject(i);
                String part=utterance.getString("text");
                String anchor=utterance.getString("cfi");
                if(part.length()>500)throw new JSONException("Utterance too long");
                if(!part.trim().isEmpty()){
                    if(utterance.optBoolean("continuation"))continuations|=1<<text.size();
                    if(utterance.optBoolean("paragraphStart"))paragraphs|=1<<text.size();
                    text.add(part);
                    anchors.add(anchor.length()<=4096?anchor:"");
                }
            }
            String language=message.optString("language");
            if(!text.isEmpty())submit(command(ReadAloudService.APPEND).putExtra("language",language)
                .putExtra("paragraphs",paragraphs).putExtra("continuations",continuations).putExtra("history",message.optBoolean("history"))
                .putExtra("index",index).putExtra("chapter",chapter).putExtra("entry",entry)
                .putStringArrayListExtra("parts",text).putStringArrayListExtra("anchors",anchors));
        }catch(JSONException e){finish(true);}
    }

    private Intent command(String action){
        return new Intent(host,ReadAloudService.class).setAction(action).putExtra("session",session).putExtra("book",book);
    }

    private void submit(Intent intent){
        try{host.startService(intent);}catch(IllegalStateException|SecurityException ignored){
            // The foreground session may have ended before the WebView sent its last batch.
        }
    }

    private void finish(boolean error){
        submit(command(ReadAloudService.FINISH).putExtra("error",error));
        closePort();
    }

    private void closePort(){
        if(port==null)return;
        try{port.postMessage(new WebMessage("cancel"));}catch(IllegalStateException ignored){}
        port.close();
        port=null;
        session=null;
    }

    void close(){
        setVisible(false);
        if(timerDialog!=null)timerDialog.dismiss();
        host.unregisterReceiver(status);
        if(port!=null)finish(true);
    }
}
