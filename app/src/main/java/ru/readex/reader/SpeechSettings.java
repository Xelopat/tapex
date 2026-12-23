package ru.readex.reader;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.provider.Settings;
import android.speech.tts.TextToSpeech;
import android.speech.tts.Voice;
import java.util.Locale;
import android.widget.Button;
import android.widget.Switch;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

/** Rate and pitch use Android's percentage units. Never write system preferences. */
final class SpeechSettings {
    private static final String RATE="rate", PITCH="pitch";
    private static SharedPreferences prefs(Context context){
        return context.getSharedPreferences("read-aloud",Context.MODE_PRIVATE);
    }

    private static int value(Context context,String key){
        int system=Settings.Secure.getInt(context.getContentResolver(),"tts_default_"+key,100);
        return prefs(context).getInt(key,system);
    }

    static void apply(Context context,TextToSpeech speech){
        speech.setSpeechRate(rate(context)/100f);
        speech.setPitch(pitch(context)/100f);
    }

    static int rate(Context context){return value(context,RATE);}
    static int pitch(Context context){return value(context,PITCH);}

    static String engine(Context context){
        String name=prefs(context).getString("engine","");
        // Never pass a removed or unavailable internal voice ID to Android TTS.
        return name.startsWith("internal:")&&!LocalSpeechJob.internal(name)?"":name;
    }
    static String voice(Context context){return prefs(context).getString("voice","");}
    static String resolve(Context context,String preference){
        if(!preference.isEmpty())return preference;
        try{
            String system=Settings.Secure.getString(context.getContentResolver(),"tts_default_synth");
            return system==null?"":system.trim();
        }catch(SecurityException unavailable){return "";}
    }

    static String resolvedEngine(Context context){return resolve(context,engine(context));}
    static boolean breaks(Context context){return prefs(context).getBoolean("breaks",true);}

    static boolean selectLanguage(TextToSpeech speech,String language,String selected){
        if(!selected.isEmpty()){
            java.util.Set<Voice> voices=speech.getVoices();
            String lang=language==null?"":Locale.forLanguageTag(language).getLanguage();
            // A local choice must not silently fall back to a network voice.
            if(voices==null)return false;
            Voice otherLanguage=null;
            boolean found=false;
            for(Voice v:voices){
                if(!SpeechVoices.installed(v))continue;
                boolean matches=lang.isEmpty()||lang.equals(v.getLocale().getLanguage());
                if(v.getName().equals(selected)){
                    if(matches)return speech.setVoice(v)==TextToSpeech.SUCCESS;
                    found=true;
                }else if(matches&&(otherLanguage==null||v.getQuality()>otherLanguage.getQuality()))otherLanguage=v;
            }
            return found&&otherLanguage!=null&&speech.setVoice(otherLanguage)==TextToSpeech.SUCCESS;
        }
        Voice preferred=speech.getDefaultVoice();
        if(language==null||language.isEmpty())return preferred==null||speech.setVoice(preferred)==TextToSpeech.SUCCESS;
        Locale locale=Locale.forLanguageTag(language);
        if(preferred!=null&&preferred.getLocale().getLanguage().equals(locale.getLanguage()))
            return speech.setVoice(preferred)==TextToSpeech.SUCCESS;
        return speech.setLanguage(locale)>=TextToSpeech.LANG_AVAILABLE;
    }

