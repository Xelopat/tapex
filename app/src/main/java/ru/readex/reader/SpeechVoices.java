package ru.readex.reader;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ResolveInfo;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Only confirmed voice selections change the settings page. */
final class SpeechVoices {
    private final ReadingSettingsActivity host;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final TextView summary;
    private final SpeechPreview preview;
    interface Listen {void sample(Button button,String engine,String voice);}
    private final Listen listen;
    private final Runnable changed;
    private AlertDialog picker;
    private TextToSpeech probe;
    private int generation;
    String engine,voice;
    private String label;

    SpeechVoices(ReadingSettingsActivity host,SpeechPreview preview,TextView summary,SharedPreferences prefs,Listen listen,Runnable changed){
        this.changed=changed;
        this.listen=listen;
        this.host=host;
        this.preview=preview;
        this.summary=summary;
        engine=SpeechSettings.engine(host);
        voice=SpeechSettings.voice(host);
        label=prefs.getString("voiceLabel","");
        showLabel();
    }

    private void showLabel(){
        if(LocalSpeechJob.ENGINE.equals(engine))summary.setText(R.string.speech_local);
        else summary.setText(label.isEmpty()?host.getString(R.string.speech_auto):label);
    }

    void engines(){
        if(probe!=null)return;
        preview.stop();
        Map<String,String> names=new LinkedHashMap<>();
        names.put("",host.getString(R.string.speech_auto));
        names.put(LocalSpeechJob.ENGINE,host.getString(R.string.speech_local));
        for(ResolveInfo info:host.getPackageManager().queryIntentServices(
                new Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE),0)){
            if(!info.serviceInfo.exported)continue;
            String pkg=info.serviceInfo.packageName;
            names.put(pkg,pkg.equals("com.google.android.tts")?"Google TTS":
                pkg.equals("com.samsung.SMT")?"Samsung TTS":info.loadLabel(host.getPackageManager()).toString());
        }
        List<String> packages=new ArrayList<>(names.keySet());
        picker=host.dialog().setTitle(R.string.speech_engine).setSingleChoiceItems(
            names.values().toArray(new String[0]),packages.indexOf(engine),(dialog,index)->{
                dialog.dismiss();
                if(index==0){engine=voice=label="";showLabel();changed.run();}
                else if(LocalSpeechJob.ENGINE.equals(packages.get(index)))localVoice();
                else probe(packages.get(index),names.get(packages.get(index)));
            }).setNegativeButton(android.R.string.cancel,null).show();
    }

    private void localVoice(){
        picker=host.dialog().setTitle(R.string.speech_local).setMessage(R.string.speech_local_info)
            .setNegativeButton(android.R.string.cancel,null)
            .setNeutralButton(R.string.speech_listen,null)
            .setPositiveButton(android.R.string.ok,(dialog,which)->{
                engine=LocalSpeechJob.ENGINE;
                voice=label="";
                showLabel();
                changed.run();
            }).setOnDismissListener(dialog->preview.stop()).show();
        Button sample=picker.getButton(AlertDialog.BUTTON_NEUTRAL);
        sample.setOnClickListener(v->listen.sample(sample,LocalSpeechJob.ENGINE,""));
    }

    static boolean installed(Voice v){
        return !v.isNetworkConnectionRequired()&&(v.getFeatures()==null||
            !v.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED));
    }

    private void probe(String pkg,String name){
        summary.setText(R.string.speech_loading);
        int token=++generation;
        main.postDelayed(()->{
            if(token!=generation)return;
            closeProbe();
            Toast.makeText(host,R.string.tts_timeout,Toast.LENGTH_SHORT).show();
        },10000);
        probe=new TextToSpeech(host,status->main.post(()->{
            if(token!=generation)return;
            Set<Voice> voices=status==TextToSpeech.SUCCESS?probe.getVoices():null;
            closeProbe();
            if(host.isFinishing()||host.isDestroyed())return;
            String tag=host.getIntent().getStringExtra("speechLanguage");
            Locale locale=tag==null||tag.isEmpty()?Locale.getDefault():Locale.forLanguageTag(tag);
            List<Voice> local=new ArrayList<>();
            if(voices!=null)for(Voice v:voices)if(installed(v)&&v.getLocale().getLanguage().equals(locale.getLanguage()))
                local.add(v);
            local.sort(Comparator.comparingInt(Voice::getQuality).reversed().thenComparing(Voice::getName));
            if(local.isEmpty()){
                picker=host.dialog().setTitle(name).setMessage(host.getString(R.string.speech_missing,locale.getDisplayLanguage()))
                    .setPositiveButton(android.R.string.ok,null).show();
                return;
            }
            boolean sameLocale=local.stream().allMatch(v->v.getLocale().equals(local.get(0).getLocale()));
            String[] labels=new String[local.size()];
            int selected=0;
            for(int i=0;i<local.size();i++){
                Voice item=local.get(i);
                labels[i]=host.getString(R.string.speech_variant,i+1);
                if(!sameLocale)labels[i]+=" — "+item.getLocale().toLanguageTag();
                if(engine.equals(pkg)&&voice.equals(item.getName()))selected=i;
            }
            String title=name+" — "+locale.getDisplayLanguage();
            picker=host.dialog().setTitle(title)
                .setSingleChoiceItems(labels,selected,(dialog,index)->preview.stop())
                .setNegativeButton(android.R.string.cancel,null)
                .setNeutralButton(R.string.speech_listen,null)
                .setPositiveButton(android.R.string.ok,(dialog,which)->{
                    int index=((AlertDialog)dialog).getListView().getCheckedItemPosition();
                    if(index<0||index>=local.size())return;
                    engine=pkg;
                    voice=local.get(index).getName();
                    label=name+" "+(index+1);
                    showLabel();
                    changed.run();
                }).setOnDismissListener(dialog->preview.stop()).show();
            AlertDialog choices=picker;
            Button sample=choices.getButton(AlertDialog.BUTTON_NEUTRAL);
            sample.setOnClickListener(v->{
                int index=choices.getListView().getCheckedItemPosition();
                if(index>=0&&index<local.size())listen.sample(sample,pkg,local.get(index).getName());
            });
        }),pkg);
    }

    void save(SharedPreferences.Editor editor){
        editor.putString("engine",engine).putString("voice",voice).putString("voiceLabel",label);
    }

    private void closeProbe(){
        generation++;
        main.removeCallbacksAndMessages(null);
        if(probe!=null){probe.shutdown();probe=null;}
        showLabel();
    }

    void close(){
        closeProbe();
        if(picker!=null)picker.dismiss();
    }
}
