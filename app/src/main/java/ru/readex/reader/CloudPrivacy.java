package ru.readex.reader;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.*;
import java.util.*;

/** Local to this installation, including after sign-out. Indexed by verified content. */
final class CloudPrivacy {
    private static SharedPreferences prefs(Context app){
        return app.getSharedPreferences("private-books",Context.MODE_PRIVATE);
    }
    static Set<String> excluded(Context app){
        return prefs(app).getStringSet("hashes",Collections.emptySet());
    }
    static JSONArray readers(Context app){
        JSONArray ids=new JSONArray();
        SharedPreferences p=prefs(app);
        for(String hash:excluded(app))if(p.contains("reader-"+hash))ids.put(p.getString("reader-"+hash,""));
        return ids;
    }
    static void link(Context app,Map<String,String> hashes){
        SharedPreferences.Editor change=prefs(app).edit();
        hashes.forEach((id,hash)->change.putString("reader-"+hash,id));
        change.apply();
    }
    static void save(Context app,Set<String> hashes,Map<String,String> labels){
        SharedPreferences p=prefs(app);
        SharedPreferences.Editor change=p.edit();
        for(String old:excluded(app))if(!hashes.contains(old))change.remove(old).remove("reader-"+old);
        for(String hash:hashes)if(labels.containsKey(hash))change.putString(hash,labels.get(hash));
        change.putStringSet("hashes",new HashSet<>(hashes)).apply();
    }
    static void edited(Context app,String before,String after){
        Set<String> hashes=new HashSet<>(excluded(app));
        if(!hashes.contains(before)||!hashes.add(after))return;
        save(app,hashes,Collections.singletonMap(after,prefs(app).getString(before,"")));
    }
    static JSONArray localWords(Context app,Map<String,?> cards)throws JSONException{
        JSONArray keys=new JSONArray();
        Set<String> hidden=excluded(app);
        if(hidden.isEmpty())return keys;
        Set<String> titles=new HashSet<>();
        for(String hash:hidden){
            String title=prefs(app).getString(hash,"").trim();
            if(!title.isEmpty())titles.add(title.substring(0,Math.min(title.length(),240)));
        }
        for(Map.Entry<String,?> entry:cards.entrySet()){
            JSONArray examples=new JSONObject((String)entry.getValue()).optJSONArray("examples");
            if(examples==null)continue;
            for(int i=0;i<examples.length();i++){
                JSONObject example=examples.getJSONObject(i);
                // Legacy cards stored only the displayed title. Protect the whole
                // card if one of its examples belongs to an excluded book.
                if(hidden.contains(example.optString("sourceHash"))||titles.contains(example.optString("book"))){
                    keys.put(entry.getKey());
                    break;
                }
            }
        }
        return keys;
    }
}
