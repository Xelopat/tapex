package ru.readex.reader;

import android.app.PendingIntent;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import com.google.android.gms.auth.api.identity.AuthorizationRequest;
import com.google.android.gms.auth.api.identity.Identity;
import com.google.android.gms.common.api.Scope;
import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.function.BooleanSupplier;

/** All entry points and transitions run on main. Network and Keystore work never do. */
final class CloudSync {
    static final String GOOGLE="google";
    static final String TYPE="type", LAST="success", AUTO="auto", ERROR="error", COUNT="books";
    static final String PARTIAL="unfinished-sync";
    private static final String ALIAS="tapex.webdav.v1";
    private static final String SCOPE="https://www.googleapis.com/auth/drive.appdata";
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static final ExecutorService IO=Executors.newSingleThreadExecutor();
    private static boolean running;
    private static long lastAttempt;
    private static boolean read;

    interface Listener {
        void finished(int error);
        void authorize(PendingIntent intent);
        void approveTransfer(Runnable approved);
        void conflict(JSONArray conflicts,java.util.function.Consumer<String> resolve);
    }

    static synchronized SharedPreferences prefs(Context c){
        SharedPreferences p=c.getSharedPreferences("cloud-sync",Context.MODE_PRIVATE);
        String old=p.getString(TYPE,null);
        if(old!=null&&!GOOGLE.equals(old)){
            // Never opt a former WebDAV account into Drive. The scope marker
            // keeps the existing explicit transfer prompt on first connection.
            String prior=scope(old,p.getString("account",""));
            p.edit().clear().putString("last-scope",prior).apply();
            Context app=c.getApplicationContext();
            IO.execute(()->{
                CloudPreviews.clear(app);
                DriveCache.clear(app.getCacheDir());
                try{store().deleteEntry(ALIAS);}catch(Exception ignored){}
            });
        }
        return p;
    }
    static void bookClosed(){read=true;}
    static void onLibrary(Context context,BooleanSupplier visible){
        SharedPreferences p=prefs(context);
        if(!CloudSyncJob.enabled(p))return;
        long now=android.os.SystemClock.elapsedRealtime();
        if(CloudSyncJob.coolingDown(p))return;
        if(!read&&lastAttempt>0&&now-lastAttempt<180000L&&
                (!p.contains(CloudSyncJob.PENDING)||CloudSyncJob.waitingOnly(context,p)))return;
        Context app=context.getApplicationContext();
        if(!running)CloudSyncJob.enqueue(app);
        MAIN.removeCallbacksAndMessages(LIBRARY_CHECK);
        MAIN.postAtTime(()->{
            if(!visible.getAsBoolean()||running||!CloudSyncJob.enabled(p)||CloudSyncJob.coolingDown(p))return;
            if(!p.contains(CloudSyncJob.PENDING)&&!read)return;
            read=false;
            start(app,visible,null);
        },LIBRARY_CHECK,android.os.SystemClock.uptimeMillis()+600);
    }
    private static final Object LIBRARY_CHECK=new Object();
    static boolean active(){return running;}
    static volatile int sending,total;
    static String progress(Context context){
        int n=sending;
        return n>0?context.getString(R.string.sync_uploading,n,total):context.getString(R.string.sync_running);
    }
    static void optionsChanged(){lastAttempt=0;CloudData.invalidateCatalog();}

    static void download(Context context,CloudLibrary.Remote remote,BooleanSupplier visible,
                         java.util.function.BiConsumer<Book,Integer> callback){
        SharedPreferences p=prefs(context);
        if(!visible.getAsBoolean()||!CloudLibrary.listed(p)||!p.contains(TYPE)){
            callback.accept(null,R.string.sync_paused);
            return;
        }
        if(running){
            MAIN.postDelayed(()->download(context,remote,visible,callback),400);
            return;
        }
        startDownloads(context,Collections.singletonList(remote),new DownloadListener(){
            public void progress(int index,CloudLibrary.Remote book){}
            public void finished(Map<String,Book> books,int error){callback.accept(error==0?books.get(remote.digest):null,error);}
        });
    }

    interface DownloadListener {
        void progress(int index,CloudLibrary.Remote book);
        void finished(Map<String,Book> books,int error);
    }

    static CloudSync startDownloads(Context context,List<CloudLibrary.Remote> books,DownloadListener callback){
        SharedPreferences p=prefs(context);
        if(running||books.isEmpty()||!CloudLibrary.listed(p)||!p.contains(TYPE)){
            callback.finished(Collections.emptyMap(),R.string.sync_paused);
            return null;
        }
        if(CloudFiles.waitingForWifi(context,p)){
            callback.finished(Collections.emptyMap(),R.string.sync_wifi_wait);
            return null;
        }
        running=true;
        CloudSync sync=new CloudSync(context,()->true,null);
        sync.requests=books;
        sync.callback=callback;
        sync.google();
        return sync;
    }

