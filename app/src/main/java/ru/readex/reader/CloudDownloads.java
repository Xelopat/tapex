package ru.readex.reader;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.os.Handler;
import android.os.Looper;
import android.text.format.Formatter;
import android.widget.ProgressBar;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Explicit offline download from the last synced catalog, scoped to a series or the whole library. */
final class CloudDownloads implements CloudSync.DownloadListener {
    static final class Plan {
        final List<CloudLibrary.Remote> books=new ArrayList<>();
        long bytes;
        Plan(List<CloudLibrary.Remote> available,String seriesKey){
            Set<String> seen=new HashSet<>();
            for(CloudLibrary.Remote book:available){
                if(!book.downloadable)continue;
                if(seriesKey!=null&&(book.series.isEmpty()||!seriesKey.equals(book.seriesKey())))continue;
                if(!seen.add(book.digest))continue;
                books.add(book);
                bytes+=book.size;
            }
            if(seriesKey!=null)books.sort(java.util.Comparator.comparingDouble(b->b.volume>0?b.volume:Double.MAX_VALUE));
        }
    }

    private final Surface host;
    private final Handler main=new Handler(Looper.getMainLooper());
    private AlertDialog progress;
    private ProgressBar bar;
    private CloudSync work;
    private Runnable refresh;
    private int count;
    private boolean cancelled;

    CloudDownloads(Surface host){this.host=host;}

    void confirm(String seriesKey,String title,Runnable refresh){
        if(progress!=null)return;
        SharedPreferences p=CloudSync.prefs(host);
        if(CloudFiles.waitingForWifi(host,p)){
            Toast.makeText(host,R.string.sync_wifi_wait,Toast.LENGTH_SHORT).show();
            return;
        }
        Plan plan=new Plan(CloudLibrary.available(p),seriesKey);
        if(plan.books.isEmpty()){
            Toast.makeText(host,R.string.sync_nothing_to_download,Toast.LENGTH_SHORT).show();
            refresh.run();
            return;
        }
        String device=p.getString("device","");
        host.dialog().setTitle(title)
            .setMessage(host.getResources().getQuantityString(R.plurals.sync_batch_confirm,plan.books.size(),plan.books.size(),
                Formatter.formatFileSize(host,plan.bytes))+(p.getBoolean(CloudLibrary.WIFI,false)?"":"\n\n"+host.getString(R.string.sync_mobile_warning)))
            .setNegativeButton(android.R.string.cancel,null)
            .setPositiveButton(R.string.sync_download_all,(d,w)->{
                this.refresh=refresh;
                cancelled=false;
                bar=new ProgressBar(host,null,android.R.attr.progressBarStyleHorizontal);
                bar.setProgressTintList(ColorStateList.valueOf(host.appearance.accent));
                bar.setPadding(host.dp(24),0,host.dp(24),host.dp(8));
                progress=host.dialog().setTitle(R.string.sync_download_all).setMessage(R.string.sync_running)
                    .setView(bar).setNegativeButton(android.R.string.cancel,(dialog,which)->cancel())
                    .setOnCancelListener(dialog->cancel()).show();
                progress.setCanceledOnTouchOutside(false);
                start(plan,device);
            }).show();
    }

    private void start(Plan plan,String device){
        if(cancelled||host.isFinishing()||host.isDestroyed())return;
        if(CloudSync.active()){
            main.postDelayed(()->start(plan,device),400);
            return;
        }
        SharedPreferences p=CloudSync.prefs(host);
        if(!device.equals(p.getString("device",""))||!p.contains(CloudSync.TYPE)||!CloudLibrary.listed(p)){
            finished(java.util.Collections.emptyMap(),R.string.sync_paused);
            return;
        }
        // A sync or single download may have completed while the prompt was open.
        Set<String> remaining=new HashSet<>();
        for(CloudLibrary.Remote b:CloudLibrary.available(p))remaining.add(b.digest);
        plan.books.removeIf(b->!remaining.contains(b.digest));
        count=plan.books.size();
        if(count==0){finished(java.util.Collections.emptyMap(),0);return;}
        bar.setMax(count);
        progress(1,plan.books.get(0));
        work=CloudSync.startDownloads(host,plan.books,this);
    }

    @Override public void progress(int index,CloudLibrary.Remote book){
        if(progress==null||cancelled)return;
        bar.setProgress(index-1);
        progress.setMessage(host.getString(R.string.sync_batch_progress,index,count,book.displayTitle()));
    }

    void cancel(){
        cancelled=true;
        main.removeCallbacksAndMessages(null);
        if(work!=null)work.stop();
        if(progress!=null)progress.dismiss();
        if(work==null)progress=null;
    }

    @Override public void finished(Map<String,Book> books,int error){
        work=null;
        if(progress!=null)progress.dismiss();
        progress=null;
        if(host.isDestroyed()||host.isFinishing())return;
        refresh.run();
        String result=host.getString(R.string.sync_batch_result,books.size(),count);
        if(!cancelled&&error!=0){
            host.dialog().setTitle(R.string.sync_download_all).setMessage(result+"\n\n"+host.getString(error))
                .setPositiveButton(android.R.string.ok,null).show();
        }else Toast.makeText(host,count>0?result:host.getString(R.string.sync_nothing_to_download),Toast.LENGTH_SHORT).show();
    }
}
