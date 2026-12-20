package ru.readex.reader;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.webkit.*;
import org.json.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.Executor;

// This view is never attached. Only packaged scripts are executable. Book bytes
// are consumed as data by the same parsers and CFI implementation as the reader.
final class EditionSession extends WebViewClient implements AutoCloseable {
    private static final String PAGE=ReaderActivity.ROOT+"/edition.html";
    private static final Set<String> TEXT=new HashSet<>(Arrays.asList(
        "epub fb2 fbz mobi prc azw azw3 txt md htm html xhtml rtf doc docx odt".split(" ")));
    static boolean text(Book b){return TEXT.contains(Book.extension(b.name));}
    static boolean mergeable(Book b){return !Arrays.asList("zip","rar").contains(Book.extension(b.name));}
    private final Context context;
    private final Executor worker;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final List<Book> files;
    private final ValueCallback<JSONObject> preview;
    private ValueCallback<Boolean> complete;
    private WebView view;
    private JSONArray spec;
    private boolean started,ready;
    private volatile boolean closed;

    EditionSession(Context context,Executor worker,List<Book> files,boolean copies,ValueCallback<JSONObject> preview){
        this.context=context.getApplicationContext();
        this.worker=worker;
        this.files=new ArrayList<>(files);
        this.preview=preview;
        main.postDelayed(this::fail,90000);
        worker.execute(()->{
            try{
                JSONArray data=new JSONArray();
                Set<String> ids=new HashSet<>();
                String first=null;
                for(Book file:files){
                    if(closed)return;
                    if(!ids.add(file.identity)||!mergeable(file))throw new IOException();
                    String hash=BookContent.hash(this.context,file,"");
                    if(first==null)first=hash;
                    if(copies&&!first.equals(hash))throw new IOException();
                    data.put(new JSONObject().put("id",file.readerId()).put("hash",hash)
                        .put("title",file.displayTitle()).put("author",file.author).put("type",Book.extension(file.name)));
                }
                main.post(()->start(data));
            }catch(Exception e){main.post(this::fail);}
        });
    }

    private void start(JSONArray data){
        if(closed)return;
        spec=data;
        view=ReaderWeb.create(()->new WebView(context));
        if(view==null){fail();return;}
        ReaderWeb.configure(view,true);
        view.setWebViewClient(this);
        view.loadUrl(PAGE);
    }
    @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest request){return true;}
    @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest request){
        String path=request.getUrl().getPath();
        if(!closed&&"GET".equals(request.getMethod())&&path!=null&&
                request.getUrl().toString().equals(ReaderActivity.ROOT+path)){
            try{
                if(path.equals("/edition/0")||path.equals("/edition/1")){
                    Book file=files.get(path.endsWith("0")?0:1);
                    return new WebResourceResponse("application/octet-stream",null,BookMetadata.open(context,file));
                }
                if(path.equals("/edition.html")||path.matches("/(?:[a-zA-Z0-9_-]+/)*[a-zA-Z0-9_.-]+\\.js"))
                    return new WebResourceResponse(path.endsWith(".js")?"application/javascript":"text/html",
                        "UTF-8",context.getAssets().open(path.substring(1)));
            }catch(IOException|RuntimeException ignored){}
        }
        return new WebResourceResponse("text/plain","UTF-8",404,"Unavailable",Collections.emptyMap(),new ByteArrayInputStream(new byte[0]));
    }
    @Override public void onPageFinished(WebView v,String url){
        if(closed||started||!PAGE.equals(url))return;
        started=true;
        view.evaluateJavascript("typeof prepareEdition==='function'?(prepareEdition(JSON.parse("+
            JSONObject.quote(spec.toString())+")),true):false",result->{
            if("true".equals(result))poll();else fail();
        });
    }
    private void poll(){
        if(closed)return;
        view.evaluateJavascript("globalThis.editionResult",result->{
            if(closed)return;
            if("null".equals(result)){main.postDelayed(this::poll,100);return;}
            try{
                JSONObject info=new JSONObject(result);
                if(info.getJSONArray("books").length()!=files.size())throw new JSONException("Incomplete review");
                main.removeCallbacksAndMessages(null);
                ready=true;
                preview.onReceiveValue(info);
            }catch(JSONException invalid){fail();}
        });
    }
    void commit(int choice,ValueCallback<Boolean> callback){
        if(closed||!ready||complete!=null){callback.onReceiveValue(false);return;}
        complete=callback;
        main.postDelayed(this::fail,90000);
        worker.execute(()->{
            try{
                for(int i=0;i<files.size();i++){
                    if(closed)return;
                    if(!spec.getJSONObject(i).getString("hash").equals(BookContent.hash(context,files.get(i),"")))
                        throw new IOException("Book changed");
                }
                main.post(()->{
                    if(closed)return;
                    String revision=UUID.randomUUID().toString();
                    view.evaluateJavascript("commitEdition("+choice+","+JSONObject.quote(revision)+")",result->{
                        if(closed)return;
                        if(!"true".equals(result)){fail();return;}
                        ReadingBackup.editionCommitted(revision);
                        close();
                        callback.onReceiveValue(true);
                    });
                });
            }catch(Exception e){main.post(this::fail);}
        });
    }
    @Override public boolean onRenderProcessGone(WebView view,RenderProcessGoneDetail detail){fail();return true;}
    private void fail(){
        if(closed)return;
        close();
        if(complete!=null)complete.onReceiveValue(false);
        else preview.onReceiveValue(null);
    }
    @Override public void close(){
        if(closed)return;
        closed=true;
        main.removeCallbacksAndMessages(null);
        if(view!=null)view.destroy();
        view=null;
    }
}
