package ru.readex.reader;

import android.app.Instrumentation;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import java.io.File;
import java.io.ByteArrayInputStream;
import java.net.URL;
import static java.nio.charset.StandardCharsets.UTF_8;
import java.nio.file.Files;
import java.util.*;
import org.json.JSONObject;

/** Run on a disposable Android emulator with the app and test APK signed alike. */
public final class ShelfTransferTest extends Instrumentation {
    private boolean cloudOnly,storageOnly,legacyWebViewOnly;
    @Override public void onCreate(Bundle args){
        legacyWebViewOnly=args!=null&&"true".equals(args.getString("legacy"));
        storageOnly=args!=null&&"true".equals(args.getString("storage"));
        cloudOnly=args!=null&&"true".equals(args.getString("cloud"));
        super.onCreate(args);
        start();
    }
    @Override public void onStart(){
        Bundle result=new Bundle();
        try{
            verifyVariant(getTargetContext());
            check(!ReaderWeb.supports("Chrome/69.0.0")&&!ReaderWeb.supports("Chrome/92.1.0")
                &&ReaderWeb.supports("Chrome/93.0.0")&&ReaderWeb.supports("Chrome/133.0.0"),"WebView compatibility");
            if(legacyWebViewOnly){
                unavailableWebView(getTargetContext());
                result.putString("stream","PASS unavailable WebView, API "+android.os.Build.VERSION.SDK_INT);
                finish(-1,result);
                return;
            }
            RuntimeException fake=new IllegalStateException("some sensitive test path");
            fake.setStackTrace(new StackTraceElement[]{
                new StackTraceElement("ru.readex.reader.ReaderActivity","onCreate","/sdcard/private/fake.fb2",42),
                new StackTraceElement("com.external.Other","doNotInclude","private",54)});
            String report=TapexApplication.summary(fake);
            check(report.endsWith("ReaderActivity.onCreate:42")&&!report.contains("sensitive")
                &&!report.contains("private")&&!report.contains("fake.fb2")&&!report.contains("doNotInclude"),"minimal crash summary");
            if(!cloudOnly)verifiedRemoval(getTargetContext());
            if(storageOnly){
                result.putString("stream","PASS verified removal and same-size replacement, API "+android.os.Build.VERSION.SDK_INT);
                finish(-1,result);
                return;
            }
            if(cloudOnly){
                cloud();
                result.putString("stream","PASS cloud WebView, previous provider migration and scheduler");
                finish(-1,result);
                return;
            }
            java.util.concurrent.FutureTask<Void> selection=new java.util.concurrent.FutureTask<>(()->{
                textActions(getTargetContext());
                cardSignature(getTargetContext());
                cardGroups(getTargetContext());
                return null;
            });
            runOnMainSync(selection);
            selection.get();
            cloud();
            BookFileEditTest.run(getTargetContext());
            editions(getTargetContext());
            sampleNotices();
            noteTags();
            launchThemes(getTargetContext());
            smartShelves(getTargetContext());
            folderNavigation(getTargetContext());
            networkCatalogs(getTargetContext());
            searchAndComics(getTargetContext());
            combinedSearch();
            downloadAliases();
            catalogHashes(getTargetContext());
            test(getTargetContext());
            result.putString("stream","PASS shelf order, cloud WebView, previous provider migration, copy counts, edition matching, duplicate merge, file edits, ZIP, renamed files, shortcut resolution, reading styles, reading filters, smart collections, note tags, launch themes, widget privacy, speech pauses, voice filtering, vocabulary, selection defaults, card signature, OPDS, Calibre, optional cover search, wrapped CBZ and catalog digests");
            finish(-1,result);
        }catch(Throwable failure){
            result.putString("stream",android.util.Log.getStackTraceString(failure));
            finish(0,result);
        }
    }
    private void previewCache(Context app)throws Exception{
        class Packs implements CloudPreviews.Store {
            final Map<String,byte[]> data=new HashMap<>();
            int gets,puts;
            public boolean hasCovers(String id){return data.containsKey(id);}
            public void checkActive(){}
            public String putCovers(byte[] bytes){
                puts++;
                String key=CloudPreviews.hash(bytes);
                data.put(key,bytes);
                return key;
            }
            public byte[] getCovers(String key){gets++;return data.get(key);}
        }
        Packs packs=new Packs();
        CloudPreviews previews=new CloudPreviews(app,packs);
        JSONObject remote=new JSONObject();
        String[] ids={"a".repeat(64),"b".repeat(64)};
        List<String> custom=new ArrayList<>();
        try{
            for(int i=0;i<2;i++){
                Book book=new Book("Cloud.epub","/data/test/preview-"+i);
                custom.add(book.readerId());
                Bitmap image=Bitmap.createBitmap(480,720,Bitmap.Config.ARGB_8888);
                image.eraseColor(i==0?Color.RED:Color.BLUE);
                BookCovers.setCustom(app,Collections.singletonList(book.readerId()),image);
                JSONObject entry=new JSONObject().put("name","Test.epub").put("title","Title").put("author","Author")
                    .put("series","Cycle").put("volume",i+1).put("size",5);
                previews.stage(book,entry,null);
                remote.put(ids[i],entry);
            }
            previews.flush();
            check(packs.puts==1,"one pack for two covers");
            CloudPreviews.clear(app);
            previews.preload(remote);
            previews.preload(remote);
            check(packs.gets==1,"unchanged previews are not fetched again");
            for(int i=0;i<2;i++){
                JSONObject entry=remote.getJSONObject(ids[i]);
                CloudLibrary.Remote row=new CloudLibrary.Remote(ids[i],entry);
                Bitmap preview=BookCovers.load(app,row,CatalogRules.load(app));
                check(preview!=null&&preview.getWidth()<=128&&preview.getHeight()<=180,"thumbnail bounds");
                check((Color.red(preview.getPixel(0,0))>128)==(i==0),"correct preview");
                check(row.volume==i+1&&row.seriesKey().equals(Book.seriesKey("Cycle","Author")),"cloud series and volume");
                previews.stage(new Book("Cloud.epub","/data/test/preview-"+i),new JSONObject(),entry);
            }
            previews.flush();
            check(packs.puts==1,"unchanged covers are not published again");
            CloudPreviews.clear(app);
            previews.preload(remote);
            check(packs.gets==2,"evicted previews are restored");
        }finally{
            BookCovers.setCustom(app,custom,null);
            CloudPreviews.clear(app);
        }
    }

    private void partialDownloads(Context context)throws Exception{
        byte[] body=("qa-"+UUID.randomUUID()).getBytes(UTF_8);
        String key=CloudPreviews.hash(body);
        String next=CloudPreviews.hash((key+"-next").getBytes(UTF_8));
        JSONObject data=new JSONObject().put("name","Test.txt").put("title","Test")
            .put("author","Author").put("size",body.length).put("series","Cycle").put("volume",1);
        CloudLibrary.Remote first=new CloudLibrary.Remote(key,data);
        CloudLibrary.Remote second=new CloudLibrary.Remote(next,data);
        class FakeSource implements CloudLibrary.BookSource {
            int calls;
            public void checkActive(){}
            public void getBook(String ignored,String digest,long size,File file)throws Exception{
                calls++;
                if(key.equals(digest)){Files.write(file.toPath(),body);return;}
                Files.write(file.toPath(),new byte[]{1,2});
                throw new CloudFiles.Problem(R.string.sync_paused);
            }
        }
        FakeSource files=new FakeSource();
        File parent=new File(context.getFilesDir(),"transferred-books");
        File one=new File(parent,key),two=new File(parent,next);
        check(!one.exists()&&!two.exists(),"fresh test destinations");
        try{
            CloudLibrary.Downloads downloads=new CloudLibrary.Downloads(context);
            Book done=downloads.receive(context,files,CloudSync.prefs(context),first);
            boolean interrupted=false;
            try{downloads.receive(context,files,CloudSync.prefs(context),second);}
            catch(CloudFiles.Problem e){interrupted=e.label==R.string.sync_paused;}
            check(interrupted&&two.list().length==0&&Arrays.equals(body,Files.readAllBytes(new File(done.location).toPath())),
                "interrupted download cleans only the incomplete file");
            Book again=new CloudLibrary.Downloads(context).receive(context,files,CloudSync.prefs(context),first);
            check(again.identity.equals(done.identity)&&files.calls==2,"retry reuses verified local file");
        }finally{
            File target=new File(one,"Test.txt");
            new BookEdits(context).remove(Collections.singleton(target.getAbsolutePath()));
            target.delete();one.delete();two.delete();
        }
    }

    private void verifyVariant(Context context)throws Exception{
        String pkg=context.getPackageName();
        check("ru.tapex.reader.debug".equals(pkg),"instrumentation must target Tapex Debug");
        android.content.pm.PackageManager pm=context.getPackageManager();
        android.content.pm.ProviderInfo provider=pm.resolveContentProvider(pkg+".share",0);
        check(provider!=null&&pkg.equals(provider.packageName)&&BookShare.class.getName().equals(provider.name),
            "sharing belongs to this installation");
        check(!AppUpdates.websiteChannel(false,"")&&!AppUpdates.websiteChannel(true,"configured")
            &&AppUpdates.websiteChannel(false,"configured"),"only explicit website builds offer downloads");
        check(!AppUpdates.supportsWebsiteUpdates(context),"debug does not offer website updates");
    }

    private void unavailableWebView(Context context)throws Exception{
        int message=R.string.webview_data_unavailable;
        check(ReaderWeb.dataError(context,R.string.sync_invalid)==message
            &&CloudSync.errorLabel("webview_data_unavailable")==message&&!CloudSyncJob.retryable(message),
            "explain missing provider without scheduling retries");
        java.util.concurrent.CompletableFuture<String> snapshot=new java.util.concurrent.CompletableFuture<>();
        java.util.concurrent.CompletableFuture<String> notes=new java.util.concurrent.CompletableFuture<>();
        java.util.concurrent.CompletableFuture<JSONObject> sync=new java.util.concurrent.CompletableFuture<>();
        String revision=ReadingBackup.lastRestore();
        runOnMainSync(()->{
            ReadingBackup.transferSnapshot(context,snapshot::complete);
            ReadingBackup.readNotes(context,notes::complete);
            ReadingBackup.synchronize(context,"test",new org.json.JSONArray(),"",()->true,sync::complete);
        });
        check(snapshot.get(5,java.util.concurrent.TimeUnit.SECONDS)==null
            &&notes.get(5,java.util.concurrent.TimeUnit.SECONDS)==null
            &&sync.get(5,java.util.concurrent.TimeUnit.SECONDS)==null
            &&java.util.Objects.equals(revision,ReadingBackup.lastRestore()),"no empty snapshots or writes");
    }

