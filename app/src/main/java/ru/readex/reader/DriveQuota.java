package ru.readex.reader;

import android.content.SharedPreferences;
import okhttp3.Request;

/** Local estimate of attempted Drive REST calls, including retries. No URLs or identifiers retained. */
final class DriveQuota {
    private int calls,units;
    void count(Request request){
        calls++;
        if(!"GET".equals(request.method()))units+=50;
        else if("media".equals(request.url().queryParameter("alt")))units+=200;
        else if("/drive/v3/files".equals(request.url().encodedPath()))units+=100;
        else units+=5;
    }
    int calls(){return calls;}
    int units(){return units;}
    void save(SharedPreferences p){
        if(calls==0)return;
        p.edit().putInt("last-drive-calls",calls).putInt("last-drive-units",units)
            .putLong("drive-calls",p.getLong("drive-calls",0)+calls)
            .putLong("drive-units",p.getLong("drive-units",0)+units).apply();
    }
}
