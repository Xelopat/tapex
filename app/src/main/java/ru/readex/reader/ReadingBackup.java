package ru.readex.reader;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/** Provides one-shot access to the reader's existing DOM storage on the UI thread. */
final class ReadingBackup extends WebViewClient {
    private static final String PAGE=ReaderActivity.ROOT+"/reading-backup.html";
    private static final List<String> ASSETS=Arrays.asList("/reading-backup.html","/reading-backup.js","/cloud-sync.js","/note-tags.js","/reading-journal.js","/reader-appearance.js",
        "/"+ReadingAppearance.PALETTE,"/"+ReadingFonts.CATALOG,"/i18n.js","/i18n/en.js","/i18n/ru.js");
    private static String lastRestore;
    private final Context context;
    private final WebView view;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final Runnable timeout=()->finish(null);
    private final String operation, page;
    private final ValueCallback<String> complete;
    private boolean started,finished;

    static void synchronize(Context context,String id,org.json.JSONArray docs,String choice,
                            java.util.function.BooleanSupplier active,ValueCallback<JSONObject> complete){
        synchronize(context,id,docs,choice,"{}",active,complete);
    }
    static void synchronize(Context context,String id,org.json.JSONArray docs,String choice,String extra,
                            java.util.function.BooleanSupplier active,ValueCallback<JSONObject> complete){
        String revision=UUID.randomUUID().toString();
        new ReadingBackup(context,"globalThis.cloudSync("+JSONObject.quote(id)+",JSON.parse("+
            JSONObject.quote(docs.toString())+"),"+JSONObject.quote(revision)+","+JSONObject.quote(choice)+",JSON.parse("+
            JSONObject.quote(extra)+"))",raw->{
            JSONObject result=null;
            try{if(raw!=null)result=new JSONObject(raw);}catch(org.json.JSONException ignored){}
            if(result!=null&&result.optBoolean("changed"))lastRestore=revision;
            complete.onReceiveValue(result);
        },"?sync",active);
    }

    static void annualReading(Context context,ValueCallback<String> complete){
        new ReadingBackup(context,"globalThis.annualReading()",complete);
    }

    static void exportState(Context context,ValueCallback<String> complete){
        new ReadingBackup(context,"globalThis.exportReadingBackup()",complete);
    }

    static void editNotes(Context context,List<LibraryNotes.Entry> notes,String tags,ValueCallback<String> complete){
        org.json.JSONArray selected=new org.json.JSONArray();
        for(LibraryNotes.Entry note:notes)selected.put(new org.json.JSONArray().put(note.group).put(note.record));
        new ReadingBackup(context,"globalThis.editLibraryNotes(JSON.parse("+
            JSONObject.quote(selected.toString())+"),"+(tags==null?"null":JSONObject.quote(tags))+")",complete,"?notes",()->true);
    }

    static void restoreNotes(Context context,String receipt,ValueCallback<String> complete){
        new ReadingBackup(context,"globalThis.restoreLibraryNotes(JSON.parse("+
            JSONObject.quote(receipt)+"))",complete,"?notes",()->true);
    }

    static void readNotes(Context context,ValueCallback<String> complete){
        new ReadingBackup(context,"globalThis.readLibraryNotes()",complete);
    }

    static void transferSnapshot(Context context,ValueCallback<String> complete){
        new ReadingBackup(context,"globalThis.transferSnapshot()",complete,true);
    }

    static void readBinding(Context context,String id,ValueCallback<String> complete){
        new ReadingBackup(context,"globalThis.readBinding("+JSONObject.quote(id)+")",complete);
    }

    static void prepareMetadataEdit(Context context,BookFileEditor.Draft draft,ValueCallback<String> complete){
        new ReadingBackup(context,"globalThis.prepareMetadataEdit("+JSONObject.quote(draft.original.readerId())+","+
            JSONObject.quote(draft.member)+","+JSONObject.quote(draft.before)+","+JSONObject.quote(draft.after)+")",complete);
    }