    private void cloud()throws Exception{
        Context context=getTargetContext();
        check(!CloudSync.prefs(context).contains(CloudSync.TYPE),"use a clean emulator without a cloud account");
        previewCache(context);
        partialDownloads(context);
        String id="0123456789abcdef0123456789abcdef";
        CloudSync.prefs(context).edit().putString(CloudSync.TYPE,"yandex")
            .putString("auth","obsolete").putBoolean(CloudLibrary.CATALOG,true).apply();
        android.content.SharedPreferences migrated=CloudSync.prefs(context);
        check(!migrated.contains("auth")&&!migrated.contains(CloudSync.TYPE)&&migrated.contains("last-scope")
            &&!migrated.contains(CloudLibrary.CATALOG),"former provider disconnected before Drive authorization");
        java.util.concurrent.CountDownLatch latch=new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<JSONObject> output=new java.util.concurrent.atomic.AtomicReference<>();
        String digest="aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
        String peer="abcdef0123456789abcdef0123456789";
        JSONObject pos=new JSONObject().put("clock",new JSONObject().put(peer,1))
            .put("value",new JSONObject().put("index",2).put("offset",0.5).put("progress",32));
        JSONObject remote=new JSONObject().put("version",1).put("id",peer)
            .put("books",new JSONObject().put(digest,new JSONObject().put("pos",pos)));
        android.content.SharedPreferences prefs=CloudSync.prefs(context);
        check(CloudLibrary.available(prefs).isEmpty(),"cloud disabled by default");
        // Disconnect now retains the last applied baseline. The previous run
        // removed this fixture locally, which would legitimately sync a deletion.
        prefs.edit().remove("base-words").remove("applying-words").apply();
        syncQueue(context,prefs);
        prefs.edit().putBoolean(CloudData.SHELVES,true).putBoolean(CloudData.WORDS,true)
            .putBoolean(CloudData.STATS,true).apply();
        CloudData extra=new CloudData(context);
        JSONObject card=new JSONObject().put("language","en").put("word","testword").put("time",1)
            .put("id","12345678-4321-4321-4321-123456789012").put("unified",true)
            .put("meaning","пример").put("examples",new org.json.JSONArray());
        JSONObject clock=new JSONObject().put(peer,1);
        extra.prepare(kind->{
            JSONObject doc=new JSONObject().put("version",1).put("id",peer);
            if(kind.equals(CloudData.STATS)){
                doc.put("days",new JSONObject()).put("elapsed",new JSONObject())
                    .put("dates",new JSONObject().put(digest,"2026-03-01/2026-03-10"));
            }else{
                boolean words=kind.equals(CloudData.WORDS);
                JSONObject entry=new JSONObject().put("clock",clock).put("value",words?card:new JSONObject().put("rank",2));
                doc.put("items",new JSONObject().put(words?"en|testword":digest+":group:CloudTest",entry));
            }
            return new org.json.JSONArray().put(doc);
        });
        runOnMainSync(()->ReadingBackup.synchronize(context,id,new org.json.JSONArray().put(remote),"",extra.input,()->true,result->{
            output.set(result);latch.countDown();
        }));
        check(latch.await(20,java.util.concurrent.TimeUnit.SECONDS)&&output.get()!=null&&output.get().has("count"),"sync WebView bridge");
        check(output.get().getJSONObject("upload").getJSONObject("books").getJSONObject(digest)
            .getJSONObject("pos").getJSONObject("value").getInt("progress")==32,"cross the native / JS boundary");
        extra.apply(output.get().getJSONObject("sections"));
        check(Vocabulary.storage(context).getString("en|testword","").contains("пример"),"synced vocabulary");
        String baseWords=prefs.getString("base-words","");
        prefs.edit().remove("base-words").putString("applying-words",
            new JSONObject(baseWords).getJSONObject("items").toString()).apply();
        CloudData interrupted=new CloudData(context);
        interrupted.prepare(kind->new org.json.JSONArray());
        check(new JSONObject(interrupted.input).getJSONObject("words").getJSONObject("base").getJSONObject("items")
            .getJSONObject("en|testword").getJSONObject("clock").getInt(peer)==1,"resume applied vocabulary across JSON key order");
        prefs.edit().putString("base-words",baseWords).remove("applying-words").apply();
        JSONObject info=new JSONObject().put("name","Test.epub").put("title","Cloud title").put("author","Author").put("size",5);
        CloudLibrary.Remote pending=new CloudLibrary.Remote(digest,info);
        JSONObject second=new JSONObject(info.toString()).put("series","Cycle").put("volume",2);
        JSONObject first=new JSONObject(second.toString()).put("volume",1).put("size",8);
        CloudLibrary.Remote vol2=new CloudLibrary.Remote("2".repeat(64),second);
        CloudLibrary.Remote vol1=new CloudLibrary.Remote("1".repeat(64),first);
        List<CloudLibrary.Remote> candidates=Arrays.asList(vol2,pending,vol1,vol2);
        CloudDownloads.Plan seriesPlan=new CloudDownloads.Plan(candidates,vol1.seriesKey());
        check(seriesPlan.books.equals(Arrays.asList(vol1,vol2))&&seriesPlan.bytes==13,
            "series plan excludes unrelated books, orders volumes and deduplicates");
        CloudDownloads.Plan allPlan=new CloudDownloads.Plan(candidates,null);
        check(allPlan.books.size()==3&&allPlan.bytes==18,"library plan deduplicates");
        boolean rejected=false;
        try{new CloudLibrary.Remote(digest,new JSONObject(info.toString()).put("name","../test.epub"));}
        catch(java.io.IOException expected){rejected=true;}
        check(rejected,"remote traversal");
        CatalogRules defaults=new CatalogRules(CatalogRules.DEFAULT_EXTENSIONS,CatalogRules.DEFAULT_FOLDERS);
        check(defaults.folders.isEmpty(),"fresh installs do not inherit private folder exclusions");
        check(new CatalogRules("","Private").blocksFolder("/storage/emulated/0/Private/books"),"custom folder exclusion retained");
        check("Title".equals(LibraryCoverTile.shelfText("Title")),"plain LTR label");
        String rtl="القارب الصغير";
        String display=LibraryCoverTile.shelfText(rtl);
        check(display.contains(rtl)&&!android.text.TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(display,0,display.length()),
            "RTL metadata retains its text within an LTR catalogue");
        for(String name:new String[]{"manual.pdf","novel.txt"}){
            Book stored=new Book(name,context.getFilesDir()+"/transferred-books/"+digest+"/"+name);
            check(!defaults.allows(stored)&&defaults.visibleInLibrary(context,stored),"explicit download stays visible");
            check(!defaults.visibleInLibrary(context,new Book(name,"/sdcard/Download/"+name)),"device scan exclusions remain active");
        }
        Book copy=new Book("Original.epub","/data/test/cloud-download.epub");
        prefs.edit().putString(CloudLibrary.REMOTE,new JSONObject().put(vol2.digest,second)
            .put(vol1.digest,first).put(digest,info).toString()).apply();
        Map<String,Book> completed=new LinkedHashMap<>();
        completed.put(digest,copy);
        completed.put(vol1.digest,new Book("One.epub","/data/test/one.epub"));
        CloudData.received(context,completed);
        JSONObject remaining=new JSONObject(prefs.getString(CloudLibrary.REMOTE,"{}"));
        check(remaining.length()==1&&remaining.has(vol2.digest),"partial batch retains unfinished downloads");
        check(prefs.getStringSet(CloudLibrary.SYNCED,Collections.emptySet()).contains(CloudLibrary.stamp(copy)),
            "downloaded copy is not enqueued for upload again");
        LibraryShelves synced=new LibraryShelves(context);
        check(synced.groups.get("CloudTest").contains(copy.identity)&&
            synced.order("group:CloudTest").get(copy.identity)==2,"collection restored on download");
        check(new ReadingStatus(context).dates(copy.identity).equals("2026-03-01/2026-03-10"),"reading dates restored");
        synced.forget(Collections.singleton(copy.identity));
        new ReadingStatus(context).remove(Collections.singleton(copy.identity));
        Vocabulary.storage(context).edit().remove("en|testword").apply();
        prefs.edit().putString(CloudSync.TYPE,CloudSync.GOOGLE).putString("account","test-account")
            .putString("device",id).apply();
        java.util.concurrent.CountDownLatch disconnected=new java.util.concurrent.CountDownLatch(1);
        runOnMainSync(()->CloudSync.disconnect(context,ok->{if(ok)disconnected.countDown();}));
        check(disconnected.await(20,java.util.concurrent.TimeUnit.SECONDS),"disconnect cloud");
        check(!prefs.contains("auth")&&!prefs.contains(CloudSync.TYPE)&&!prefs.contains("account")
            &&!CloudSyncJob.enabled(prefs)&&!prefs.contains(CloudSyncJob.PENDING)
            &&prefs.getBoolean(CloudData.WORDS,false)
            &&prefs.contains("last-scope")&&id.equals(prefs.getString("device",null))
            &&baseWords.equals(prefs.getString("base-words",null)),"disconnect forgets credentials but retains replica baseline");
        prefs.edit().remove("base-words").apply();
    }

    private void syncQueue(Context context,android.content.SharedPreferences prefs)throws Exception{
        android.app.job.JobScheduler scheduler=context.getSystemService(android.app.job.JobScheduler.class);
        java.util.concurrent.FutureTask<Void> test=new java.util.concurrent.FutureTask<>(()->{
            try{
                CloudSyncJob.enqueue(context);
                check(!prefs.contains(CloudSyncJob.PENDING),"disconnected app does not enqueue");
                prefs.edit().putString(CloudSync.TYPE,CloudSync.GOOGLE).putBoolean(CloudSync.AUTO,false).apply();
                Book fresh=new Book("Fresh.epub","/data/test/new.epub","","",5,1024);
                List<Book> scan=Collections.singletonList(fresh);
                prefs.edit().putBoolean(CloudLibrary.CATALOG,true).apply();
                check(!CloudSyncJob.hasNewFiles(context,Collections.emptyList(),scan),"manual uploads stay manual");
                CloudSyncJob.enqueue(context);
                check(scheduler.getPendingJob(CloudSyncJob.ID)==null,"manual sync stays manual");
                prefs.edit().putBoolean(CloudSync.AUTO,true).apply();
                check(CloudSyncJob.hasNewFiles(context,Collections.emptyList(),scan),"new files schedule upload");
                prefs.edit().putBoolean(CloudLibrary.SELECTIVE,true).apply();
                check(!CloudSyncJob.hasNewFiles(context,Collections.emptyList(),scan),"empty selection never queues uploads");
                String approvedHash="a".repeat(64),otherHash="b".repeat(64);
                check(new CloudLibrary.Uploads(prefs).source(approvedHash,scan)==null,"no selected file or cover");
                Book copy=new Book("Fresh.epub","/data/test/other.epub","","",5,1024);
                prefs.edit().putStringSet(CloudLibrary.SELECTED,Collections.singleton(fresh.readerId())).apply();
                check(CloudLibrary.legacySelection(prefs)&&!new CloudLibrary.Uploads(prefs).includes(approvedHash),"legacy path cannot authorize a different file");
                prefs.edit().putStringSet(CloudLibrary.SELECTED,Collections.singleton(approvedHash))
                    .putStringSet(CloudLibrary.PREFERRED,Collections.singleton(fresh.readerId())).apply();
                CloudLibrary.Uploads selected=new CloudLibrary.Uploads(prefs);
                check(CloudSyncJob.hasNewFiles(context,Collections.emptyList(),scan),"selected file queues upload");
                check(selected.source(otherHash,scan)==null,"same path different bytes not selected");
                check(selected.source(approvedHash,Collections.singletonList(copy))==copy,"renamed file keeps permission");
                check(selected.source(approvedHash,java.util.Arrays.asList(copy,fresh))==fresh,"use selected edition metadata");
                prefs.edit().remove(CloudLibrary.SELECTIVE).remove(CloudLibrary.SELECTED).remove(CloudLibrary.PREFERRED).apply();
                check(CloudSyncJob.retryable(R.string.sync_wifi_wait),"retry files when Wi-Fi returns");
                check(!CloudFiles.waitingForWifi(context,prefs),"network restriction is opt-in");
                prefs.edit().putBoolean(CloudLibrary.WIFI,true).apply();
                CloudFiles transport=CloudFiles.google("test","ffffffffffffffffffffffffffffffff");
                boolean blocked=CloudFiles.waitingForWifi(context,prefs);
                try{
                    transport.fileNetwork(context,prefs);
                    check(!blocked,"requires Wi-Fi before file transport");
                }catch(CloudFiles.Problem missing){
                    check(blocked&&missing.label==R.string.sync_wifi_wait,"explain Wi-Fi restriction");
                }finally{prefs.edit().remove(CloudLibrary.WIFI).apply();}
                check(!CloudSyncJob.hasNewFiles(context,scan,scan),"unchanged scan");
                prefs.edit().putStringSet(CloudLibrary.SYNCED,Collections.singleton(CloudLibrary.stamp(fresh))).apply();
                check(!CloudSyncJob.hasNewFiles(context,Collections.emptyList(),scan),"known cloud copy");
                prefs.edit().remove(CloudLibrary.SYNCED).remove(CloudLibrary.CATALOG).apply();
                check(!CloudSyncJob.hasNewFiles(context,Collections.emptyList(),scan),"files turned off");
                CloudSync.onLibrary(context,()->false);
                android.app.job.JobInfo job=scheduler.getPendingJob(CloudSyncJob.ID);
                check(job!=null&&job.isPersisted()&&job.getNetworkType()==android.app.job.JobInfo.NETWORK_TYPE_ANY,
                    "immediate Home still schedules a durable network job");
                long first=prefs.getLong(CloudSyncJob.PENDING,0);
                CloudSyncJob.enqueue(context);
                long next=prefs.getLong(CloudSyncJob.PENDING,0);
                check(next>first&&CloudSyncJob.complete(context,first,0,false),"old upload cannot clear newer edits");
                check(CloudSyncJob.complete(context,next,R.string.sync_network,false),"network error retries");
                check(CloudSyncJob.complete(context,next,R.string.sync_busy,true),"throttled cloud retries");
                check(CloudSyncJob.coolingDown(prefs),"automatic foreground attempts respect throttling");
                check(!CloudSyncJob.retryable(R.string.sync_conflict)&&!CloudSyncJob.retryable(R.string.sync_google_denied),
                    "conflicts and sign-in wait for user");
                check(prefs.contains(CloudSyncJob.PENDING)&&scheduler.getPendingJob(CloudSyncJob.ID)!=null,"pending edits persist");
                check(!CloudSyncJob.complete(context,next,0,false)&&!prefs.contains(CloudSyncJob.PENDING)&&
                    scheduler.getPendingJob(CloudSyncJob.ID)==null,"successful foreground exchange cancels retry");
                check(!CloudSyncJob.coolingDown(prefs),"success resets throttle window");
            }finally{
                CloudSyncJob.clear(context);
                prefs.edit().remove(CloudSync.TYPE).remove(CloudSync.AUTO).remove(CloudLibrary.CATALOG).remove(CloudLibrary.SYNCED).apply();
            }
            return null;
        });
        runOnMainSync(test);
        test.get();
    }