    static void disconnect(Context context,java.util.function.Consumer<Boolean> done){
        if(running){done.accept(false);return;}
        running=true;
        Context app=context.getApplicationContext();
        ReadingBackup.synchronize(app,"",new JSONArray(),"",()->true,result->{
            if(result==null){running=false;done.accept(false);return;}
            CloudSyncJob.clear(app);
            CloudFiles.clearSnapshots();
            optionsChanged();
            // Forget credentials. Preserve local restrictions and the last replica's
            // identity and merge baselines to distinguish offline edits on return.
            SharedPreferences p=prefs(app);
            SharedPreferences.Editor reset=p.edit().clear();
            SyncOptions.retain(p,reset);
            for(String key:new String[]{"device","linked",CatalogState.KNOWN,CatalogState.PENDING,CatalogState.SEEN,CatalogState.ROOTS,CloudLibrary.LINKS,CloudLibrary.REVISIONS,"base-words","base-shelves","base-stats","applying-words","applying-shelves"})
                if(p.contains(key))reset.putString(key,p.getString(key,null));
            if(p.contains(TYPE))reset.putString("last-scope",scope(p.getString(TYPE,""),p.getString("account","")));
            reset.apply();
            IO.execute(()->{
                CloudPreviews.clear(app);
                DriveCache.clear(app.getCacheDir());
                try{store().deleteEntry(ALIAS);}catch(Exception ignored){}
                MAIN.post(()->{running=false;done.accept(true);});
            });
        });
    }

    static void start(Context c,BooleanSupplier visible,Listener listener){
        if(running){
            if(listener!=null)listener.finished(R.string.sync_running);
            return;
        }
        SharedPreferences p=prefs(c);
        if(listener==null&&!CloudSyncJob.enabled(p))return;
        if(listener!=null&&CloudSyncJob.enabled(p))CloudSyncJob.enqueue(c);
        running=true;
        lastAttempt=android.os.SystemClock.elapsedRealtime();
        CloudSync sync=new CloudSync(c,visible,listener);
        sync.google();
    }

    private final Context app;
    private final SharedPreferences p;
    private String device;
    private String choices="";
    private boolean transferApproved;
    private static String scope(String provider,String account){
        return CloudPreviews.hash((provider+"/"+account).getBytes(StandardCharsets.UTF_8));
    }
    private final BooleanSupplier visible;
    private final Listener listener;
    private final CloudData data;
    private long generation;
    private java.util.function.Consumer<Boolean> jobDone;
    private volatile boolean stopped;
    private volatile CloudFiles transport;

    static CloudSync background(Context context,BooleanSupplier canMerge,java.util.function.Consumer<Boolean> done){
        CloudSync sync=new CloudSync(context,canMerge,null);
        sync.jobDone=done;
        running=true;
        lastAttempt=android.os.SystemClock.elapsedRealtime();
        sync.google();
        return sync;
    }

    void stop(){
        stopped=true;
        CloudFiles files=transport;
        if(files!=null)files.cancel();
    }
    private List<CloudLibrary.Remote> requests;
    private DownloadListener callback;
    private final Map<String,Book> received=new LinkedHashMap<>();
    private CloudSync(Context context,BooleanSupplier visible,Listener listener){
        this.app=context.getApplicationContext();
        this.p=prefs(app);
        generation=p.getLong(CloudSyncJob.PENDING,0);
        this.visible=visible;
        this.listener=listener;
        data=new CloudData(app,listener==null);
        device=p.getString("device",UUID.randomUUID().toString().replace("-",""));
    }
    static void googleResult(Context c,android.content.Intent data,BooleanSupplier visible,Listener listener){
        if(running){listener.finished(R.string.sync_running);return;}
        running=true;
        CloudSync sync=new CloudSync(c,visible,listener);
        try{
            sync.authorized(Identity.getAuthorizationClient(c).getAuthorizationResultFromIntent(data).getAccessToken());
        }catch(Exception e){sync.finish(R.string.sync_google_denied);}
    }
    private void authorized(String token){
        if(token==null||token.isEmpty()){finish(R.string.sync_google_denied);return;}
        IO.execute(()->fetch(CloudFiles.google(token,device)));
    }
    static boolean googleAvailable(Context context){
        return com.google.android.gms.common.GoogleApiAvailabilityLight.getInstance()
                .isGooglePlayServicesAvailable(context)==com.google.android.gms.common.ConnectionResult.SUCCESS;
    }