    static void relink(Context context,String previous,String replacement,String entry,String digest,boolean exact,
                       ValueCallback<String> complete){
        String revision=UUID.randomUUID().toString();
        new ReadingBackup(context,"globalThis.relinkReading("+JSONObject.quote(previous)+","+JSONObject.quote(replacement)+","+
            JSONObject.quote(entry)+","+JSONObject.quote(digest)+","+exact+","+JSONObject.quote(revision)+")",result->{
                if("true".equals(result))lastRestore=revision;
                complete.onReceiveValue(result);
            });
    }

    static void validateState(Context context,JSONObject records,ValueCallback<String> complete){
        new ReadingBackup(context,"globalThis.validateReadingBackup("+parse(records)+")",complete);
    }

    static void importState(Context context,JSONObject records,ValueCallback<String> complete){
        importState(context,records,new JSONObject(),false,count->complete.onReceiveValue(count==null?"false":"true"));
    }

    static void importState(Context context,JSONObject records,JSONObject verified,boolean preferLocal,ValueCallback<Integer> complete){
        String revision=UUID.randomUUID().toString();
        new ReadingBackup(context,"globalThis.importReadingBackup("+parse(records)+","+
            JSONObject.quote(revision)+","+preferLocal+","+parse(verified)+")",result->{
                Integer count=null;
                if(result!=null&&result.matches("[0-9]+")){
                    count=Integer.valueOf(result);
                    lastRestore=revision;
                }
                complete.onReceiveValue(count);
            });
    }

    private static String parse(JSONObject records){return "JSON.parse("+JSONObject.quote(records.toString())+")";}

    static String lastRestore(){return lastRestore;}
    static void editionCommitted(String revision){lastRestore=revision;}

    private ReadingBackup(Context context,String operation,ValueCallback<String> complete){
        this(context,operation,complete,false);
    }

    private ReadingBackup(Context context,String operation,ValueCallback<String> complete,boolean transfer){
        this(context,operation,complete,transfer?"?transfer":"",()->true);
    }

    private final java.util.function.BooleanSupplier active;
    private ReadingBackup(Context context,String operation,ValueCallback<String> complete,String suffix,
                          java.util.function.BooleanSupplier active){
        this.context=context;
        this.active=active;
        page=PAGE+suffix;
        this.operation=operation;
        this.complete=complete;
        view=ReaderWeb.create(()->new WebView(context));
        if(view==null){
            handler.post(()->complete.onReceiveValue(null));
            return;
        }
        ReaderWeb.configure(view,true);
        view.setWebViewClient(this);
        handler.postDelayed(timeout,15000);
        view.loadUrl(page);
    }

    @Override public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest request){return true;}

    @Override public WebResourceResponse shouldInterceptRequest(WebView view,WebResourceRequest request){
        String path=request.getUrl().getPath();
        if("GET".equals(request.getMethod())&&path!=null&&ASSETS.contains(path)&&
            ((ReaderActivity.ROOT+path).equals(request.getUrl().toString())||page.equals(request.getUrl().toString()))){
            String mime=path.endsWith(".html")?"text/html":path.endsWith(".json")?"application/json":"application/javascript";
            try{
                return new WebResourceResponse(mime,"UTF-8",context.getAssets().open(path.substring(1)));
            }catch(IOException ignored){}
        }
        return new WebResourceResponse("text/plain","UTF-8",new ByteArrayInputStream(new byte[0]));
    }

    @Override public void onPageFinished(WebView view,String url){
        if(started||finished||!page.equals(url))return;
        started=true;
        runWhenReady();
    }

    private void runWhenReady(){
        if(finished)return;
        view.evaluateJavascript("globalThis.readingBackupReady",ready->{
            if(finished)return;
            if(!active.getAsBoolean())finish(null);
            else if("true".equals(ready))view.evaluateJavascript(operation,this::finish);
            else if("false".equals(ready))finish(null);
            else handler.postDelayed(this::runWhenReady,50);
        });
    }

    @Override public void onReceivedError(WebView view,WebResourceRequest request,WebResourceError error){
        if(request.isForMainFrame())finish(null);
    }

    @Override public boolean onRenderProcessGone(WebView view,RenderProcessGoneDetail detail){
        finish(null);
        return true;
    }

    private void finish(String result){
        if(finished)return;
        finished=true;
        handler.removeCallbacks(timeout);
        view.destroy();
        complete.onReceiveValue(result);
    }
}