    private static void noteTags()throws Exception{
        JSONObject note=new JSONObject().put("position",new JSONObject().put("index",0).put("offset",0))
            .put("note","Своя заметка").put("quote","Цитата #оригинал")
            .put("tags",new org.json.JSONArray().put("Мир книги").put("Мир Книги").put("Ёж"));
        LibraryNotes.Entry item=new LibraryNotes.Entry(null,"test","",note,"Книга");
        check(item.tags.size()==2&&item.tags.containsKey("еж")&&item.search.contains("#мир книги"),"search and tag key");
        List<LibraryNotes.Entry> notes=Collections.singletonList(item);
        check(LibraryNotes.plainText(notes,"Test").contains("#Мир книги  #Ёж"),"plain text tags");
        check(LibraryNotes.markdown(notes,"Test").contains("\\#Мир книги  \\#Ёж"),"escaped Markdown tags");
        check(item.quote.equals("Цитата #оригинал"),"never rewrite the source quote");
        String prefix="bookmarks:position:00000000-0000-0000-0000-00000000000";
        JSONObject records=new JSONObject().put(prefix+"2",new org.json.JSONArray().put(note))
            .put(prefix+"1",new org.json.JSONArray().put(note).put(note));
        List<LibraryNotes.Entry> same=LibraryNotes.read(records,Collections.emptyMap(),"Книга");
        check(same.size()==3&&same.get(0).bookLabel().equals(same.get(1).bookLabel())&&
            !same.get(1).bookLabel().equals(same.get(2).bookLabel()),"distinct labels by edition");
        check(LibraryNotes.plainText(same,"Test").contains(same.get(2).bookLabel()),"edition label in export");
        records.remove(prefix+"1");
        check("Книга".equals(LibraryNotes.read(records,Collections.emptyMap(),"Книга").get(0).bookLabel()),"single label");
    }
    private static void launchThemes(Context context)throws Exception{
        if(android.os.Build.VERSION.SDK_INT<31)return;
        JSONObject palette;
        try(java.io.InputStream input=context.getAssets().open(ReadingAppearance.PALETTE)){
            try(Scanner scanner=new Scanner(input,"UTF-8")){palette=new JSONObject(scanner.useDelimiter("\\A").next());}
        }
        android.content.res.Resources resources=context.getResources();
        for(String mode:Arrays.asList("light","dark")){
            JSONObject presets=palette.getJSONObject(mode);
            for(Iterator<String> names=presets.keys();names.hasNext();){
                String name=names.next();
                int paper=Color.parseColor(presets.getJSONArray(name).getString(1));
                for(LauncherIcon icon:LauncherIcon.values()){
                    String shape=icon.name().toLowerCase(Locale.ROOT);
                    String style="TapexLaunch_"+name+"_"+shape;
                    int id=resources.getIdentifier(style,"style",context.getPackageName());
                    check(id!=0,"missing launch theme "+style);
                    android.content.res.Resources.Theme theme=resources.newTheme();
                    theme.applyStyle(id,true);
                    android.util.TypedValue value=new android.util.TypedValue();
                    check(theme.resolveAttribute(android.R.attr.windowSplashScreenBackground,value,true)
                        &&value.data==paper,"wrong launch color "+style);
                    check(theme.resolveAttribute(android.R.attr.windowSplashScreenAnimatedIcon,value,true)
                        &&resources.getResourceEntryName(value.resourceId).equals("launch_"+shape+"_"+mode)
                        &&resources.getDrawable(value.resourceId,theme)!=null,"wrong launch sign "+style);
                }
            }
        }
    }

    private static void smartShelves(Context context){
        android.content.SharedPreferences prefs=context.getSharedPreferences("qa-smart-shelves",0);
        prefs.edit().clear().commit();
        try{
            SmartShelves store=new SmartShelves(prefs);
            SmartShelves.Rule rule=new SmartShelves.Rule(null,"Новинки","Путь",LibraryActivity.StatusFilter.NEW,
                "Стругацкие","мир","FB2","",7,true);
            long now=1_800_000_000_000L;
            Book first=new Book("one.fb2","/sdcard/Books/one.fb2","В путь","Стругацкие",1,1,"","Мир Полудня",1);
            Book other=new Book("two.fb2","/sdcard/Books/two.fb2","В путь","Другой",1,1,"","Мир Полудня",2);
            check(!rule.includes(context,Collections.singletonList(other),null,Collections.emptyMap()),"different author");
            check(rule.includes(context,Arrays.asList(other,first),null,Collections.emptyMap()),"new arrival matches all fields");
            check(!rule.matches("Стругацкие","Мир","EPUB","","путь"),"different format");
            check(!rule.matches("Стругацкие","Цикл","FB2","","путь"),"different series");
            check(rule.accepts(-1,now,now)&&!rule.accepts(0,now,now)&&!rule.accepts(100,now,now),"leave on first read");
            check(!rule.accepts(-1,-1,now)&&!rule.accepts(-1,now-7L*86400000,now),"unknown or expired arrival");
            store.save(rule);
            SmartShelves reopened=new SmartShelves(prefs);
            SmartShelves.Rule loaded=reopened.rules.get(rule.key);
            check(loaded.pinned&&loaded.days==7&&loaded.status==rule.status&&loaded.name.equals(rule.name),"restore collection");
            check(reopened.duplicate(null,"НОВИНКИ")&&!reopened.duplicate(rule.key,rule.name),"duplicate name");
            reopened.save(new SmartShelves.Rule(rule.key,"Книги","",LibraryActivity.StatusFilter.READING,"","","","",0,false));
            check(new SmartShelves(prefs).rules.size()==1&&!reopened.rules.get(rule.key).pinned,"edit in place");
            reopened.remove(rule.key);
            check(new SmartShelves(prefs).rules.isEmpty(),"delete only definition");
        }finally{prefs.edit().clear().commit();}
    }
    private static void folderNavigation(Context context) throws Exception {
        Uri root=Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ABooks");
        Uri provider=Uri.parse("content://provider.test/tree/root");
        Uri distant=Uri.parse("content://provider.test/tree/root/document/155");
        Map<Uri,String> roots=new HashMap<>();
        roots.put(root,"Книги");roots.put(provider,"Облако");
        Map<String,String> parents=Collections.singletonMap(provider.toString(),
            new JSONObject().put(distant.toString(),"School/Physics/").toString());
        LibraryFolders index=new LibraryFolders(context,roots,parents,roots.keySet(),true);
        Book local=new Book("one.pdf","/sdcard/Books/QA/Science/one.pdf");
        Book loose=new Book("two.fb2","/sdcard/Books/two.fb2");
        Book remote=new Book("three.epub",distant.toString());
        String path=index.route(local),home=index.route(loose);
        check(index.title(path).equals("Книги  ›  QA  ›  Science"),"physical path under a connected root");
        check(index.title(index.route(remote)).equals("Облако  ›  School  ›  Physics"),"opaque provider path");
        check(LibraryFolders.up(LibraryFolders.up(path)).equals(home),"return to the root");
        SmartShelves.Rule nested=new SmartShelves.Rule(null,"Books","",LibraryActivity.StatusFilter.ALL,"","","PDF",home,0,false);
        check(nested.includes(context,Collections.singletonList(local),index,Collections.emptyMap()),"include descendant");
        check(!nested.includes(context,Arrays.asList(loose,new Book("out.pdf",distant.toString())),index,Collections.emptyMap()),
            "folder and format must match the same copy");
        LibraryFolders.Level level=index.new Level(home,true);
        check(level.include(loose,false)&&!level.include(local,false)&&!level.include(remote,false),"only direct books");
        check(level.children().size()==1&&level.children().get(0).name.equals("QA"),"only direct folders");
        check(level.include(local,true)&&!level.include(remote,true),"search nested folders in scope");
        LibraryFolders unavailable=new LibraryFolders(context,roots,parents,Collections.emptySet(),false);
        check(unavailable.route(local).isEmpty()&&unavailable.route(remote).isEmpty(),"lost grants hide contents");
        for(LibraryFolders.Row row:unavailable.new Level("",true).children())check(row.denied,"allow reconnect");
    }