    private void google(){
        if(requests==null&&!ReaderWeb.available(app)){finish(R.string.webview_data_unavailable);return;}
        if(!googleAvailable(app)){finish(R.string.sync_google_unavailable);return;}
        AuthorizationRequest request=AuthorizationRequest.builder()
            .setRequestedScopes(Collections.singletonList(new Scope(SCOPE))).build();
        Identity.getAuthorizationClient(app).authorize(request)
            .addOnSuccessListener(result->{
                if(result.hasResolution()){
                    if(listener!=null&&visible.getAsBoolean()&&result.getPendingIntent()!=null){
                        running=false;
                        listener.authorize(result.getPendingIntent());
                    }else finish(R.string.sync_google_denied);
                    return;
                }
                authorized(result.getAccessToken());
            }).addOnFailureListener(error->finish(R.string.sync_google_setup))
              .addOnCanceledListener(()->finish(R.string.sync_google_denied));
    }

    private static KeyStore store() throws Exception {
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        return ks;
    }
    private void fetch(CloudFiles files){
        try{
            transport=files;
            if(stopped)throw new CloudFiles.Problem(R.string.sync_paused);
            if(requests!=null){
                files.fileNetwork(app,p);
                CloudLibrary.Downloads downloads=new CloudLibrary.Downloads(app);
                for(CloudLibrary.Remote remote:requests){
                    files.checkActive();
                    if(received.containsKey(remote.digest))continue;
                    int index=received.size()+1;
                    MAIN.post(()->callback.progress(index,remote));
                    received.put(remote.digest,downloads.receive(app,files,p,remote));
                }
                MAIN.post(()->finish(0));
                return;
            }
            JSONArray docs=data.fetch(files);
            MAIN.post(()->{
                if(!visible.getAsBoolean()){finish(R.string.sync_paused);return;}
                String next=scope(GOOGLE,files.account());
                boolean switching=!p.contains(TYPE)&&p.contains("last-scope")&&!next.equals(p.getString("last-scope",""));
                if(switching){
                    if(listener==null){finish(R.string.sync_account);return;}
                    running=false;
                    listener.approveTransfer(()->{
                        if(!visible.getAsBoolean()||running||p.contains(TYPE))return;
                        running=true;
                        device=UUID.randomUUID().toString().replace("-","");
                        files.bindDevice(device);
                        transferApproved=true;
                        connectAndMerge(files,docs,next);
                    });
                }else connectAndMerge(files,docs,next);
            });
        }catch(Exception e){fail(e);}
    }

    private void connectAndMerge(CloudFiles files,JSONArray docs,String scope){
        if(!p.contains(TYPE)){
            SharedPreferences.Editor connection=p.edit();
            boolean listed=!transferApproved&&CloudLibrary.listed(p);
            if(transferApproved)connection.clear().putBoolean(AUTO,p.getBoolean(AUTO,true))
                .putBoolean(CloudLibrary.WIFI,p.getBoolean(CloudLibrary.WIFI,true));
            connection.putBoolean(CloudLibrary.LIST,listed).putString(TYPE,GOOGLE).putString("device",device)
                .putString("account",files.account()).putString("last-scope",scope)
                .putBoolean("allow-transfer",transferApproved).apply();
            // The first pass could not queue a retry before it had an account.
            CloudSyncJob.enqueue(app);
            generation=p.getLong(CloudSyncJob.PENDING,0);
            if(transferApproved){
                // The original snapshot still includes the previous account's optional
                // sections and baselines. Rebuild under the new, basic-only scope.
                new CloudSync(app,visible,listener).google();
                return;
            }
        }else if(!p.contains("account"))p.edit().putString("account",files.account()).apply();
        if(p.getBoolean("allow-transfer",false))try{
            data.input=new JSONObject(data.input).put("allowTransfer",true).toString();
        }catch(Exception invalid){fail(invalid);return;}
        merge(files,docs,choices);
    }

    private void review(JSONArray conflicts){
        finish(R.string.sync_conflict);
        if(listener!=null)listener.conflict(conflicts,decisions->{
            if(running||!visible.getAsBoolean()||!device.equals(p.getString("device",null)))return;
            // Re-fetch after the dialog. A peer can have edited the very same
            // record while we were waiting for a choice.
            CloudSync retry=new CloudSync(app,visible,listener);
            retry.choices=decisions;
            running=true;
            retry.google();
        });
    }