    static void openSystem(android.app.Activity host){
        try{host.startActivity(new Intent("com.android.settings.TTS_SETTINGS"));}
        catch(ActivityNotFoundException|SecurityException unavailable){
            try{host.startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS));}
            catch(ActivityNotFoundException|SecurityException missing){
                Toast.makeText(host,R.string.tts_unavailable,Toast.LENGTH_SHORT).show();
            }
        }
    }

    static final class Page {
        private final ReadingSettingsActivity host;
        private final SharedPreferences saved;
        private final SpeechPreview preview;
        private final SpeechVoices voices;
        private final Switch defaults,pauses;
        private final LinearLayout custom;
        private final SeekBar rate,pitch;
        private boolean dirty;

        Page(ReadingSettingsActivity host,LinearLayout form){
            this.host=host;
            saved=prefs(host);
            preview=new SpeechPreview(host);
            TextView voice=host.navigationRow(R.string.speech_voice,"",this::chooseVoice);
            defaults=toggle(form,R.string.speech_defaults,!saved.contains(RATE));
            custom=new LinearLayout(host);
            custom.setOrientation(LinearLayout.VERTICAL);
            form.addView(custom,-1,-2);
            rate=host.slider(custom,host.getString(R.string.speech_rate),10,60,value(host,RATE)/5,
                n->n*5+"%",n->dirty=true);
            pitch=host.slider(custom,host.getString(R.string.speech_pitch),10,40,value(host,PITCH)/5,
                n->n*5+"%",n->dirty=true);
            updateDefaults();
            defaults.setOnCheckedChangeListener((box,system)->{
                dirty=true;
                updateDefaults();
            });
            pauses=toggle(form,R.string.speech_breaks,breaks(host));
            pauses.setOnCheckedChangeListener((box,checked)->dirty=true);

            Button listen=new Button(host);
            listen.setText(R.string.speech_preview);
            listen.setAllCaps(false);
            host.bindAppearance(listen,a->{
                listen.setTextColor(a.paper);
                android.graphics.drawable.GradientDrawable shape=new android.graphics.drawable.GradientDrawable();
                shape.setColor(a.accent);
                shape.setCornerRadius(host.dp(12));
                listen.setBackgroundTintList(null);
                listen.setBackground(new android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(a.pressed),shape,null));
                listen.setPadding(host.dp(18),host.dp(7),host.dp(18),host.dp(7));
            });
            listen.setStateListAnimator(null);
            SpeechVoices.Listen sample=(button,pkg,id)->preview.toggle(button,pkg,id,
                defaults.isChecked()?systemValue(RATE):rate.getProgress()*5,
                defaults.isChecked()?systemValue(PITCH):pitch.getProgress()*5);
            voices=new SpeechVoices(host,preview,voice,saved,sample,()->dirty=true);
            listen.setOnClickListener(v->sample.sample(listen,voices.engine,voices.voice));
            listen.setMinHeight(host.dp(48));
            android.widget.LinearLayout.LayoutParams box=new android.widget.LinearLayout.LayoutParams(-2,-2);
            box.gravity=android.view.Gravity.END;
            form.addView(listen,box);

            TextView help=new TextView(host);
            help.setText(R.string.speech_help);
            help.setTextSize(14);
            host.themedText(help,Surface.MUTED,android.graphics.Typeface.NORMAL);
            help.setPadding(0,host.dp(8),0,host.dp(12));
            form.addView(help);
            host.navigationRow(R.string.speech_system,null,()->openSystem(host));
        }

        private void chooseVoice(){voices.engines();}

        private Switch toggle(LinearLayout form,int label,boolean checked){
            Switch control=new Switch(host);
            control.setText(label);
            control.setTextSize(16);
            control.setMinHeight(host.dp(52));
            control.setSwitchPadding(host.dp(12));
            control.setChecked(checked);
            host.themedSwitch(control);
            form.addView(control,-1,-2);
            return control;
        }

        private int systemValue(String key){
            return Settings.Secure.getInt(host.getContentResolver(),"tts_default_"+key,100);
        }

        void updateDefaults(){
            boolean system=defaults.isChecked();
            custom.setVisibility(system?android.view.View.GONE:android.view.View.VISIBLE);
            if(system){
                rate.setProgress(systemValue(RATE)/5);
                pitch.setProgress(systemValue(PITCH)/5);
            }
        }

        void pause(){
            preview.stop();
            if(!dirty)return;
            SharedPreferences.Editor edit=saved.edit();
            if(defaults.isChecked())edit.remove(RATE).remove(PITCH);
            else edit.putInt(RATE,rate.getProgress()*5).putInt(PITCH,pitch.getProgress()*5);
            voices.save(edit);
            edit.putBoolean("breaks",pauses.isChecked()).apply();
            dirty=false;
            ReadAloudService.settingsChanged();
        }

        void close(){
            pause();
            voices.close();
        }
    }
}
