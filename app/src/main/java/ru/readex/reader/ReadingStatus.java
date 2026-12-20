package ru.readex.reader;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

import java.time.LocalDate;
import java.util.Collection;
import java.util.Iterator;
import java.util.Map;

final class ReadingStatus {
    static final String PROGRESS="progress:", READ="read:";
    static final String DATES="dates:";
    private final SharedPreferences prefs;

    ReadingStatus(Context context){prefs=context.getSharedPreferences("reading-status",Context.MODE_PRIVATE);}

    int progress(String id){return prefs.getInt(PROGRESS+id,-1);}
    boolean isRead(String id){return progress(id)==100||prefs.getBoolean(READ+id,false);}

    String dates(String id){return prefs.getString(DATES+id,"");}
    void syncDates(String id,String history){
        if(ReadingDates.valid(history)&&!history.equals(dates(id)))
            prefs.edit().putString(DATES+id,history).apply();
    }
    void syncProgress(String id,int value){
        // A remote completion did not happen today on this device.
        if(value>=0&&value<=100&&(progress(id)!=value||prefs.contains(READ+id)))
            prefs.edit().putInt(PROGRESS+id,value).remove(READ+id).apply();
    }

    void opened(String id,boolean known){
        String previous=dates(id);
        if(previous.isEmpty())prefs.edit().putString(DATES+id,
            ReadingDates.open(previous,known||progress(id)>=0,isRead(id),LocalDate.now())).apply();
    }

    void reread(String id){
        String previous=dates(id);
        String next=ReadingDates.reread(previous,LocalDate.now());
        if(!next.equals(previous))prefs.edit().putString(DATES+id,next).apply();
    }

    void copyStatus(String from,String to){
        if(from.equals(to))return;
        SharedPreferences.Editor change=prefs.edit();
        int progress=isRead(from)?100:progress(from);
        if(progress>=0)change.putInt(PROGRESS+to,progress).remove(READ+to);
        if(!dates(from).isEmpty())change.putString(DATES+to,dates(from));
        change.apply();
    }

    void saveProgress(String id,int value){
        if(value==100&&!isRead(id)){
            markFinished(java.util.Collections.singleton(id));
            return;
        }
        syncProgress(id,value);
    }

    void markFinished(Collection<String> ids){
        SharedPreferences.Editor change=prefs.edit();
        LocalDate today=LocalDate.now();
        for(String id:ids){
            String previous=dates(id);
            if(!isRead(id)||!previous.isEmpty())change.putString(DATES+id,ReadingDates.finish(previous,today));
            change.putInt(PROGRESS+id,100).remove(READ+id);
        }
        change.apply();
    }

    void remove(Collection<String> ids){
        SharedPreferences.Editor change=prefs.edit();
        for(String id:ids)change.remove(READ+id).remove(PROGRESS+id).remove(DATES+id);
        change.apply();
    }

    JSONObject backup() throws JSONException {
        JSONObject records=new JSONObject();
        for(Map.Entry<String,?> entry:prefs.getAll().entrySet()){
            String key=entry.getKey();
            if(key.startsWith(PROGRESS)||key.startsWith(READ)||key.startsWith(DATES))records.put(key,entry.getValue());
        }
        return validateBackup(records);
    }

    static JSONObject validateBackup(JSONObject records) throws JSONException {
        for(Iterator<String> keys=records.keys();keys.hasNext();){
            String key=keys.next();
            Object value=records.get(key);
            if(key.startsWith(PROGRESS)&&key.length()>PROGRESS.length()&&value instanceof Integer){
                int progress=(Integer)value;
                if(progress>=0&&progress<=100)continue;
            }
            if(key.startsWith(READ)&&key.length()>READ.length()&&value instanceof Boolean)continue;
            if(key.startsWith(DATES)&&key.length()>DATES.length()&&value instanceof String&&
                    ReadingDates.valid((String)value))continue;
            throw new JSONException("Invalid reading status");
        }
        return records;
    }

    void restoreBackup(JSONObject records){
        SharedPreferences.Editor change=prefs.edit();
        for(Iterator<String> keys=records.keys();keys.hasNext();){
            String key=keys.next();
            if(key.startsWith(DATES)){
                change.putString(key,records.optString(key));
            }else if(key.startsWith(PROGRESS)){
                change.putInt(key,records.optInt(key));
                String read=READ+key.substring(PROGRESS.length());
                if(!records.has(read))change.remove(read);
            }else{
                change.putBoolean(key,records.optBoolean(key));
                String progress=PROGRESS+key.substring(READ.length());
                if(!records.has(progress))change.remove(progress);
            }
        }
        change.apply();
    }

    void listen(SharedPreferences.OnSharedPreferenceChangeListener listener){
        prefs.registerOnSharedPreferenceChangeListener(listener);
    }

    void unlisten(SharedPreferences.OnSharedPreferenceChangeListener listener){
        prefs.unregisterOnSharedPreferenceChangeListener(listener);
    }
}
