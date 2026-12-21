package ru.readex.reader;

import android.content.Context;
import android.content.SharedPreferences;
import java.time.LocalDate;

/** Local only. No account, book IDs, scheduled jobs or network calls. */
final class FeedbackSchedule {
    private static final long ACTIVE_MS=120_000L;
    private static final String FILE="feedback-schedule";
    private FeedbackSchedule(){}

    static int recentDays(int mask,long elapsedDays){
        if(elapsedDays<0||elapsedDays>=7)return 0;
        return (mask<<(int)elapsedDays)&127;
    }

    static boolean due(LocalDate today,long firstDay,long previous,int shown,int mask){
        if(shown>=2||(mask&1)==0||Integer.bitCount(mask&127)<3)return false;
        return previous==0 ? today.toEpochDay()-firstDay>=7 :
            !today.isBefore(LocalDate.ofEpochDay(previous).plusMonths(3));
    }

    static void read(Context context,long elapsed){
        SharedPreferences p=context.getSharedPreferences(FILE,Context.MODE_PRIVATE);
        if(elapsed<=0||p.getInt("shown",0)>=2)return;
        long day=LocalDate.now().toEpochDay();
        long distance=day-p.getLong("day",day);
        int mask=recentDays(p.getInt("days",0),distance);
        if((mask&1)!=0)return;
        long millis=Math.min(ACTIVE_MS,elapsed+(distance==0?p.getLong("ms",0):0));
        if(millis>=ACTIVE_MS)mask|=1;
        p.edit().putLong("first",Math.min(day,p.getLong("first",day)))
            .putLong("day",day).putInt("days",mask).putLong("ms",millis).apply();
    }

    static void offer(Surface host){
        SharedPreferences p=host.getSharedPreferences(FILE,Context.MODE_PRIVATE);
        LocalDate today=LocalDate.now();
        int shown=p.getInt("shown",0);
        if(p.getLong("day",-1)!=today.toEpochDay()||
                !due(today,p.getLong("first",today.toEpochDay()),p.getLong("last",0),shown,p.getInt("days",0)))return;
        Feedback.show(host,null,true);
        // Dismissing a prompt counts as seeing it. Never repeat a skipped prompt.
        SharedPreferences.Editor change=p.edit();
        if(shown==1)change.clear();
        change.putInt("shown",shown+1).putLong("last",today.toEpochDay()).apply();
    }

    static void sent(Context context){
        // A voluntary review also prevents a prompt for the next three months.
        SharedPreferences p=context.getSharedPreferences(FILE,Context.MODE_PRIVATE);
        if(p.getInt("shown",0)<2)p.edit().putLong("last",LocalDate.now().toEpochDay()).apply();
    }
}