    private void editions(Context context)throws Exception{
        File root=Files.createTempDirectory(context.getCacheDir().toPath(),"edition").toFile();
        // Reader state follows a file by content hash, even in a fresh temporary directory.
        String passage="У подножия горы начиналась длинная тропа, по которой герой шагал к морю. "+root.getName();
        String line="Дверь открылась.";
        String fb="<?xml version='1.0' encoding='utf-8'?><FictionBook xmlns='http://www.gribuser.ru/xml/fictionbook/2.0'><description><title-info><book-title>Тест</book-title></title-info></description><body><section><p>"+line+"</p><p>"+passage+"</p><p>"+line+"</p></section></body></FictionBook>";
        java.util.concurrent.ExecutorService worker=java.util.concurrent.Executors.newSingleThreadExecutor();
        try{
            Book old=new Book("one.txt",new File(root,"one.txt").getPath());
            Book newer=new Book("two.fb2",new File(root,"two.fb2").getPath());
            Book third=new Book("three.fb2",new File(root,"three.fb2").getPath());
            Book copy=new Book("copy.fb2",new File(root,"copy.fb2").getPath());
            Files.write(new File(old.location).toPath(),passage.getBytes(UTF_8));
            Files.write(new File(newer.location).toPath(),fb.getBytes(UTF_8));
            Files.write(new File(third.location).toPath(),fb.replace("Тест","Тест 2").getBytes(UTF_8));
            Files.write(new File(copy.location).toPath(),fb.getBytes(UTF_8));
            JSONObject anchor=new JSONObject().put("index",0).put("offset",0);
            org.json.JSONArray notes=new org.json.JSONArray();
            for(String quote:Arrays.asList(passage,line))notes.put(new JSONObject().put("position",anchor).put("quote",quote));
            JSONObject seed=new JSONObject().put("bookmarks:position:"+old.readerId(),notes);
            java.util.concurrent.CompletableFuture<String> init=new java.util.concurrent.CompletableFuture<>();
            runOnMainSync(()->ReadingBackup.importState(context,seed,init::complete));
            check("true".equals(init.get(23,java.util.concurrent.TimeUnit.SECONDS)),"seed");
            JSONObject preview=review(context,worker,newer,old,false,0);
            check(preview.getInt("total")==2&&preview.getInt("missed")==1,"only the unique quote can be located "+preview);
            JSONObject snapshot=editionSnapshot(context);
            JSONObject located=snapshot.getJSONArray("bookmarks:position:"+newer.readerId()).getJSONObject(0);
            check(located.has("highlightCfi"),"matched FB2 highlight");
            JSONObject position=new JSONObject().put("position:"+newer.readerId(),located.getJSONObject("position"));
            java.util.concurrent.CompletableFuture<String> saved=new java.util.concurrent.CompletableFuture<>();
            runOnMainSync(()->ReadingBackup.importState(context,position,saved::complete));
            check("true".equals(saved.get(23,java.util.concurrent.TimeUnit.SECONDS)),"set position");
            JSONObject change=review(context,worker,third,newer,false,1);
            check(change.getJSONArray("books").getJSONObject(1).getBoolean("position"),"find new reading position");
            JSONObject merge=review(context,worker,copy,newer,true,1);
            check(merge.getBoolean("exact"),"same file");
            JSONObject end=editionSnapshot(context);
            check(end.has("position:"+copy.readerId())&&end.has("position:"+third.readerId()),"reading positions");
            check(end.getJSONArray("bookmarks:position:"+copy.readerId()).length()==2,"merged bookmarks");
            check(!end.has("bookmarks:position:"+newer.readerId()),"single owner");
            check(end.has("bookmarks:position:"+old.readerId()),"preserve original edition");
            EditionSession[] stale=new EditionSession[1];
            java.util.concurrent.CompletableFuture<JSONObject> ready=new java.util.concurrent.CompletableFuture<>();
            runOnMainSync(()->stale[0]=new EditionSession(context,worker,Arrays.asList(newer,copy),true,ready::complete));
            check(ready.get(40,java.util.concurrent.TimeUnit.SECONDS)!=null,"preview duplicate");
            Files.write(new File(newer.location).toPath(),fb.replace("Тест","Тост").getBytes(UTF_8));
            java.util.concurrent.CompletableFuture<Boolean> rejected=new java.util.concurrent.CompletableFuture<>();
            runOnMainSync(()->stale[0].commit(1,rejected::complete));
            check(!rejected.get(30,java.util.concurrent.TimeUnit.SECONDS),"reject changed book");
            check(editionSnapshot(context).getJSONArray("bookmarks:position:"+copy.readerId()).length()==2,"no changes on rejection");
            LibraryShelves shelves=new LibraryShelves(context);
            shelves.addTo("QA editions",Collections.singletonList(old.identity));
            shelves.toggle(LibraryShelves.QUEUE,Collections.singletonList(old.identity),false);
            shelves.consolidate(Collections.singletonList(old.identity),newer.identity);
            LibraryShelves stored=new LibraryShelves(context);
            check(stored.archive.contains(old.identity)&&stored.groups.get("QA editions").contains(newer.identity)
                &&stored.order(LibraryShelves.QUEUE).containsKey(newer.identity),"shelves");
            stored.forget(Arrays.asList(old.identity,newer.identity));
        }finally{
            worker.shutdownNow();
            for(File f:root.listFiles())f.delete();
            root.delete();
        }
    }
    private JSONObject editionSnapshot(Context context)throws Exception{
        java.util.concurrent.CompletableFuture<String> result=new java.util.concurrent.CompletableFuture<>();
        runOnMainSync(()->ReadingBackup.exportState(context,result::complete));
        return new JSONObject(result.get(23,java.util.concurrent.TimeUnit.SECONDS));
    }
    private JSONObject review(Context context,java.util.concurrent.Executor worker,Book target,Book source,boolean exact,int choice)throws Exception{
        EditionSession[] session=new EditionSession[1];
        java.util.concurrent.CompletableFuture<JSONObject> result=new java.util.concurrent.CompletableFuture<>();
        runOnMainSync(()->session[0]=new EditionSession(context,worker,Arrays.asList(target,source),exact,result::complete));
        JSONObject info=result.get(40,java.util.concurrent.TimeUnit.SECONDS);
        check(info!=null,"review "+target.name);
        java.util.concurrent.CompletableFuture<Boolean> saved=new java.util.concurrent.CompletableFuture<>();
        runOnMainSync(()->session[0].commit(choice,saved::complete));
        check(saved.get(30,java.util.concurrent.TimeUnit.SECONDS),"commit "+target.name+" "+info);
        return info;
    }
    private void combinedSearch() throws Exception {
        // Two independent feeds on loopback. A disabled feed must not receive the query.
        try(java.net.ServerSocket local=new java.net.ServerSocket(0,8,java.net.InetAddress.getByName("127.0.0.1"))){
            List<String> paths=Collections.synchronizedList(new ArrayList<>());
            Thread server=new Thread(()->{
                while(!local.isClosed()){
                    try(java.net.Socket socket=local.accept()){
                        socket.setSoTimeout(2000);
                        java.io.BufferedReader request=new java.io.BufferedReader(new java.io.InputStreamReader(socket.getInputStream(),UTF_8));
                        String first=request.readLine();
                        if(first==null)continue;
                        String path=first.split(" ")[1];
                        paths.add(path);
                        while(true){String line=request.readLine();if(line==null||line.isEmpty())break;}
                        String feed=path.equals("/narrow?q=lighthouse")?
                                "<feed><link rel='next' href='?page=2'/>"+
                                "<entry><title>The Lighthouse</title><author><name>Jane Miller</name></author>"+
                                "<link type='application/epub+zip' href='/match.epub' rel='http://opds-spec.org/acquisition'/></entry>"+
                                "<entry><title>The Lighthouse</title><author><name>Alex Doe</name></author>"+
                                "<link type='application/epub+zip' href='/other.epub' rel='http://opds-spec.org/acquisition'/></entry></feed>":
                                path.startsWith("/narrow?")||path.equals("/browse")?"<feed/>":path.startsWith("/query")?
                                "<feed><entry><title>River</title><link type='application/epub+zip' href='/file.epub' rel='http://opds-spec.org/acquisition'/></entry></feed>":
                                "<feed><link rel='search' href='/query?q={searchTerms}' type='application/atom+xml'/></feed>";
                        socket.getOutputStream().write(("HTTP/1.0 200 OK\r\nContent-Type: application/atom+xml\r\nContent-Length: "+
                                feed.getBytes(UTF_8).length+"\r\n\r\n"+feed).getBytes(UTF_8));
                    }catch(java.io.IOException closed){if(local.isClosed())return;}
                }
            });
            server.start();
            String base="http://127.0.0.1:"+local.getLocalPort();
            CatalogSearch.Source first=new CatalogSearch.Source("A",base+"/opds",true);
            CatalogSearch.Source second=new CatalogSearch.Source("B",base+"/catalog",false);
            CatalogSearch.Source disabled=new CatalogSearch.Source("C",base+"/disabled",false);
            CatalogSearch.Source browse=new CatalogSearch.Source("D",base+"/browse",false);
            disabled.enabled=false;
            CatalogSearch search=new CatalogSearch();
            java.util.concurrent.CountDownLatch ready=new java.util.concurrent.CountDownLatch(3);
            List<String> found=new ArrayList<>();
            try{
                runOnMainSync(()->{
                    search.start(Arrays.asList(first,second),"old",result->found.add("stale"));
                    search.start(Arrays.asList(first,second,disabled,browse),"River & Sea",result->{
                        if(result.error==R.string.net_browse_only)found.add("browse");
                        if(result.page!=null&&result.page.rows.size()==1)found.add(result.source.name);
                        ready.countDown();
                    });
                });
                check(ready.await(8,java.util.concurrent.TimeUnit.SECONDS),"combined search timeout");
            }finally{runOnMainSync(search::close);}
            Collections.sort(found);
            check(found.equals(Arrays.asList("A","B","browse")),"latest results and independent feeds");
            check(!paths.contains("/disabled")&&Collections.frequency(paths,"/query?q=River%20%26%20Sea")==2,"only enabled feeds");
            URL scope=new URL(base+"/narrow?q={searchTerms}");
            int before=paths.size();
            Opds.Page nearby=second.find(second.connection(),"Miler_lighthouse [OCR].epub",scope);
            check(nearby.rows.size()==1&&nearby.rows.get(0).author.equals("Jane Miller")&&nearby.next==null,
                    "broader scoped query filters by misspelled author and keeps unrelated pages out");
            check(paths.size()==before+2&&paths.contains("/narrow?q=Miler%20lighthouse"),"clean title before retry");
            before=paths.size();
            check(second.find(second.connection(),"unrelated author missing",scope).rows.isEmpty()&&paths.size()==before+3,
                    "two extra requests maximum");
            before=paths.size();
            second.find(second.connection(),"author:Smith",scope);
            check(paths.size()==before+1,"explicit catalog expressions stay intact");
        }
    }

    private static byte[] comicZip(String name,byte[] content) throws Exception {
        java.io.ByteArrayOutputStream data=new java.io.ByteArrayOutputStream();
        try(java.util.zip.ZipOutputStream out=new java.util.zip.ZipOutputStream(data)){
            out.putNextEntry(new java.util.zip.ZipEntry(name));
            out.write(content);
            out.closeEntry();
        }
        return data.toByteArray();
    }