    private void merge(CloudFiles files,JSONArray docs,String answers){
        ReadingBackup.synchronize(app,device,docs,answers,data.input,visible,result->{
            if(result!=null&&!result.optBoolean("accountChange")&&device.equals(p.getString("device",null)))
                p.edit().putBoolean(PARTIAL,true).apply();
            if(stopped){finish(R.string.sync_paused);return;}
            if(result==null){finish(visible.getAsBoolean()?ReaderWeb.dataError(app,R.string.sync_invalid):R.string.sync_paused);return;}
            JSONArray conflicts=result.optJSONArray("conflicts");
            if(result.optBoolean("accountChange")){finish(R.string.sync_account);return;}
            if(p.contains("allow-transfer"))p.edit().remove("allow-transfer").apply();
            JSONObject progress=result.optJSONObject("progress");
            JSONObject document=result.optJSONObject("upload");
            JSONObject sections=result.optJSONObject("sections");
            try{
                if(!visible.getAsBoolean()){finish(R.string.sync_paused);return;}
                data.applyResult(result);
            }catch(Exception invalid){fail(invalid);return;}
            IO.execute(()->{
                try{
                    if(progress!=null&&progress.length()>0){
                        ReadingStatus status=new ReadingStatus(app);
                        for(Book book:LibraryTransfer.library(app).values()){
                            int percent=progress.optInt(book.readerId(),-1);
                            if(percent>=0)status.syncProgress(book.identity,percent);
                        }
                        ContinueWidget.refresh(app);
                    }
                    if(document!=null)files.upload(document);
                    data.publish(files,device,sections);
                    MAIN.post(()->{
                        if(stopped){finish(R.string.sync_paused);return;}
                        if(conflicts!=null){review(conflicts);return;}
                        p.edit().remove(PARTIAL).putLong(LAST,System.currentTimeMillis()).putInt(COUNT,result.optInt("count")).apply();
                        finish(0);
                    });
                }catch(Exception e){
                    if(conflicts!=null&&e instanceof CloudFiles.Problem&&((CloudFiles.Problem)e).label==R.string.sync_wifi_wait)
                        MAIN.post(()->{if(stopped)finish(R.string.sync_paused);else review(conflicts);});
                    else fail(e);
                }
            });
        });
    }
    private void fail(Exception e){
        int error=e instanceof CloudFiles.Problem?((CloudFiles.Problem)e).label:
            e instanceof java.io.IOException?R.string.sync_network:R.string.sync_invalid;
        MAIN.post(()->finish(error));
    }
    private void finish(int error){
        if(transport!=null&&GOOGLE.equals(p.getString(TYPE,null)))transport.quota.save(p);
        running=false;
        sending=0;
        if(callback!=null){
            // Commit verified files even if a later download failed or was cancelled.
            if(!received.isEmpty()){
                try{CloudData.received(app,received);}
                catch(Exception invalid){error=R.string.sync_invalid;}
                LibraryTransfer.changed(app);
            }
            callback.finished(received,stopped?R.string.sync_paused:error);
            return;
        }
        if(stopped)return;
        boolean retry=CloudSyncJob.complete(app,generation,error,jobDone!=null);
        if(p.contains(TYPE)&&error!=R.string.sync_paused)
            p.edit().putString(ERROR,error==0?null:app.getResources().getResourceEntryName(error)).apply();
        if(listener!=null)listener.finished(error);
        if(jobDone!=null)jobDone.accept(retry);
    }

    // Persistent keys survive resource ID changes between app versions.
    static int errorLabel(String key){
        switch(key){
            case "sync_account":return R.string.sync_account;
            case "sync_book_failed":return R.string.sync_book_failed;
            case "sync_busy":return R.string.sync_busy;
            case "sync_conflict":return R.string.sync_conflict;
            case "sync_full":return R.string.sync_full;
            case "sync_google_denied":return R.string.sync_google_denied;
            case "sync_google_setup":return R.string.sync_google_setup;
            case "sync_google_unavailable":return R.string.sync_google_unavailable;
            case "webview_data_unavailable":return R.string.webview_data_unavailable;
            case "sync_invalid":return R.string.sync_invalid;
            case "sync_large":return R.string.sync_large;
            case "sync_network":return R.string.sync_network;
            case "sync_no_space":return R.string.sync_no_space;
            case "sync_paused":return R.string.sync_paused;
            case "sync_response":return R.string.sync_response;
            case "sync_running":return R.string.sync_running;
            case "sync_verify":return R.string.sync_verify;
            case "sync_wifi_wait":return R.string.sync_wifi_wait;
            default:return R.string.sync_invalid;
        }
    }
}
