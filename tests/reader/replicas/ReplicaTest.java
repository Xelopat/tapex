package ru.readex.reader;

import android.app.Instrumentation;
import android.content.*;
import android.os.Bundle;
import android.util.Base64;
import android.webkit.*;
import okhttp3.*;
import okio.Buffer;
import org.json.*;
import java.io.*;
import java.net.Socket;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Test-only. All Drive HTTP requests terminate in the local fixture. */
public class ReplicaTest extends Instrumentation {
    private Context app;
    private SharedPreferences prefs;
    private WebView web;
    private Book book;
    private String id,role,digest;
    private Bundle args;
    private BufferedReader input;
    private PrintWriter output;
    private JSONObject conflicts=new JSONObject();
    private final String word="en|orange";

    @Override public void onCreate(Bundle b){super.onCreate(b);args=b;start();}
    @Override public void onStart(){
        Bundle result=new Bundle();
        app=getTargetContext();
        prefs=CloudSync.prefs(app);
        if(prefs.contains(CloudSync.TYPE)||!LibraryTransfer.library(app).isEmpty()
            ||!Vocabulary.storage(app).getAll().isEmpty())throw new IllegalStateException("Use an empty emulator");
        new CatalogRules("pdf","Blocked").save(app);
        role=args.getString("role");
        id=role.toLowerCase(Locale.ROOT).repeat(32);
        try(Socket client=new Socket("127.0.0.1",Integer.parseInt(args.getString("port")))){
            client.setSoTimeout(120000);
            input=new BufferedReader(new InputStreamReader(client.getInputStream(),UTF_8));
            output=new PrintWriter(new OutputStreamWriter(client.getOutputStream(),UTF_8),true);
            output.println(role);
            initWeb();
            for(String line;(line=input.readLine())!=null;){
                JSONObject command=new JSONObject(line);
                if(command.has("stop"))break;
                try{output.println(runStep(command));}
                catch(Throwable e){output.println(new JSONObject().put("error",android.util.Log.getStackTraceString(e)));}
            }
            result.putString("stream","done");
        }catch(Throwable e){result.putString("stream",android.util.Log.getStackTraceString(e));}
        finish(-1,result);
    }
    private void initWeb()throws Exception{
        CountDownLatch ready=new CountDownLatch(1);
        runOnMainSync(()->{
            web=new WebView(app);
            web.getSettings().setJavaScriptEnabled(true);
            web.getSettings().setDomStorageEnabled(true);
            web.setWebViewClient(new WebViewClient(){
                @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest r){
                    String path=r.getUrl().getPath();
                    try{
                        if(path==null)return null;
                        if(path.matches("/[a-z-]+\\.js"))
                            return new WebResourceResponse("application/javascript","UTF-8",app.getAssets().open(path.substring(1)));
                    }catch(IOException ignored){}
                    return new WebResourceResponse("text/plain","UTF-8",new ByteArrayInputStream(new byte[0]));
                }
                @Override public void onPageFinished(WebView v,String url){ready.countDown();}
            });
            web.loadDataWithBaseURL(ReaderActivity.ROOT+"/test.html",
                "<script type='module'>import * as backup from './reading-backup.js';"+
                "import * as cloud from './cloud-sync.js';Object.assign(window,{backup,cloud});</script>",
                "text/html","UTF-8",null);
        });
        if(!ready.await(20,TimeUnit.SECONDS))throw new IOException("WebView timeout");
        if(!js("return {ready:!!window.cloud&&!!window.backup}").getBoolean("ready"))throw new IOException("Missing modules");
    }
    private JSONObject js(String script)throws Exception{
        CompletableFuture<String> result=new CompletableFuture<>();
        runOnMainSync(()->web.evaluateJavascript("(()=>{try{"+script+"}catch(e){return {error:String(e)}}})()",result::complete));
        JSONObject data=new JSONObject(result.get(15,TimeUnit.SECONDS));
        if(data.has("error"))throw new IOException(data.getString("error"));
        return data;
    }
    private static String body(RequestBody content)throws IOException{
        Buffer buffer=new Buffer();
        if(content!=null)content.writeTo(buffer);
        return Base64.encodeToString(buffer.readByteArray(),Base64.NO_WRAP);
    }
    private Response mock(Interceptor.Chain chain)throws IOException{
        try{
            Request r=chain.request();
            RequestBody content=r.body();
            JSONObject msg=new JSONObject().put("method",r.method()).put("url",r.url().toString())
                .put("exclusive",r.header("If-None-Match")!=null);
            if(content instanceof MultipartBody){
                MultipartBody parts=(MultipartBody)content;
                msg.put("meta",body(parts.part(0).body()));
                content=parts.part(1).body();
            }
            output.println(msg.put("data",body(content)));
            JSONObject answer=new JSONObject(input.readLine());
            if(answer.has("lost"))throw new IOException("lost reply");
            return new Response.Builder().request(r).protocol(Protocol.HTTP_1_1).message("mock")
                .code(answer.getInt("status")).body(ResponseBody.create(Base64.decode(answer.getString("data"),0),
                MediaType.get("application/octet-stream"))).build();
        }catch(JSONException invalid){throw new IOException(invalid);}
    }
    private CloudFiles transport(){
        return new CloudFiles("TEST",id,new OkHttpClient.Builder().addInterceptor(this::mock).build());
    }
    private void open(Book b)throws Exception{
        book=b;
        digest=BookContent.hashForOpening(app,b,"");
        js("const s=localStorage,k='position:"+b.readerId()+"',h='"+digest+"';"+
           "backup.linkReadingContent(s,k,h);cloud.firstOpen(s,k,h);window.k=k;return {}");
    }
    private void create(boolean copy)throws Exception{
        byte[] bytes="A small test book\nChapter 1\n".getBytes(UTF_8);
        File folder=new File(app.getFilesDir(),"transferred-books/"+(copy?"d":role.toLowerCase(Locale.ROOT)).repeat(64));
        folder.mkdirs();
        File f=new File(folder,(copy?"copy":role)+".txt");
        Files.write(f.toPath(),bytes);
        open(new Book(f.getName(),f.getPath(),"","",f.lastModified(),f.length()));
    }
    private void card(String meaning)throws Exception{
        SharedPreferences.Editor editor=Vocabulary.storage(app).edit();
        if(meaning.isEmpty())editor.remove(word);
        else editor.putString(word,new JSONObject().put("word","orange").put("time",1)
            .put("id","12345678-4321-4321-4321-123456789012").put("unified",true)
            .put("meaning",meaning).put("examples",new JSONArray()).toString());
        editor.apply();
    }
    private JSONObject runStep(JSONObject cmd)throws Exception{
        if(cmd.has("connect")){
            SharedPreferences.Editor edit=prefs.edit().putString("device",id)
                .putString(CloudSync.TYPE,CloudSync.GOOGLE).putBoolean(CloudSync.AUTO,false);
            for(String option:CloudData.OPTIONS)edit.putBoolean(option,true);
            edit.apply();
        }
        if(cmd.has("list"))prefs.edit().putBoolean(CloudLibrary.LIST,true)
            .putBoolean(CloudLibrary.CATALOG,cmd.getBoolean("list")).apply();
        if(cmd.has("sample")){
            File dir=new File(app.getFilesDir(),"transferred-books/"+"f".repeat(64));
            dir.mkdirs();
            File f=new File(dir,role+".fb2");
            String fb="<?xml version='1.0' encoding='utf-8'?><FictionBook xmlns='http://www.gribuser.ru/xml/fictionbook/2.0'>"+
                "<description><title-info><book-title>Story</book-title><lang>en</lang></title-info></description>"+
                "<body><section><p>"+("This is an example of a long enough book. ".repeat(20))+"</p></section></body></FictionBook>";
            Files.write(f.toPath(),(fb+cmd.optString("suffix","")).getBytes(UTF_8));
            Files.write(new File(dir,"hidden.pdf").toPath(),"never upload this PDF".getBytes(UTF_8));
            open(new Book(f.getName(),f.getPath(),"Story","",f.lastModified(),f.length()));
        }
        if(cmd.has("rename")){
            File before=new File(book.location),after=new File(before.getParentFile(),"moved.fb2");
            Files.move(before.toPath(),after.toPath());
            open(new Book(after.getName(),after.getPath(),"Story","",after.lastModified(),after.length()));
        }
        if(cmd.has("editTitle")){
            try(BookFileEditor.Draft draft=BookFileEditor.prepare(app,book,
                    new BookXml(cmd.getString("editTitle"),null,null,0,null),CatalogRules.load(app))){
                js("backup.prepareMetadataEdit(localStorage,'"+book.readerId()+"','','"+draft.before+"','"+draft.after+"');return {}");
                draft.commit();
                CloudLibrary.edited(app,draft);
                open(draft.updated);
            }
        }
        if(cmd.has("localDelete"))Files.delete(new File(book.location).toPath());
        if(cmd.has("action"))CatalogState.queue(app,cmd.optString("target",digest),cmd.getString("action"),cmd.optString("to",null));
        if(cmd.has("variant")){
            File f=new File(new File(book.location).getParentFile(),"variant.fb2");
            Files.write(f.toPath(),(new String(Files.readAllBytes(new File(book.location).toPath()),UTF_8)+"  ").getBytes(UTF_8));
        }
        if(cmd.has("stats"))prefs.edit().putBoolean(CloudData.STATS,cmd.getBoolean("stats")).apply();
        if(cmd.has("create"))create(cmd.getBoolean("create"));
        if(cmd.has("race")){
            File dir=new File(app.getFilesDir(),"transferred-books/"+"e".repeat(64));
            dir.mkdirs();
            Files.write(new File(dir,"shared.txt").toPath(),"The same book on three devices".getBytes(UTF_8));
        }
        if(cmd.has("select"))prefs.edit().putBoolean(CloudLibrary.SELECTIVE,true)
            .putStringSet(CloudLibrary.SELECTED,Collections.singleton(digest)).apply();
        if(cmd.has("replace")){
            File file=new File(book.location);
            Files.write(file.toPath(),"Private replacement with other contents".getBytes(UTF_8));
            open(new Book(file.getName(),file.getPath(),"","",file.lastModified(),file.length()));
        }
        if(cmd.has("exclude")){
            File file=new File(book.location);
            Files.write(file.toPath(),"Never share this file - excluded by content".getBytes(UTF_8));
            open(new Book(file.getName(),file.getPath(),"","",file.lastModified(),file.length()));
            CloudPrivacy.save(app,Collections.singleton(digest),Collections.singletonMap(digest,"Secret title"));
            prefs.edit().putBoolean(CloudLibrary.SELECTIVE,false).apply();
            JSONObject example=new JSONObject().put("book","Other title").put("example","Secret example").put("sourceHash",digest);
            JSONObject value=new JSONObject().put("word","secret").put("time",1).put("unified",true)
                .put("id","12345678-4321-4321-4321-123456789011").put("meaning","Secret meaning")
                .put("examples",new JSONArray().put(example));
            Vocabulary.storage(app).edit().putString("en|secret",value.toString()).apply();
        }
        if(cmd.has("download")){
            CloudLibrary.Remote item=CloudLibrary.available(prefs).get(0);
            Book downloaded=new CloudLibrary.Downloads(app).receive(app,transport(),prefs,item);
            CloudData.received(app,Collections.singletonMap(item.digest,downloaded));
            open(downloaded);
        }
        if(cmd.has("card"))card(cmd.getString("card"));
        if(cmd.has("shelf")){
            LibraryShelves shelves=new LibraryShelves(app);
            shelves.syncMember("group:Trip",book.identity,cmd.getBoolean("shelf"),0);
            shelves.save();
        }
        if(book!=null)js("const c="+cmd+",s=localStorage,m='bookmarks:'+k,t='elapsed:'+k;"+
            "const p=JSON.parse(s[k]||'{}'),notes=JSON.parse(s[m]||'[]');"+
            "if(c.pos!=null)s[k]=JSON.stringify({index:c.pos,offset:0,progress:c.pos,layout:c.layout||p.layout||'scroll'});"+
            "if(c.minutes)s[t]=String(Number(s[t]||0)+60000*c.minutes);"+
            "if(c.note){notes.push({noteId:c.note,position:{index:1,offset:0},quote:c.note});s[m]=JSON.stringify(notes)}"+
            "if(c.remove){let n=notes.find(x=>x.noteId===c.remove);cloud.saveNoteRemoval(s,m,notes.filter(x=>x!==n),n)}"+
            "if(c.edit){notes.find(x=>x.noteId===c.edit).quote='edited';s[m]=JSON.stringify(notes)}return {}");
        JSONObject out=new JSONObject();
        if(cmd.has("disconnect")){
            CompletableFuture<Boolean> done=new CompletableFuture<>();
            runOnMainSync(()->CloudSync.disconnect(app,done::complete));
            if(!done.get(25,TimeUnit.SECONDS))throw new IOException("disconnect");
        }
        if(cmd.has("cold"))CloudFiles.clearSnapshots();
        if(cmd.has("sync")){
            CloudFiles files=transport();
            CloudData data=new CloudData(app,cmd.optBoolean("auto"));
            JSONArray docs=data.fetch(files);
            CompletableFuture<JSONObject> f=new CompletableFuture<>();
            String choice=cmd.has("resolve")?conflicts.toString():"";
            runOnMainSync(()->ReadingBackup.synchronize(app,id,docs,choice,data.input,()->true,f::complete));
            JSONObject result=Objects.requireNonNull(f.get(25,TimeUnit.SECONDS),"no WebView result");
            JSONArray issues=result.optJSONArray("conflicts");
            conflicts=new JSONObject();
            JSONArray disputed=new JSONArray();
            if(issues!=null)for(int i=0;i<issues.length();i++){
                JSONObject issue=issues.getJSONObject(i);
                disputed.put(issue.optBoolean("position")?"position":issue.optString("kind","note"));
                if(issue.optBoolean("position"))out.put("options",issue.getJSONArray("values")).put("origins",issue.getJSONArray("origins"));
                conflicts.put(issue.getString("token"),Math.max(0,issue.getInt("local")));
            }
            out.put("conflicts",disputed);
            if(cmd.has("breakAfterJS"))return out;
            JSONObject sections=result.getJSONObject("sections");
            data.applyResult(result);
            if(result.optJSONObject("upload")!=null)files.upload(result.getJSONObject("upload"));
            data.publish(files,id,sections);
            out.put("requests",files.quota.calls()).put("units",files.quota.units());
        }
        if(book!=null){
            out.put("state",js("const s=localStorage;return {pos:JSON.parse(s[k]||'{}'),"+
                "notes:JSON.parse(s['bookmarks:'+k]||'[]'),minutes:Number(s['elapsed:'+k]||0)/60000}"));
            out.put("shelf",new LibraryShelves(app).groups.getOrDefault("Trip",Collections.emptySet()).contains(book.identity));
            out.put("hash",digest);
        }
        JSONObject inv=CatalogState.read(prefs,CloudLibrary.INVENTORY);
        out.put("downloadable",new CloudDownloads.Plan(CloudLibrary.available(prefs),null).books.size());
        if(cmd.has("inspect")){
            if(!CloudLibrary.available(prefs).isEmpty())out.put("remoteProgress",CloudLibrary.available(prefs).get(0).progress);
            out.put("inventory",inv).put("groups",CatalogState.read(prefs,CatalogState.GROUPS))
                .put("labels",CatalogState.read(prefs,CatalogState.TITLES))
                .put("similar",CloudStorage.similar(app,inv).size());
            CloudStorage.Summary summary=new CloudStorage.Summary(app,null);
            out.put("existing",summary.existing).put("total",summary.count);
            if(book!=null)out.put("exists",new File(book.location).exists());
        }
        String v=Vocabulary.storage(app).getString(word,"{}");
        return out.put("word",new JSONObject(v).optString("meaning")).put("available",CloudLibrary.available(prefs).size());
    }
}
