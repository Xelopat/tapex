package ru.readex.reader;

import android.content.SharedPreferences;

import java.util.Collections;

/** Local choices. Only an authorized Drive connection may schedule or send data. */
final class SyncOptions {
    private SyncOptions(){}

    static void prepare(SharedPreferences p){
        // Never widen an existing account, a previous selection, or a migrated connection.
        if(p.contains(CloudSync.TYPE)||p.contains("last-scope")||p.contains(CloudLibrary.LIST)
                ||p.contains(CloudLibrary.SELECTIVE)||p.contains(CloudLibrary.SELECTED))return;
        for(String key:CloudData.OPTIONS)if(p.contains(key))return;
        SharedPreferences.Editor defaults=p.edit().putBoolean(CloudLibrary.LIST,true)
            .putBoolean(CloudLibrary.WIFI,p.getBoolean(CloudLibrary.WIFI,true));
        for(String key:CloudData.OPTIONS)defaults.putBoolean(key,true);
        defaults.apply();
    }

    static void retain(SharedPreferences p,SharedPreferences.Editor reset){
        reset.putBoolean(CloudLibrary.LIST,CloudLibrary.listed(p))
            .putBoolean(CloudLibrary.WIFI,p.getBoolean(CloudLibrary.WIFI,false))
            .putBoolean(CloudSync.AUTO,p.getBoolean(CloudSync.AUTO,true));
        for(String key:CloudData.OPTIONS)reset.putBoolean(key,p.getBoolean(key,false));
        if(p.getBoolean(CloudLibrary.SELECTIVE,false)){
            reset.putBoolean(CloudLibrary.SELECTIVE,true);
            for(String key:new String[]{CloudLibrary.SELECTED,CloudLibrary.PREFERRED})
                reset.putStringSet(key,p.getStringSet(key,Collections.emptySet()));
        }
    }
}