    private static void searchAndComics(Context context) throws Exception {
        URL root=new URL("https://library.example.org/opds");
        CatalogSearch.Source custom=new CatalogSearch.Source("Shelf",root.toString(),false);
        check(!custom.builtin()&&!custom.covers,"manual OPDS has no access to cover queries by default");
        Opds.Page matches=Opds.parse(new URL(Opds.GUTENBERG),("<feed xmlns=\"http://www.w3.org/2005/Atom\"><entry><title>Pride and Prejudice</title>"
                +"<content type=\"text\">Jane Austen</content><link type=\"application/atom+xml;profile=opds-catalog\" rel=\"subsection\" href=\"/ebooks/1342.opds\"/></entry></feed>").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        CoverSearch.addGutenbergCovers(matches);
        check(matches.covers.size()==1&&matches.covers.get(0).cover.toString().equals("https://www.gutenberg.org/cache/epub/1342/pg1342.cover.medium.jpg"),"Gutenberg cover");
        String feed="<feed><link rel='search' type='application/atom+xml' href='/books?q={searchTerms}'/></feed>";
        URL template=Opds.parse(root,feed.getBytes(UTF_8)).search;
        check(Opds.query(template,"A & Б").toString().equals(
                "https://library.example.org/books?q=A%20%26%20%D0%91"),"search uses feed template");
        String chapters="<feed><link rel='next' href='?pageNumber=1'/><entry><title>Глава 2</title>"+
                "<link type='application/atom+xml' rel='related' href='/opds/author/2'/>"+
                "<link type='application/cbz' rel='http://opds-spec.org/acquisition/open-access' href='/b/9/download'/>"+
                "</entry><entry><title>Format unavailable</title><link type='application/atom+xml' rel='related' href='/a'/>"+
                "<link type='text/html' rel='alternate' href='/b/10'/></entry></feed>";
        Opds.Page page=CatalogBooks.books(null,Opds.parse(root,chapters.getBytes(UTF_8)),"Глава",false);
        check(page.rows.size()==1&&page.next!=null,"only downloadable works");
        Opds.Entry chapter=page.rows.get(0);
        check(chapter.books.size()==1&&chapter.books.get(0).format.equals("cbz"),"CBZ with extensionless URL");
        Bitmap bitmap=Bitmap.createBitmap(64,96,Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(Color.rgb(204,114,50));
        java.io.ByteArrayOutputStream data=new java.io.ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.PNG,100,data);bitmap.recycle();
        byte[] comic=comicZip("pages/01.png",data.toByteArray());
        byte[] outer=comicZip("vol/part.CBZ",comic);
        Book imported=BookImport.receive(context,new ByteArrayInputStream(outer),outer.length,chapter,"cbz",Collections.emptyList());
        try{
            check(imported.name.endsWith(".cbz")&&Arrays.equals(comic,Files.readAllBytes(new File(imported.location).toPath())),
                    "keep inner comic, not wrapper");
            for(String type:new String[]{"cbz","zip"}){
                byte[] source=type.equals("zip")?outer:comic;
                check(BookImport.receive(context,new ByteArrayInputStream(source),source.length,chapter,type,
                        Collections.singletonList(imported))==imported,"same SHA for wrapped and plain CBZ");
            }
        }finally{new File(imported.location).delete();}
        byte[] corrupt=outer.clone();
        for(int i=corrupt.length-46;i>=0;i--){
            if(corrupt[i]==80&&corrupt[i+1]==75&&corrupt[i+2]==1&&corrupt[i+3]==2){corrupt[i+16]^=1;break;}
        }
        for(byte[] invalid:new byte[][]{corrupt,comicZip("bad.cbz",new byte[]{1,2,3}),comicZip("bad.cbz",outer),
                comicZip("note.txt",new byte[]{1}),comicZip("1.jpg",new byte[]{1,2})}){
            try{
                BookImport.receive(context,new ByteArrayInputStream(invalid),invalid.length,chapter,"cbz",Collections.emptyList());
                throw new AssertionError("invalid comic accepted");
            }catch(CatalogClient.Problem expected){}
        }
    }

    private static void networkCatalogs(Context context) throws Exception {
        URL root=Opds.url("192.168.1.25",true);
        check(root.toString().equals("http://192.168.1.25:8080/opds"),"Calibre defaults");
        check(Opds.url("https://my.example/books/opds/?library_id=Mine",true).toString()
                .equals("https://my.example/books/opds?library_id=Mine"),"Calibre prefix and library");
        check(Opds.resolve(root,"file:///data/books")==null&&Opds.resolve(root,"https://a:b@host/books")==null,"reject unsafe links");
        String feed="<feed xmlns='http://www.w3.org/2005/Atom'><title>Books</title>"+
            "<link rel='search' href='/opds/search/{searchTerms}?library_id=Books' type='application/atom+xml'/>"+
            "<link rel='next' href='?offset=20'/><entry><title>All</title><link type='application/atom+xml;type=feed' href='/opds/nav'/></entry>"+
            "<entry><title>River</title><author><name>Author</name></author>"+
            "<link type='application/epub+zip' href='/get/epub/1' rel='http://opds-spec.org/acquisition'/>"+
            "<link type='application/pdf' href='/pay' rel='http://opds-spec.org/acquisition/buy'/>"+
            "<link type='image/jpeg' href='/get/thumb/1' rel='http://opds-spec.org/thumbnail'/></entry></feed>";
        Opds.Page page=Opds.parse(root,feed.getBytes(UTF_8));
        check(page.rows.size()==2&&page.rows.get(0).section.toString().equals("http://192.168.1.25:8080/opds/nav"),"Calibre links");
        check(page.next.getFile().equals("/opds?offset=20"),"relative pagination");
        check(Opds.query(page.search,"A & Б").getFile().equals("/opds/search/A%20%26%20%D0%91?library_id=Books"),"search escaping");
        Opds.Entry entry=page.rows.get(1);
        check(entry.author.equals("Author")&&entry.books.size()==1&&entry.books.get(0).format.equals("epub"),"only supported acquisition links");
        check(CatalogBooks.books(null,page,"River",false).rows.size()==1&&page.rows.get(0)==entry,
                "catalog navigation must not count as a book");
        String sample="<feed><entry><title>1. АЛЕКСАНДР ПУШКИН</title><link type='application/atom+xml' href='PUSHKIN/'/></entry>"+
                "<entry><title>Капитанская дочка (224k)</title><link type='application/epub' href='PUSHKIN/kapitan.epub' rel='acquisition'/></entry>"+
                "<entry><title>Repeat</title><link type='application/epub' href='PUSHKIN/kapitan.epub' rel='acquisition'/></entry>"+
                "<entry><title>Empty</title><content type='text'>( 0 )</content><link type='application/atom+xml' href='empty/'/></entry>";
        page=Opds.parse(new URL(Opds.MOSHKOV+"GrepSearch?Search=test"),sample.getBytes(UTF_8));
        check(page.rows.size()==3,"remove zero count section");
        CatalogBooks.books(null,page,"Капитанская дочка",true);
        check(page.rows.size()==1&&page.rows.get(0).author.equals("Александр Пушкин")&&
                page.rows.get(0).title.equals("Капитанская дочка"),"Lib.ru author and deduplication");
        String detail="<feed><entry><title>Emma</title><content type='text'>Jane Austen</content><link type='application/atom+xml' href='/ebooks/158.opds'/></entry>"+
                "<entry><title>Subjects</title><link type='application/atom+xml' href='/subjects.opds'/></entry></feed>";
        page=Opds.parse(new URL(Opds.GUTENBERG),detail.getBytes(UTF_8));
        CatalogBooks.books(null,page,"Emma",false);
        check(page.rows.size()==1&&page.rows.get(0).detail,"keep Gutenberg detail, drop folders");
        check(new CatalogQuery("Austne Emma").rank(page.rows.get(0))<CatalogQuery.UNRELATED,"author in Gutenberg content");
        JSONObject wiki=new JSONObject("{\"query\":{\"pages\":{"+
                "\"1\":{\"title\":\"Онегин\",\"ns\":0,\"pageprops\":{\"disambiguation\":\"\"}},"+
                "\"2\":{\"title\":\"Евгений Онегин (Пушкин)/Глава 1\",\"ns\":0},"+
                "\"3\":{\"title\":\"Евгений Онегин (Пушкин)\",\"ns\":0}}}}");
        page=CatalogBooks.wikiPage(wiki,"Онегин");
        check(page.rows.size()==1&&page.rows.get(0).title.equals("Евгений Онегин")&&
                page.rows.get(0).author.equals("Пушкин")&&page.rows.get(0).books.get(0).format.equals("epub")&&
                Uri.decode(page.rows.get(0).books.get(0).url.getQuery()).endsWith("Евгений Онегин (Пушкин)"),"wiki export");
        page=CatalogBooks.tolstoy(context.getAssets(),"");
        check(page.rows.size()==91,"90 volumes plus index");
        for(Opds.Entry volume:page.rows){
            check(!volume.books.isEmpty(),"no empty volumes");
            for(Opds.Edition ed:volume.books)check(ed.url.toString().startsWith("https://tolstoy.ru/upload/iblock/")&&
                    Arrays.asList("fb2","epub","pdf").contains(ed.format),"valid publisher files");
        }
        check(CatalogBooks.tolstoy(context.getAssets(),"Толстой Война и мир").rows.size()>=4&&
                CatalogBooks.tolstoy(context.getAssets(),"Пушкин").rows.isEmpty(),"local author/title search");
        Opds.Entry work=new Opds.Entry();
        work.title="Мёртвые души [litres]";work.author="Гоголь Николай Васильевич";
        check(new CatalogQuery("Мертвые_души (OCR).fb2").rank(work)==0,"ё, е and edition tags");
        check(new CatalogQuery("души Гогол мерт").rank(work)<CatalogQuery.UNRELATED,"author, prefixes and reordered title");
        check(new CatalogQuery("Гоголь мертвые дуща").rank(work)==CatalogQuery.UNRELATED,"no fuzzy short words");
        check(new CatalogQuery("мертвые пушкин").rank(work)==CatalogQuery.UNRELATED,"unrelated author");
        work.title="Дюна";work.author="Герберт Фрэнк";work.series="Хроники Дюны";work.volume="2";
        check(new CatalogQuery("Хроники том II").rank(work)<CatalogQuery.UNRELATED&&
            new CatalogQuery("Хроники том 1").rank(work)==CatalogQuery.UNRELATED,"series and explicit volume");
        check(new CatalogQuery("Я легенда").alternatives().contains("Я - легенда"),"cover search variant");
        check(new CatalogQuery("Толстой—Каренина").alternatives().contains("каренина"),"reserve one title word after dash");
        check(CatalogBooks.tolstoy(context.getAssets(),"том 1").rows.size()==1,"exclude volumes 10 to 19");
        check(new CatalogQuery("мир").alternatives().isEmpty(),"avoid very short fallback queries");
        check(CatalogBooks.tolstoy(context.getAssets(),"Кареинна Анна толстой").rows.size()==3,
            "Tolstoy transposition and reversed title");
        String lib="<feed><entry><title>Книга (24k)</title><content type='text'>( &nbsp;6 )</content>"+
                "<link rel='http://opds-spec.org/acquisition/open-access' href='a.fb2.zip' type='application/fb2+zip'/></entry>";
        entry=Opds.parse(new URL(Opds.MOSHKOV),lib.getBytes(UTF_8)).rows.get(0);
        check(entry.title.equals("Книга")&&entry.books.get(0).format.equals("fbz"),"Lib.ru markup");
        String author="<feed><entry><title>1. ЧАРЛЬЗ ДИККЕНС</title><link type='application/atom+xml' href='a/'/></entry></feed>";
        check(Opds.parse(new URL(Opds.MOSHKOV),author.getBytes(UTF_8)).rows.get(0).title.equals("Чарльз Диккенс"),"combined author title");
        String json="{\"metadata\":{\"title\":\"List\"},\"links\":[{\"rel\":\"search\",\"href\":\"/find{?query}\"}],"+
            "\"publications\":[{\"metadata\":{\"title\":\"Text\",\"author\":{\"name\":\"Jane\"}},\"links\":[{\"href\":\"book.txt\",\"type\":\"text/plain\","+
            "\"rel\":[\"http://opds-spec.org/acquisition/open-access\"]}]}]}";
        page=Opds.parse(root,json.getBytes(UTF_8));
        check(Opds.query(page.search,"A").getFile().equals("/find?query=A")&&page.rows.get(0).author.equals("Jane"),"OPDS 2");
        String os="<OpenSearchDescription><Url type='application/atom+xml' template='https://example.org/books?q={searchTerms}'/></OpenSearchDescription>";
        check(Opds.query(Opds.openSearch(root,os.getBytes(UTF_8)),"tea").getQuery().equals("q=tea"),"OpenSearch");
        byte[] book=("QA text "+UUID.randomUUID()).getBytes(UTF_8);
        Book copy=BookImport.receive(context,new ByteArrayInputStream(book),book.length,entry,"txt",Collections.emptyList());
        try{
            Book again=BookImport.receive(context,new ByteArrayInputStream(book),-1,entry,"txt",Collections.singletonList(copy));
            check(again==copy&&BookImport.isCatalogCopy(context,copy),"reuse catalog download");
            try{
                BookImport.receive(context,new ByteArrayInputStream(book),book.length+1,entry,"txt",Collections.emptyList());
                throw new AssertionError("truncated download");
            }catch(CatalogClient.Problem expected){}
            try{
                BookImport.receive(context,new ByteArrayInputStream(book),-1,entry,"epub",Collections.emptyList());
                throw new AssertionError("bad EPUB");
            }catch(CatalogClient.Problem expected){}
        }finally{new File(copy.location).delete();}
    }

    private static void check(boolean ok,String message){
        if(!ok)throw new AssertionError(message);
    }
    private static void exportSelection(Context context) throws Exception {
        File local=new File(context.getFilesDir(),"opened-books/"+UUID.randomUUID()+".fb2");
        Book missing=new Book(local.getName(),local.getAbsolutePath());
        check(BookIndex.missingLocalCopy(context,missing),"absent private import must not remain on shelf");
        check(!BookIndex.missingLocalCopy(context,new Book("SD.fb2","/storage/absent-card/SD.fb2")),
            "unmounted external storage is not a confirmed deletion");
        check(!BookIndex.missingLocalCopy(context,new Book("SAF.fb2","content://downloads/saf.fb2")),
            "a revoked URI is not a deletion");
        Book visible=new Book("Visible.fb2","/sdcard/Books/Visible.fb2");
        Book hidden=new Book("Private.pdf","/sdcard/Download/Private.pdf");
        Book archived=new Book("Archive.epub","/sdcard/Books/Archive.epub");
        android.content.SharedPreferences storage=context.getSharedPreferences("qa-delete-modes",0);
        String digest=String.join("",Collections.nCopies(64,"a"));
        JSONObject remote=new JSONObject().put("downloadable",true);
        storage.edit().clear().putString(CloudSync.TYPE,CloudSync.GOOGLE).putBoolean(CloudLibrary.LIST,true)
            .putString(CloudLibrary.INVENTORY,new JSONObject().put(digest,remote).toString())
            .putString(CatalogState.KNOWN,new JSONObject().put(visible.readerId(),digest).toString()).apply();
        List<Book> one=Collections.singletonList(visible);
        check(CloudStorage.syncedDigest(storage,one,new JSONObject()).isEmpty(),"account alone is not a second file");
        storage.edit().putStringSet(CloudLibrary.SYNCED,Collections.singleton(CloudLibrary.stamp(visible))).apply();
        check(digest.equals(CloudStorage.syncedDigest(storage,one,new JSONObject())),"local and Drive show choices");
        remote.put("downloadable",false);
        storage.edit().putString(CloudLibrary.INVENTORY,new JSONObject().put(digest,remote).toString()).apply();
        check(CloudStorage.syncedDigest(storage,one,new JSONObject()).isEmpty(),"list-only requires no deletion submenu");
        storage.edit().clear().apply();
        Map<String,Book> inventory=new LinkedHashMap<>();
        for(Book b:Arrays.asList(visible,hidden,archived))inventory.put(b.identity,b);
        LibraryShelves shelves=new LibraryShelves(context);
        shelves.archive.add(archived.identity);
        shelves.save();
        try{
            LibraryTransfer.ExportScope scope=new LibraryTransfer.ExportScope(context,inventory,null);
            check(scope.selected(null).equals(Collections.singletonList(visible)),"ZIP defaults to shelf only");
            check(scope.outside.contains(hidden.identity)&&scope.archived.contains(archived.identity),"ZIP explains exclusions");
            List<String> all=new ArrayList<>(inventory.keySet());
            check(scope.selected(all).size()==3&&scope.selected(null).size()==1,"explicit all does not change default");
            List<String> explicit=Arrays.asList(hidden.identity,archived.identity);
            check(new LibraryTransfer.ExportScope(context,inventory,explicit).selected(null)
                .equals(Arrays.asList(hidden,archived)),"explicit selection preserved");
            URL url=new URL("https://example.org/book.epub");
            Opds.Edition withImages=new Opds.Edition(url,"epub","EPUB (with images)");
            Opds.Edition without=new Opds.Edition(url,"epub","EPUB (no images)");
            check(withImages.priority()<without.priority()&&without.description()==R.string.net_plain,
                "catalog ranks illustrated EPUB above plain edition");
        }finally{
            shelves.archive.remove(archived.identity);
            shelves.save();
        }
    }

    private static Book fixture(File root,String name,String text) throws Exception{
        File file=new File(root,name+".txt");
        Files.write(file.toPath(),text.getBytes("UTF-8"));
        return new Book(file.getName(),file.getAbsolutePath());
    }
    private static void readingStyles(Context context,Book a,Book b) throws Exception{
        android.content.SharedPreferences prefs=context.getSharedPreferences("test-styles",Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
        ReadingStyles styles=new ReadingStyles(prefs);
        String first=ReadingStyles.key(a,""),second=ReadingStyles.key(b,"");
        check(!first.equals(second)&&!first.equals(ReadingStyles.key(a,"part.fb2"))&&
            !ReadingStyles.key(a,"part.fb2").equals(ReadingStyles.key(a,"other.fb2")),"book and ZIP scopes");
        JSONObject current=new JSONObject().put("font",18).put("face","serif").put("dayTheme","paper")
            .put("nightTheme","night").put("theme","paper").put("volumeKeys","system")
            .put("themeScheduleEnabled",true).put("textColorDay",JSONObject.NULL).put("inline",12);
        styles.save("One",current);
        check(styles.matches("One",current),"saved snapshot");
        styles.enable(first,current);
        current.put("font",23).put("dayTheme","linen").put("theme","linen").put("inline",24)
            .put("textColorDay","#112233").put("volumeKeys","up-next");
        styles.store(first,current);
        JSONObject global=new JSONObject(prefs.getString("options",""));
        check(global.getInt("font")==18&&global.getInt("inline")==12&&global.getString("theme").equals("paper")&&
            global.isNull("textColorDay")&&global.getString("volumeKeys").equals("up-next"),"scope isolation");
        JSONObject changes=new JSONObject(prefs.getString(first,""));
        check(changes.length()==4&&changes.getInt("font")==23&&!changes.has("face")&&
            !changes.has("volumeKeys"),"book stores only differing appearance fields");
        styles.save("Two",current);
        current.put("theme","night").put("themeScheduleEnabled",false);
        styles.apply("One",current);
        check(current.getInt("font")==18&&current.getString("theme").equals("night")&&
            !current.getBoolean("themeScheduleEnabled")&&current.getString("volumeKeys").equals("up-next"),
            "profiles preserve mode, clock and controls");
        styles.store(first,current);
        check(styles.local(first)&&new JSONObject(prefs.getString(first,"")).length()==0,
            "returning all fields to shared values keeps the scope but clears overrides");
        styles.apply("Two",current);
        check(current.getInt("font")==23&&current.getString("theme").equals("night"),"apply saved style");
        styles.remove("Two");
        check(styles.names().size()==1&&current.getInt("font")==23,"deleting a snapshot leaves the book alone");
        styles.store(first,current);
        check(styles.local(first)&&!styles.local(second),"only one book customized");
        styles.forgetAsset("face","serif","sans");
        styles.disable(first,current);
        check(!styles.local(first)&&current.getInt("font")==18&&current.getString("theme").equals("night")&&
            current.getString("face").equals("sans"),"restore global without missing media");
        current.put("face","mono");
        styles.apply("One",current);
        check(current.getString("face").equals("sans"),"removed media cleared from saved styles");
        prefs.edit().clear().commit();
    }
    private static void quickAccess(Context context,Book book){
        for(int progress:new int[]{-1,0,1,99,100}){
            int matches=0;
            for(LibraryActivity.StatusFilter filter:LibraryActivity.StatusFilter.values()){
                boolean accepted=filter.accepts(progress);
                if(filter==LibraryActivity.StatusFilter.ALL)check(accepted,"all statuses");
                else if(accepted)matches++;
            }
            check(matches==1,"overlap or gap for "+progress);
        }
        check(LibraryActivity.StatusFilter.READING.accepts(0)&&
            LibraryActivity.StatusFilter.NEW.accepts(-1)&&
            LibraryActivity.StatusFilter.FINISHED.accepts(100),"reading boundaries");
        android.content.Intent open=ContinueWidget.openIntent(context);
        check(ContinueWidget.requested(open)&&open.getExtras()==null,"widget intent contains no title or file");
        check(ContinueWidget.title(context,book,true).equals(context.getString(R.string.widget_continue))&&
            ContinueWidget.title(context,book,false).equals(book.displayTitle()),"widget title privacy");
        for(LauncherIcon icon:LauncherIcon.values()){
            check(!open.getComponent().equals(icon.component(context)),"widget independent of launcher alias");
        }
        check(open.getComponent().getClassName().equals(LibraryHomeActivity.class.getName()),"shared library entry");
    }
    private static void verifiedRemoval(Context app)throws Exception{
        File file=File.createTempFile("verified-", ".fb2", app.getFilesDir());
        android.content.SharedPreferences prefs=app.getSharedPreferences("test-verified-removal",0);
        try{
            byte[] original="test book one".getBytes(UTF_8);
            Files.write(file.toPath(),original);
            Book book=new Book(file.getName(),file.getAbsolutePath(),"","",file.lastModified(),file.length());
            String digest=BookContent.hash(app,book,"");
            String stamp=BookContent.fileStamp(book.location);
            check(stamp!=null&&stamp.equals(BookContent.fileStamp(book.location)),"stable file attributes");
            // The test device may exclude FB2. Exercise both cases without changing its library.
            prefs.edit().clear().commit();
            Context isolated=new android.content.ContextWrapper(app){
                @Override public android.content.SharedPreferences getSharedPreferences(String name,int mode){
                    return prefs;
                }
            };
            CatalogState catalog=new CatalogState(isolated,prefs,"test",new org.json.JSONArray(),Collections.emptyMap());
            java.lang.reflect.Method erase=CatalogState.class.getDeclaredMethod("eraseVerified",Book.class,String.class);
            erase.setAccessible(true);
            new CatalogRules("fb2","").save(isolated);
            erase.invoke(catalog,book,digest);
            check(file.exists(),"preserve original when its format is excluded");
            new CatalogRules("","").save(isolated);
            Files.write(file.toPath(),"test book two".getBytes(UTF_8));
            erase.invoke(catalog,book,digest);
            check(file.exists(),"preserve replacement with same size");
            Files.write(file.toPath(),original);
            erase.invoke(catalog,book,digest);
            check(!file.exists()&&BookContent.fileStamp(book.location)==null,"verified original removed");
        }finally{
            Files.deleteIfExists(file.toPath());
            prefs.edit().clear().commit();
        }
    }

    private static void downloadAliases(){
        Book opened=new Book("Story.fb2","content://com.android.providers.downloads.documents/document/msf%3A123").withOpenedAt(99);
        Book scanned=new Book("Story.fb2","/sdcard/Download/Story.fb2","Story","Author",45,10,"same","",0);
        Book other=new Book("Story.fb2","/sdcard/Documents/Story.fb2","Story","Author",45,10,"same","",0);
        List<Book> catalog=Arrays.asList(scanned,other);
        Map<String,String> paths=Collections.singletonMap(opened.identity,scanned.identity);
        Map<String,Book> merged=BookIndex.combined(catalog,Arrays.asList(opened,scanned),paths);
        check(merged.size()==2&&merged.containsKey(other.identity),"distinct files with identical bytes survive");
        Book first=merged.values().iterator().next();
        check(first.readerId().equals(opened.readerId())&&first.openedAt==99,"keep picker identity and reading state");
        check(first.fingerprint.equals("same")&&first.author.equals("Author"),"attach metadata from scan");
        merged=BookIndex.combined(catalog,Arrays.asList(scanned,opened),paths);
        check(merged.size()==2&&merged.containsKey(scanned.identity),"prefer path when opened most recently");
        merged=BookIndex.combined(catalog,Collections.singletonList(opened),Collections.emptyMap());
        check(merged.size()==3,"never infer alias from name, size or content");
        check(BookIndex.combined(Collections.emptyList(),Collections.singletonList(opened),paths)
            .containsKey(opened.identity),"standalone picker file remains available");
    }

    private static void catalogHashes(Context context) throws Exception{
        List<CardCatalog.Entry> album=CardCatalog.entries(context);
        check(album.size()==102,"twelve downloadable albums");
        for(CardCatalog.Album set:CardCatalog.Album.values()){
            int count=0;
            for(CardCatalog.Entry item:album)if(item.album==set)count++;
            int expected;
            switch(set){
                case COZY: case NATURE: expected=12; break;
                case NIGHT: case MINIMAL: expected=10; break;
                case SUNSETS: case ROMANCE: case SEA: case MELANCHOLY: case ANIMALS: expected=8; break;
                case BOTANICAL: case CITY: case FANTASY: expected=6; break;
                default: throw new AssertionError("Missing album count for "+set.id);
            }
            check(count==expected,"background count for "+set.id);
        }
        for(CardCatalog.Entry item:album){
            check(item.source.hash.matches("[a-f0-9]{64}"),"pinned background digest");
            check(item.source.width==1080&&item.source.height==1350,"full-size background");
            check(item.primary.startsWith("https://tapex-reader.ru/quote-backgrounds/"+item.album.id+"/"),"album URL");
            check(item.mirror.startsWith("https://i.postimg.cc/"),"background mirror");
        }
        CardCatalog.Source background=album.get(0).source;
        for(int size:new int[]{background.length-1,background.length,background.length+1}){
            try{
                background.verified(new java.io.ByteArrayInputStream(new byte[size]));
                throw new AssertionError("invalid background accepted");
            }catch(java.io.IOException expected){}
        }
        String id="catalog-lora";
        File file=File.createTempFile("invalid-font-",null,context.getCacheDir());
        try{
            try(java.io.RandomAccessFile out=new java.io.RandomAccessFile(file,"rw")){
                out.setLength(ReadingFonts.entry(context,id).getLong("bytes"));
            }
            try{
                ReadingFonts.validate(context,id,file);
                throw new AssertionError("same-length invalid font accepted");
            }catch(java.io.IOException expected){}
        }finally{file.delete();}
    }

    private static void sampleNotices() throws Exception{
        String notice="Конец ознакомительного фрагмента.";
        String message=notice+"\nПрочитайте книгу, купив полную легальную версию (https://www.litres.ru/book/test/)."
            +"\nБезопасно оплатить книгу можно удобным способом.";
        String promo="<section id=\"litres_trial_promo\"><p>"+message+"</p></section>";
        byte[] prefix=new byte[526757];
        Arrays.fill(prefix,(byte)'a');
        java.io.ByteArrayOutputStream data=new java.io.ByteArrayOutputStream();
        data.write(prefix);
        data.write((promo+"</body><binary>").getBytes("UTF-8"));
        check(BookSample.inspect(new java.io.ByteArrayInputStream(data.toByteArray()),"fb2"),"FB2 promo beyond 512 KiB");
        data.reset();
        data.write(prefix,0,36860);
        data.write((promo+"</body>").getBytes("UTF-8"));
        check(BookSample.inspect(new java.io.ByteArrayInputStream(data.toByteArray()),"epub"),"split EPUB marker");
        byte[] plain=(message+"\r\n\r\nnotes\r\n\r\nПримечания\r\n1. Сноска").getBytes("windows-1251");
        check(BookSample.inspect(new java.io.ByteArrayInputStream(plain),"txt"),"legacy TXT with endnotes");
        String rider="Бесплатный фрагмент закончился. Купите книгу, чтобы продолжить чтение.";
        String lean="This content is not available in the sample book. The book can be purchased on Leanpub at "
            +"<a href=\"https://leanpub.com/test\">ссылка</a>";
        check(sample("Глава первая\n\n"+rider,"txt"),"closing paragraph");
        check(sample(lean+lean,"epub"),"repeated chapter replacements");
        for(String negative:new String[]{
                "Демо. Купить полную версию. Литрес.", "Демон, красавица и дракон",
                "Эта книга продается на leanpub.com", "Полная версия: https://example.com/",
                "Купить книгу, бесплатные главы, новинки", "Ознакомительный фрагмент из архива. Глава вторая.",
                "Автор цитирует «"+notice+"» и продолжает рассказ.",notice,"— "+notice+" Купить полную версию?",
                "Цитата:\n"+message+"\nГлава 2. Продолжение", "Пример:\n"+rider+"\nДалее автор поясняет.",
                "Он прочитал: «"+rider+"»", "<binary>"+promo, promo+"<p>А теперь продолжим</p></body>",
                "<section id=\"litres_trial_promo\">Пример</section></body>",lean}){
            check(!sample(negative,"fb2")&&!sample(negative,"txt")&&!sample(negative,"epub"),"false sample: "+negative);
        }
        check(!BookSample.pdfNotice("Сравним фразы: "+notice+" Приобрести полную версию книги можно здесь.",0),"PDF quote");
        String link="Полная версия: https://alpinabook.ru/catalog/book-test/";
        check(BookSample.pdfNotice(link,0)&&!BookSample.pdfNotice(link,1)&&
            !BookSample.pdfNotice(link+" Далее приведён текст статьи.",0),"PDF link only at end");
    }

    private static boolean sample(String text,String format) throws Exception{
        return BookSample.inspect(new java.io.ByteArrayInputStream(text.getBytes("UTF-8")),format);
    }

    private static void cardGroups(Context context) throws Exception{
        android.content.SharedPreferences prefs=context.getSharedPreferences("illustrated-cards",0);
        Map<String,?> before=prefs.getAll();
        ArrayList<File> files=new ArrayList<>();
        try{
            prefs.edit().clear().putString("design","window").commit();
            Bitmap sample=Bitmap.createBitmap(32,40,Bitmap.Config.ARGB_8888);
            java.io.ByteArrayOutputStream data=new java.io.ByteArrayOutputStream();
            sample.compress(Bitmap.CompressFormat.JPEG,90,data);
            sample.recycle();
            for(int i=0;i<2;i++)files.add(CardPhoto.save(context,data.toByteArray()));
            QuoteCard card=new QuoteCard(context,"A test quote","Source");
            check(card.designId().equals("window"),"legacy background");
            CardDesign photo=card.preferred(CardDesign.PHOTOS);
            check(photo!=null&&card.designId().equals("window"),"browsing another album preserves selection");
            card.select(photo);
            check(card.group()==CardDesign.PHOTOS,"pick photos");
            card.select(card.preferred(CardDesign.BUILTIN));
            check(card.designId().equals("window"),"restore previous built-in");
            card.changeDesign(1);
            check(card.designId().equals("fox"),"wrap forward within built-ins");
            card.changeDesign(-1);
            check(card.designId().equals("window"),"wrap backward within built-ins");
            card.refreshPhotos(files.get(1).getName());
            card.select(card.preferred(CardDesign.BUILTIN));
            QuoteCard reopened=new QuoteCard(context,"Another quote","Source");
            check(reopened.designId().equals("window"),"reopen last group and background");
            reopened.select(reopened.preferred(CardDesign.PHOTOS));
            check(reopened.designId().equals(files.get(1).getName()),"remember individual photo");
            check(files.get(1).delete(),"remove active photo");
            reopened.reloadDesigns();
            check(reopened.group()==CardDesign.PHOTOS,"stay in group after removal");
        }finally{
            for(File file:files)file.delete();
            android.content.SharedPreferences.Editor restore=prefs.edit().clear();
            for(Map.Entry<String,?> entry:before.entrySet())restore.putString(entry.getKey(),(String)entry.getValue());
            restore.commit();
        }
    }

    private static void cardSignature(Context context){
        check("tapex".equals(context.getString(R.string.year_brand)),"lowercase card signature");
        QuoteCard quote=new QuoteCard(context,"A test quote","Source");
        YearCard year=new YearCard(context);
        year.render(2026,"42 h","77",12,false);
        int w=IllustratedCard.W,h=IllustratedCard.H;
        Bitmap photo=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        try{
            for(int background:new int[]{0xff1a273d,0xffeee6da,0xff808080}){
                int[] band=signatureBand(quote,photo,background);
                check(Arrays.equals(band,signatureBand(year,photo,background)),"identical quote and year signatures");
            }
        }finally{photo.recycle();}
    }

    private static int[] signatureBand(IllustratedCard card,Bitmap photo,int background){
        int w=photo.getWidth(),h=photo.getHeight();
        photo.eraseColor(background);
        card.drawPhotoPreview(photo);
        int[] footer=new int[w*110];
        photo.getPixels(footer,0,w,0,h-110,w,110);
        for(int pixel:footer)check(pixel==background,"no footer over the artwork");

        // On a flat photo the first non-uniform row starts the wordmark.
        // Its position follows the quote length or the year heading.
        int paper=photo.getPixel(0,0);
        int[] row=new int[w];
        int top=0;
        outer: for(;top<h/2;top++){
            photo.getPixels(row,0,w,0,top,w,1);
            for(int pixel:row)if(pixel!=paper)break outer;
        }
        check(top<h/2,"signature above the text");
        int[] band=new int[w*44];
        photo.getPixels(band,0,w,0,top,w,44);
        int readable=0,left=w,right=0,peakDelta=0;
        boolean lightInk=Color.luminance(paper)<.4f;
        for(int i=0;i<band.length;i++){
            int pixel=band[i],x=i%w;
            if(pixel==paper)continue;
            check(Math.abs(x-w/2)<150,"no backing beyond the wordmark");
            peakDelta=Math.max(peakDelta,Math.abs(Color.red(pixel)-Color.red(paper)));
            float ratio=(Color.luminance(pixel)+.05f)/(Color.luminance(paper)+.05f);
            if(lightInk?ratio>=4.5f:ratio<=1/4.5f){
                readable++;left=Math.min(left,x);right=Math.max(right,x);
            }
        }
        check(readable>900&&Math.abs(left+right-w)<=10,"contrasting wordmark at top center");
        int fullDelta=Math.abs(Color.red(lightInk?Color.WHITE:0xff152337)-Color.red(paper));
        check(Math.abs(peakDelta-fullDelta*.68f)<=2,"signature at 68 percent opacity");
        return band;
    }

    private static void textActions(Context context) throws Exception{
        android.content.SharedPreferences prefs=context.getSharedPreferences("test-selection-toolbar",0);
        prefs.edit().clear().commit();
        Surface host=new Surface(){
            {attachBaseContext(context);}
            @Override public android.content.SharedPreferences getSharedPreferences(String name,int mode){
                return name.equals("selection-toolbar")?prefs:super.getSharedPreferences(name,mode);
            }
        };
        TextActions actions=new TextActions(host);
        check(actions.pinned.size()==3&&actions.pinned.get(0).id.equals(TextActions.COPY)&&
            actions.pinned.get(1).id.equals(TextActions.BOOKMARK)&&actions.pinned.get(2).id.equals(TextActions.TRANSLATE),
            "compact selection defaults");
        check(actions.overflowItems().get(0).id.equals(TextActions.NOTE)
            &&actions.overflowItems().get(1).id.equals(TextActions.WEB),"note and web search lead More");
        actions.move(actions.overflowItems().get(1),TextActions.Place.PANEL,0,()->{});
        actions=new TextActions(host);
        check(actions.pinned.size()==4&&actions.pinned.get(0).id.equals(TextActions.WEB),"manual layout survives");
        actions.move(actions.overflowItems().get(0),TextActions.Place.HIDDEN,0,()->{});
        actions=new TextActions(host);
        check(actions.hiddenItems().get(0).id.equals(TextActions.NOTE),"hidden note stays hidden");
        Vocabulary words=new Vocabulary(prefs);
        prefs.edit().clear().commit();
        Vocabulary.Word first=words.draft("тропа","ru","Лесная тропа","Рассказ");
        check(words.all().isEmpty(),"opening and closing a lookup never saves");
        check(words.saveCard(first,"тропа","путь",null)==0,"explicit draft save");
        Vocabulary.Word second=words.draft("тропа","ru","Новая тропа","Рассказ");
        check(second.meaning.equals("путь")&&second.examples.length()==2
            &&words.all().get(0).examples.length()==1,"preview leaves existing examples alone");
        check(words.saveCard(second,"тропа","путь",null)==0&&words.all().get(0).examples.length()==2,
            "save appends the previewed example");
        check(words.saveCard(first,"тропа","",null)!=0,"stale draft cannot replace a saved word");
        words.delete(words.all().get(0));
        check(words.saveCard(second,"тропа","",null)!=0,"stale draft cannot restore deleted word");
        check(words.save("Ключ","ru","Ключ от двери.","Книга 1")==R.string.dictionary_saved,"word saved");
        check(words.save("ключ","ru","Ключ от двери.","Книга 1")==R.string.dictionary_exists,"same example");
        check(words.save("ключ","ru","Лесной ключ.","Книга 2")==R.string.dictionary_example,"second context");
        check(words.save("ключ","uk","Інший ключ.","Книга 3")==R.string.dictionary_saved,"language distinction");
        check(words.all().size()==2,"one card per language");
        Vocabulary.Word key=words.all().stream().filter(w->w.examples.length()==2).findFirst().get();
        words.saveCard(key,key.text,"Моё пояснение",null);
        check(new Vocabulary(prefs).all().stream().anyMatch(w->w.meaning.equals("Моё пояснение")),"meaning persists");
        String extract="= Русский =\n==== Значение ====\nпредмет для замка ◆ Лишний пример\n"+
            "подсказка [1]\n==== Синонимы ====\nлишнее\n==== Значение ====\nисточник\n= Английский =\n==== Значение ====\nother";
        check(WordDefinitions.definitions(extract).equals("предмет для замка\n\nисточник\n\nподсказка"),"Russian senses");
        check(WordDefinitions.lemma("= Русский =\nформа прошедшего времени глагола идти").equals("идти"),"explicit lemma");
        check(WordDefinitions.term(" Ёлка ").equals("ёлка")&&WordDefinitions.term("ключ от двери").isEmpty()
            &&WordDefinitions.term("ключ|дверь").isEmpty()&&WordDefinitions.term("keyboard").isEmpty(),"single Russian term");
        check(WordDefinitions.variants("диковину").contains("диковина"),"accusative candidate");
        check(WordDefinitions.translationPair("книга","es","en","fr").equals("ru|en")
            &&WordDefinitions.translationPair("Haus","de","fr","en").equals("de|fr")
            &&WordDefinitions.translationPair("word","en","en","de").equals("en|de")
            &&WordDefinitions.translationPair("livre","fr","fr","en").equals("fr|en"),"translation follows language preference");
        check(WordDefinitions.translationPair("sea breeze","ru","ru","en").equals("en|ru")
            &&WordDefinitions.translationPair("морской бриз","en","ru","en").equals("ru|en")
            &&WordDefinitions.translationPair("Leuchtturm","de","ru","en").equals("de|ru"),"translate the edited heading");
        WordDefinitions result=new WordDefinitions("ключ","предмет для замка",false);
        String merged=Vocabulary.withResult("Моя запись",result.definition);
        check(merged.equals("Моя запись\nпредмет для замка")&&Vocabulary.withResult(merged,result.definition).equals(merged),
            "lookup preserves notes and ignores repeat taps");
        check(Vocabulary.withResult(""," key ").equals("key")&&Vocabulary.withResult(merged,"  ").equals(merged),
            "fill empty editor and ignore blank translations");
        check(words.saveCard(key,key.text,merged,result)==0,"save merged text and source");
        check(new Vocabulary(prefs).all().stream().anyMatch(w->w.meaning.equals(merged)&&
            w.definition.equals(result.definition)&&w.examples.length()==2&&w.search().contains("замка")),"keep note and examples");
        JSONObject legacy=new JSONObject(prefs.getString(key.key,null));
        legacy.remove("unified");
        legacy.put("meaning","Моя запись");
        prefs.edit().putString(key.key,legacy.toString()).commit();
        check(words.all().stream().anyMatch(w->w.meaning.equals(merged)),"show legacy definition and note together");
        words.saveCard(key,key.text,"",result);
        check(words.all().stream().anyMatch(w->w.key.equals(key.key)&&w.meaning.isEmpty()&&!w.search().contains("замка")),
            "cleared definitions stay cleared on reopen");
        check(words.saveCard(key,"   ",merged,null)==R.string.dictionary_short,"reject blank heading");
        check(words.saveCard(key,"  Морской   ключ  ",merged,null)==0,"rename phrase");
        Vocabulary.Word renamed=words.all().stream().filter(w->w.text.equals("Морской ключ")).findFirst().get();
        check(renamed.examples.length()==2&&renamed.meaning.equals(merged)&&renamed.definition.isEmpty()
            &&renamed.data.getString("id").equals(key.data.getString("id"))&&!prefs.contains(key.key),
            "rename preserves identity, examples and text without stale lookup");
        check(words.saveCard(key,key.text,merged,result)!=0,"late response must not restore a renamed word");
        words.save("море","ru","Открытое море.","Книга 1");
        check(words.saveCard(renamed,"МОРЕ","",null)==R.string.dictionary_conflict&&words.all().size()==3,
            "rename cannot overwrite another word");
        words.delete(words.all().stream().filter(w->w.text.equals("море")).findFirst().get());
        words.delete(renamed);
        check(words.saveCard(renamed,renamed.text,merged,result)!=0,"late response must not restore a deleted word");
        words.save("ключ","ru","Новый ключ.","Книга 4");
        check(words.saveCard(key,key.text,merged,result)!=0,"late response must not replace a new card");
        words.delete(words.all().stream().filter(w->w.key.equals(key.key)).findFirst().get());
        check(words.all().size()==1,"delete just one card");
        prefs.edit().clear().commit();
    }

    private static void dictionaryTransfer(Context context,Book book) throws Exception{
        android.content.SharedPreferences prefs=Vocabulary.storage(context);
        Map<String,?> original=prefs.getAll();
        Vocabulary words=new Vocabulary(prefs);
        int section=LibraryTransfer.VOCABULARY;
        JSONObject snapshot=new JSONObject().put("records",new JSONObject()).put("sources",new JSONObject())
            .put("defaults",new JSONObject()).put("catalog",new JSONObject());
        List<Book> books=Collections.singletonList(book);
        List<File> files=new ArrayList<>();
        try{
            prefs.edit().clear().commit();
            words.save("Ключ","ru-RU","Ключ от дома.","Книга 1");
            Vocabulary.Word first=words.all().get(0);
            WordDefinitions source=new WordDefinitions("ключ","предмет для замка",false);
            first.data.put("translationLemma","ключ");
            words.saveCard(first,first.text,"key\nпредмет для замка",source);
            words.save("ключ","uk","Знайшов ключ.","Книга 2");
            File only=LibraryTransfer.export(context,books,"",section,new JSONObject());
            files.add(only);
            File mixed=LibraryTransfer.export(context,books,"",section|LibraryTransfer.FILES,snapshot);
            files.add(mixed);
            File old=LibraryTransfer.export(context,books,"",LibraryTransfer.METADATA,snapshot);
            files.add(old);
            int allData=LibraryTransfer.ALL & ~LibraryTransfer.FILES;
            File data=LibraryTransfer.export(context,books,"",allData,snapshot);
            files.add(data);
            try(java.util.zip.ZipFile zip=new java.util.zip.ZipFile(only)){
                check(zip.size()==2&&zip.getEntry("vocabulary.json")!=null,"dictionary ZIP has no book or profile");
            }
            prefs.edit().clear().commit();
            try(LibraryTransfer.Preview preview=LibraryTransfer.inspect(context,Uri.fromFile(old),Collections.emptyMap())){
                check(preview.words==null,"legacy library ZIP without vocabulary");
            }
            try(LibraryTransfer.Preview preview=LibraryTransfer.inspect(context,Uri.fromFile(mixed),Collections.emptyMap())){
                check(preview.words.added==2&&preview.items.size()==1,"mixed archive preview");
                preview.prepare(context,section);
                check(preview.added==0&&words.all().isEmpty(),"preview and vocabulary-only selection skip books");
            }
            try(LibraryTransfer.Preview preview=LibraryTransfer.inspect(context,Uri.fromFile(data),Collections.emptyMap())){
                check(preview.words.count==2&&preview.sections==allData,"vocabulary with manual data backup");
                preview.prepare(context,section);
                preview.commit(context,section,true);
            }
            Vocabulary.Word restored=words.all().stream().filter(w->w.key.equals(first.key)).findFirst().get();
            check(words.all().size()==2&&restored.data.getString("id").equals(first.data.getString("id"))&&
                restored.definition.equals(source.definition)&&restored.data.getString("lemma").equals("ключ")&&
                restored.data.getString("translationLemma").equals("ключ")&&
                restored.meaning.equals("key\nпредмет для замка")&&restored.example(0).equals("Ключ от дома.")&&
                restored.book(0).equals("Книга 1"),"restore language, content, ID and attribution");
            words.saveCard(restored,"Ключ от дома","Мой текст",null);
            words.save("Ключ от дома","ru","Где ключ?","Книга 3");
            for(int i=0;i<2;i++){
                try(LibraryTransfer.Preview preview=LibraryTransfer.inspect(context,Uri.fromFile(only),Collections.emptyMap())){
                    check(preview.items.isEmpty()&&preview.words.added==0&&preview.words.updated==1-i,"idempotent import");
                    if(i==0)check(preview.words.conflicts.size()==1,"preview two edits");
                    preview.commit(context,section,true);
                }
            }
            check(words.all().size()==2&&words.all().stream().anyMatch(w->w.text.equals("Ключ от дома")&&
                w.meaning.equals("Мой текст\nkey\nпредмет для замка")&&w.examples.length()==2),"keep renamed card without duplicates");
            prefs.edit().clear().commit();
            words.save("ключ","ru","Дверь.","Книга 4");
            try(LibraryTransfer.Preview preview=LibraryTransfer.inspect(context,Uri.fromFile(only),Collections.emptyMap())){
                check(preview.words.added==1&&preview.words.updated==1,"independent entries match by word and language");
                preview.commit(context,section,true);
            }
            check(words.all().size()==2&&words.all().stream().anyMatch(w->w.examples.length()==2),"new example merged");
            try(LibraryTransfer.Preview preview=LibraryTransfer.inspect(context,Uri.fromFile(only),Collections.emptyMap())){
                words.save("Новое","ru","Другой текст","Книга 5");
                try{preview.commit(context,section,true);throw new AssertionError("stale preview accepted");}
                catch(org.json.JSONException expected){}
            }
            File broken=File.createTempFile("bad-vocabulary",".zip",context.getCacheDir());
            files.add(broken);
            try(java.util.zip.ZipFile zip=new java.util.zip.ZipFile(only);
                java.util.zip.ZipOutputStream out=new java.util.zip.ZipOutputStream(new java.io.FileOutputStream(broken))){
                for(String path:Arrays.asList("manifest.json","vocabulary.json")){
                    out.putNextEntry(new java.util.zip.ZipEntry(path));
                    try(java.io.InputStream in=zip.getInputStream(zip.getEntry(path))){
                        int b=in.read();
                        out.write(path.equals("vocabulary.json")?' ':b);
                        byte[] bytes=new byte[4096];
                        for(int n;(n=in.read(bytes))!=-1;)out.write(bytes,0,n);
                    }
                    out.closeEntry();
                }
            }
            try(LibraryTransfer.Preview bad=LibraryTransfer.inspect(context,Uri.fromFile(broken),Collections.emptyMap())){
                throw new AssertionError("invalid vocabulary digest accepted");
            }catch(java.io.IOException expected){}
            check(words.all().size()==3,"invalid ZIP left vocabulary alone");
        }finally{
            for(File file:files)file.delete();
            android.content.SharedPreferences.Editor restore=prefs.edit().clear();
            for(Map.Entry<String,?> row:original.entrySet())restore.putString(row.getKey(),(String)row.getValue());
            restore.commit();
        }
    }

    private static void test(Context context) throws Exception{
        check(ReadAloudService.remainingBreak(false,false,0)==0,"no gap within a paragraph");
        check(ReadAloudService.remainingBreak(false,true,70)==110,"subtract preparation time");
        check(ReadAloudService.remainingBreak(true,true,80)==540,"chapter gap overrides paragraph");
        check(ReadAloudService.remainingBreak(true,false,700)==0,"late clip starts immediately");
        for(boolean online:new boolean[]{true,false})for(boolean missing:new boolean[]{true,false}){
            android.speech.tts.Voice v=new android.speech.tts.Voice("qa",Locale.US,300,200,online,
                missing?Collections.singleton(android.speech.tts.TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED):Collections.emptySet());
            check(SpeechVoices.installed(v)==(!online&&!missing),"filter remote and missing voices");
        }
        File root=Files.createTempDirectory(context.getCacheDir().toPath(),"shelves").toFile();
        String group=root.getName(),key="group:"+group;
        Book a=fixture(root,"a",group+"a"),b=fixture(root,"b",group+"b");
        Book x=fixture(root,"x",group+"a"),y=fixture(root,"y",group+"b");
        exportSelection(context);
        dictionaryTransfer(context,a);
        readingStyles(context,a,b);
        quickAccess(context,a);
        String queue=LibraryShelves.QUEUE,favorites=LibraryShelves.FAVORITES;
        List<String> ids=Arrays.asList(a.identity,b.identity);
        LibraryShelves shelves=new LibraryShelves(context);
        shelves.addTo(group,ids);
        shelves.toggle(queue,ids,false);
        shelves.toggle(queue,ids,false);
        shelves.toggle(favorites,Collections.singleton(a.identity),false);
        shelves.reorder(key,ids);
        shelves.reorder(queue,Arrays.asList(b.identity,a.identity));
        shelves=new LibraryShelves(context);
        check(shelves.order(queue).get(b.identity)<shelves.order(queue).get(a.identity),"queue order");
        check(shelves.order(key).get(a.identity)<shelves.order(key).get(b.identity),"group order");
        String digest=BookContent.hash(context,a,"");
        check(LibraryActivity.distinctBooks(Arrays.asList(a,x))==2,"unknown content remains separate");
        check(LibraryActivity.distinctBooks(Arrays.asList(a.withFingerprint(digest),
            x.withFingerprint(BookContent.hash(context,x,"")),b.withFingerprint(BookContent.hash(context,b,""))))==2,
            "three files with two distinct book hashes");
        int section=LibraryTransfer.METADATA;
        File zip=LibraryTransfer.export(context,Arrays.asList(a,b),"",section,
            new JSONObject().put("records",new JSONObject()));
        shelves.forget(ids);
        Map<String,Book> inventory=new HashMap<>();
        inventory.put(x.identity,x);inventory.put(y.identity,y);
        try(LibraryTransfer.Preview preview=LibraryTransfer.inspect(context,Uri.fromFile(zip),inventory)){
            preview.prepare(context,section);
            preview.commit(context,section,true);
        }
        shelves=new LibraryShelves(context);
        check(shelves.order(queue).get(y.identity)<shelves.order(queue).get(x.identity),"imported queue order");
        check(shelves.order(key).get(x.identity)<shelves.order(key).get(y.identity),"imported group order");
        check(shelves.order(favorites).containsKey(x.identity)&&!shelves.order(favorites).containsKey(y.identity),"favorites");
        fixture(root,"a",group+"c");
        check(BookShortcuts.resolve(context,digest,a,Collections.singletonList(y),false)==null,"wrong edition");
        check(BookShortcuts.resolve(context,digest,a,Arrays.asList(y,x),false)==x,"moved file");
        shelves.relink(x.identity,a.identity);
        check(shelves.order(favorites).containsKey(a.identity)&&!shelves.order(favorites).containsKey(x.identity),"relink");
        shelves.forget(Arrays.asList(a.identity,b.identity,x.identity,y.identity));
        zip.delete();
        for(File file:root.listFiles())file.delete();
        root.delete();
    }
}
