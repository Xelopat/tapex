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
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.ScrollView;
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
        if(LocalSpeechJob.DENIS.equals(engine))summary.setText(R.string.speech_denis);
        else if(LocalSpeechJob.ENGINE.equals(engine))summary.setText(R.string.speech_local);
        else summary.setText(label.isEmpty()?systemLabel():label);
    }

    private String systemLabel(){
        String pkg=SpeechSettings.resolve(host,"");
        String title=host.getString(R.string.speech_auto);
        return pkg.isEmpty()?title:title+" · "+engineTitle(pkg,pkg);
    }

    private static String engineTitle(String pkg,String fallback){
        if(pkg.equals("com.google.android.tts"))return "Google TTS";
        if(pkg.equals("com.samsung.SMT"))return "Samsung TTS";
        return fallback;
    }

    void engines(){
        if(probe!=null)return;
        preview.stop();
        Map<String,String> names=new LinkedHashMap<>();
        names.put("",systemLabel());
        if(DenisVoice.AVAILABLE)names.put(LocalSpeechJob.DENIS,host.getString(R.string.speech_denis));
        names.put(LocalSpeechJob.ENGINE,host.getString(R.string.speech_local));
        for(ResolveInfo info:host.getPackageManager().queryIntentServices(
                new Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE),0)){
            if(!info.serviceInfo.exported)continue;
            String pkg=info.serviceInfo.packageName;
            names.put(pkg,engineTitle(pkg,info.loadLabel(host.getPackageManager()).toString()));
        }
        List<String> packages=new ArrayList<>(names.keySet());
        picker=host.dialog().setTitle(R.string.speech_engine).setSingleChoiceItems(
            names.values().toArray(new String[0]),packages.indexOf(engine),(dialog,index)->{
                dialog.dismiss();
                if(index==0){engine=voice=label="";showLabel();changed.run();}
                else if(LocalSpeechJob.internal(packages.get(index)))localVoice(packages.get(index));
                else probe(packages.get(index),names.get(packages.get(index)));
            }).setNegativeButton(android.R.string.cancel,null).show();
    }

    private void localVoice(String id){
        boolean denis=LocalSpeechJob.DENIS.equals(id);
        if(!VoicePacks.ready(host,denis)){
            int mb=denis?(VoicePacks.ready(host,false)?64:85):22;
            picker=host.dialog().setTitle(denis?R.string.speech_denis:R.string.speech_local)
                .setMessage(host.getString(R.string.speech_pack,mb))
                .setNegativeButton(android.R.string.cancel,null)
                .setPositiveButton(R.string.speech_download,(d,i)->download(id,denis)).show();
            return;
        }
        picker=host.dialog().setTitle(denis?R.string.speech_denis:R.string.speech_local)
            .setMessage(denis?R.string.speech_denis_info:R.string.speech_local_info)
            .setNegativeButton(android.R.string.cancel,null)
            .setNeutralButton(R.string.speech_listen,null)
            .setPositiveButton(android.R.string.ok,(dialog,which)->{
                engine=id;
                voice=label="";
                showLabel();
                changed.run();
            }).setOnDismissListener(dialog->preview.stop()).show();
        Button sample=picker.getButton(AlertDialog.BUTTON_NEUTRAL);
        sample.setOnClickListener(v->listen.sample(sample,id,""));
    }

    private void download(String id,boolean denis){
        int token=++generation;
        picker=host.dialog().setTitle(denis?R.string.speech_denis:R.string.speech_local)
            .setMessage("0 %").setNegativeButton(android.R.string.cancel,null).show();
        AlertDialog loading=picker;
        Thread worker=new Thread(()->{
            try{
                VoicePacks.install(host.getApplicationContext(),denis,percent->main.post(()->{
                    if(token==generation&&loading.isShowing())loading.setMessage(
                        percent<0?host.getString(R.string.speech_index):percent+" %");
                }));
                main.post(()->{
                    if(token!=generation||!loading.isShowing())return;
                    loading.dismiss();
                    localVoice(id);
                });
            }catch(java.io.IOException|RuntimeException failure){
                main.post(()->{
                    if(token!=generation||!loading.isShowing())return;
                    loading.dismiss();
                    Toast.makeText(host,R.string.speech_download_failed,Toast.LENGTH_LONG).show();
                });
            }
        },"TapexVoiceDownload");
        loading.setOnDismissListener(d->worker.interrupt());
        worker.start();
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
            Voice preferred=voices==null?null:probe.getDefaultVoice();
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
            chooseInstalled(pkg,name,locale,local,preferred);
        }),pkg);
    }

    private void chooseInstalled(String pkg,String name,Locale locale,List<Voice> local,Voice preferred){
        ScrollView scroll=new ScrollView(host);
        LinearLayout list=new LinearLayout(host);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(host.dp(16),host.dp(8),host.dp(12),0);
        scroll.addView(list,-1,-2);
        RadioButton[] choices=new RadioButton[local.size()];
        String[] labels=new String[local.size()];
        int[] selected={0};
        boolean restoring=engine.equals(pkg)&&!voice.isEmpty();
        for(int i=0;i<local.size();i++){
            Voice item=local.get(i);
            boolean standard=preferred!=null&&preferred.getName().equals(item.getName());
            if(restoring?voice.equals(item.getName()):standard)selected[0]=i;
            String code=item.getName().replaceFirst("(?i)^.*-x-","")
                .replaceFirst("(?i)-local$","").toUpperCase(Locale.ROOT);
            labels[i]=host.getString(R.string.speech_variant,i+1);
            if(code.matches("[A-Z0-9]{2,6}"))labels[i]+=" · "+code;
            String region=item.getLocale().getDisplayCountry();
            String detail=standard?host.getString(R.string.speech_default_voice):
                region.isEmpty()?host.getString(R.string.speech_offline):region;
            LinearLayout row=new LinearLayout(host);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            RadioButton radio=choices[i]=new RadioButton(host);
            radio.setMinHeight(host.dp(64));
            radio.setPadding(host.dp(6),host.dp(6),host.dp(4),host.dp(6));
            android.text.SpannableString caption=new android.text.SpannableString(labels[i]+"\n"+detail);
            caption.setSpan(new android.text.style.RelativeSizeSpan(.83f),labels[i].length()+1,caption.length(),0);
            radio.setText(caption);
            host.bindAppearance(radio,a->{
                radio.setButtonTintList(android.content.res.ColorStateList.valueOf(a.accent));
                radio.setTextColor(a.ink);
                radio.setTypeface(a.typeface);
            });
            row.addView(radio,new LinearLayout.LayoutParams(0,-2,1));
            Button sample=new Button(host,null,android.R.attr.borderlessButtonStyle);
            sample.setAllCaps(false);
            sample.setMinHeight(host.dp(48));
            sample.setText(R.string.speech_listen);
            sample.setContentDescription(host.getString(R.string.speech_listen)+" · "+labels[i]);
            host.themedText(sample,Surface.GREEN,android.graphics.Typeface.BOLD);
            row.addView(sample,-2,-2);
            list.addView(row,-1,-2);
            final int index=i;
            Runnable select=()->{
                choices[selected[0]].setChecked(false);
                selected[0]=index;
                radio.setChecked(true);
            };
            radio.setOnClickListener(v->{preview.stop();select.run();});
            sample.setOnClickListener(v->{select.run();listen.sample(sample,pkg,item.getName());});
        }
        choices[selected[0]].setChecked(true);
        picker=host.dialog().setTitle(name+" · "+locale.getDisplayLanguage()).setView(scroll)
            .setNegativeButton(android.R.string.cancel,null)
            .setPositiveButton(R.string.speech_choose,(dialog,which)->{
                engine=pkg;
                voice=local.get(selected[0]).getName();
                label=name+" · "+labels[selected[0]];
                showLabel();
                changed.run();
            }).setOnDismissListener(dialog->preview.stop()).show();
        scroll.post(()->scroll.scrollTo(0,Math.max(0,
            ((android.view.View)choices[selected[0]].getParent()).getTop()-scroll.getHeight()/3)));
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
