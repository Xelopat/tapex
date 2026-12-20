package ru.readex.reader;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;

/** One durable request per installation. Retry from current local data, never a stale snapshot. */
public final class CloudSyncJob extends JobService {
    static final int ID=19411;
    static final String PENDING="pending-generation";
    private static final String WAITING="waiting-for-file-wifi";
    private static int readers;
    private JobParameters current;
    private CloudSync work;

    static boolean enabled(SharedPreferences p){
        return CloudSync.GOOGLE.equals(p.getString(CloudSync.TYPE,null))&&p.getBoolean(CloudSync.AUTO,true);
    }

    static boolean hasNewFiles(Context context,java.util.List<Book> before,java.util.List<Book> after){
        SharedPreferences p=CloudSync.prefs(context);
        if(!enabled(p)||!CloudLibrary.listed(p))return false;
        java.util.Map<String,Book> previous=new java.util.HashMap<>();
        for(Book b:before)previous.put(b.identity,b);
        java.util.Set<String> synced=p.getStringSet(CloudLibrary.SYNCED,java.util.Collections.emptySet());
        if(!new CloudLibrary.Uploads(p).mayNeedSync()&&!p.getBoolean(CloudLibrary.LIST,false))return false;
        for(Book b:after){
            Book prior=previous.get(b.identity);
            if(prior!=null&&prior.size==b.size&&prior.modified==b.modified)continue;
            // Do not hash on the UI thread. A queued scan is only a hint.
            if(!synced.contains(CloudLibrary.stamp(b)))return true;
        }
        return false;
    }

    static void filesAdded(Context context){
        Context app=context.getApplicationContext();
        if(android.os.Looper.myLooper()!=android.os.Looper.getMainLooper()){
            new android.os.Handler(android.os.Looper.getMainLooper()).post(()->filesAdded(app));
            return;
        }
        CloudData.invalidateCatalog();
        if(CloudLibrary.listed(CloudSync.prefs(app)))enqueue(app);
    }
    static void readerVisible(boolean visible){readers+=visible?1:-1;}
    private static boolean idle(){return readers==0&&!ReadAloudService.readingActive();}

    private static final String RETRY_AT="drive-retry-at";
    static boolean waitingOnly(Context context,SharedPreferences p){
        return p.getBoolean(WAITING,false)&&p.getBoolean(CloudLibrary.CATALOG,false)
            &&CloudFiles.waitingForWifi(context,p);
    }
    static boolean coolingDown(SharedPreferences p){
        long left=p.getLong(RETRY_AT,0)-System.currentTimeMillis();
        return left>0&&left<=90000;
    }
    // Main thread only. Do not replace a scheduled/running job on every pause.
    static void enqueue(Context context){
        SharedPreferences p=CloudSync.prefs(context);
        if(!enabled(p))return;
        p.edit().remove(WAITING).putLong(PENDING,p.getLong(PENDING,0)+1L).apply();
        JobScheduler scheduler=context.getSystemService(JobScheduler.class);
        if(scheduler.getPendingJob(ID)!=null)return;
        JobInfo job=new JobInfo.Builder(ID,new ComponentName(context,CloudSyncJob.class))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setMinimumLatency(java.util.concurrent.ThreadLocalRandom.current().nextLong(10000L,16001L))
            .setBackoffCriteria(java.util.concurrent.ThreadLocalRandom.current().nextLong(30000L,45001L),JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            .setPersisted(true).build();
        // Keep the marker for the next library visit if Android limits scheduling.
        try{scheduler.schedule(job);}catch(IllegalStateException limited){}
    }

    static void clear(Context context){
        CloudSync.prefs(context).edit().remove(PENDING).remove(WAITING).apply();
        context.getSystemService(JobScheduler.class).cancel(ID);
    }
    static boolean retryable(int error){
        return error==R.string.sync_network||error==R.string.sync_busy||
            error==R.string.sync_paused||error==R.string.sync_running||error==R.string.sync_wifi_wait;
    }

    // A previous upload must not acknowledge edits saved while it was in flight.
    static boolean complete(Context context,long generation,int error,boolean background){
        SharedPreferences p=CloudSync.prefs(context);
        if(error==R.string.sync_busy)p.edit().putLong(RETRY_AT,System.currentTimeMillis()+
            java.util.concurrent.ThreadLocalRandom.current().nextLong(60000L,90001L)).apply();
        else if(error==0)p.edit().remove(RETRY_AT).apply();
        if(!enabled(p)||!p.contains(PENDING))return false;
        if(p.getLong(PENDING,0)!=generation)return true;
        if(error==R.string.sync_wifi_wait)p.edit().putBoolean(WAITING,true).apply();
        if(retryable(error))return true;
        if(error==0)p.edit().remove(PENDING).apply();
        if(!background)context.getSystemService(JobScheduler.class).cancel(ID);
        return false;
    }

    @Override public boolean onStartJob(JobParameters params){
        SharedPreferences p=CloudSync.prefs(this);
        if(!enabled(p)||!p.contains(PENDING))return false;
        current=params;
        // Do not re-publish reading data on every retry while only the files are waiting.
        if(coolingDown(p)||!idle()||CloudSync.active()||waitingOnly(this,p)){
            new android.os.Handler(getMainLooper()).post(()->{
                if(current!=params)return;
                current=null;
                jobFinished(params,true);
            });
            return true;
        }
        work=CloudSync.background(this,()->current==params&&enabled(p)&&idle(),retry->{
            if(current!=params)return;
            current=null;
            work=null;
            jobFinished(params,retry);
        });
        return true;
    }

    @Override public boolean onStopJob(JobParameters params){
        if(current==null||current.getJobId()!=params.getJobId())return false;
        current=null;
        if(work!=null)work.stop();
        work=null;
        SharedPreferences p=CloudSync.prefs(this);
        return enabled(p)&&p.contains(PENDING);
    }
}
