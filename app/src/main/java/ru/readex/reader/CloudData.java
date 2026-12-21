package ru.readex.reader;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Portable records. No file paths, translator credentials or account settings. */
final class CloudData {
    static final String WORDS="words", SHELVES="shelves", STATS="stats";
    static final String[] OPTIONS={CloudLibrary.CATALOG,STATS,WORDS,SHELVES};
    private final Context app;
    private final SharedPreferences p;
    private final CloudLibrary library;
    private final Set<String> enabled=new LinkedHashSet<>();
    private Map<String,?> words,shelves;
    private JSONObject portableWords;
    private JSONObject applied=new JSONObject();
    private final Map<String,List<Book>> readingBooks=new LinkedHashMap<>();
    String input="{}";

    // Only automatic exchanges in this process may reuse a recent catalog.
    // Reopening Tapex, manual sync, import and selection changes force refresh.
    private static volatile long lastCatalog;
    private static final java.util.concurrent.atomic.AtomicLong changes=new java.util.concurrent.atomic.AtomicLong();
    private final long revision;
    private boolean waitingForFiles;
    static synchronized void invalidateCatalog(){
        changes.incrementAndGet();
        lastCatalog=0;
    }
    CloudData(Context app){this(app,false);}
    CloudData(Context app,boolean automatic){
        this.app=app;
        p=CloudSync.prefs(app);
        library=new CloudLibrary(app);
        revision=changes.get();
        for(String kind:OPTIONS)if(p.getBoolean(kind,false))enabled.add(kind);
        if(CloudLibrary.listed(p))enabled.add(CloudLibrary.CATALOG);
        long last=lastCatalog;
        if(automatic&&last!=0&&android.os.SystemClock.elapsedRealtime()-last<300000L)
            enabled.remove(CloudLibrary.CATALOG);
    }

    private JSONObject vocabulary()throws Exception{
        words=Vocabulary.storage(app).getAll();
        JSONArray cards=new JSONArray(new String(VocabularyTransfer.encode(words),StandardCharsets.UTF_8));
        JSONObject local=new JSONObject();
        for(int i=0;i<cards.length();i++){
            JSONObject card=cards.getJSONObject(i);
            local.put(VocabularyTransfer.read(card).key,card);
        }
        return local;
    }

    private JSONObject memberships()throws Exception{
        shelves=app.getSharedPreferences("library-shelves",0).getAll();
        LibraryShelves source=new LibraryShelves(app);
        JSONObject local=new JSONObject();
        Map<String,List<String>> membership=new HashMap<>();
        source.groups.forEach((name,ids)->{
            for(String id:ids)membership.computeIfAbsent(id,k->new ArrayList<>()).add("group:"+name);
        });
        for(Map.Entry<String,List<Book>> entry:readingBooks.entrySet()){
            String digest=entry.getKey();
            for(Book b:entry.getValue()){
                for(String shelf:membership.getOrDefault(b.identity,Collections.emptyList()))
                    local.put(digest+":"+shelf,new JSONObject().put("rank",source.order(shelf).getOrDefault(b.identity,-1)));
                for(String shelf:new String[]{LibraryShelves.FAVORITES,LibraryShelves.QUEUE}){
                    Integer rank=source.order(shelf).get(b.identity);
                    if(rank!=null)local.put(digest+":"+shelf,new JSONObject().put("rank",rank));
                }
            }
        }
        return local;
    }

    private JSONObject dates()throws Exception{
        JSONObject dates=new JSONObject();
        ReadingStatus status=new ReadingStatus(app);
        for(Map.Entry<String,List<Book>> e:readingBooks.entrySet()){
            for(Book b:e.getValue()){
                String history=status.dates(b.identity);
                if(ReadingDates.valid(history))dates.put(e.getKey(),history);
            }
        }
        return dates;
    }

    private static void validate(String kind,JSONObject doc)throws Exception{
        if(STATS.equals(kind)){
            JSONObject dates=doc.getJSONObject("dates");
            for(Iterator<String> it=dates.keys();it.hasNext();)
                if(!ReadingDates.valid(dates.getString(it.next())))throw new CloudFiles.Problem(R.string.sync_invalid);
            return;
        }
        JSONObject items=doc.getJSONObject("items");
        for(Iterator<String> it=items.keys();it.hasNext();){
            String key=it.next();
            Object value=items.getJSONObject(key).get("value");
            if(WORDS.equals(kind)){
                if(value!=JSONObject.NULL&&!VocabularyTransfer.read((JSONObject)value).key.equals(key))
                    throw new CloudFiles.Problem(R.string.sync_invalid);
            }else if(!key.matches("[a-f0-9]{64}:(favorites|queue|group:[^\\p{Cntrl}]{1,512})"))
                throw new CloudFiles.Problem(R.string.sync_invalid);
        }
    }

    // Remote JSON and the locally encoded vocabulary can have different key
    // orders. Only acknowledge the journal if the actual values were applied.
    private static boolean sameValue(Object a,Object b)throws Exception{
        if(a instanceof JSONObject&&b instanceof JSONObject){
            JSONObject x=(JSONObject)a,y=(JSONObject)b;
            if(x.length()!=y.length())return false;
            for(Iterator<String> it=x.keys();it.hasNext();){
                String key=it.next();
                if(!y.has(key)||!sameValue(x.get(key),y.get(key)))return false;
            }
            return true;
        }
        if(a instanceof JSONArray&&b instanceof JSONArray){
            JSONArray x=(JSONArray)a,y=(JSONArray)b;
            if(x.length()!=y.length())return false;
            for(int i=0;i<x.length();i++)if(!sameValue(x.get(i),y.get(i)))return false;
            return true;
        }
        return Objects.equals(a,b);
    }

    JSONArray fetch(CloudFiles files)throws Exception{
        files.useCache(app.getCacheDir());
        // A failed full refresh must be retried even if the previous one was recent.
        if(enabled.contains(CloudLibrary.CATALOG))lastCatalog=0;
        if(enabled.contains(CloudLibrary.CATALOG)&&p.getBoolean(CloudLibrary.CATALOG,false)&&CloudFiles.waitingForWifi(app,p)){
            waitingForFiles=true;
            enabled.remove(CloudLibrary.CATALOG);
        }
        files.enable(enabled);
        JSONArray docs=files.fetch(p.getString("account",null));
        prepare(files::section,files);
        return docs;
    }

    interface Sections { JSONArray fetch(String kind)throws Exception; }
    void prepare(Sections sections)throws Exception{
        prepare(sections,null);
    }
    private void prepare(Sections sections,CloudFiles files)throws Exception{
        // A catalog-only sync can defer hashing until the file network is available.
        if(enabled.contains(SHELVES)||enabled.contains(STATS))library.index(files);
        Set<String> hidden=CloudPrivacy.excluded(app);
        JSONObject extra=new JSONObject().put("deviceLabel",android.os.Build.MODEL)
            .put("excluded",new JSONArray(hidden)).put("localReaders",CloudPrivacy.readers(app));
        JSONObject roots=files!=null&&enabled.contains(CloudLibrary.CATALOG)?library.prepare(files,p):CatalogState.read(p,CatalogState.ROOTS);
        extra.put("editions",roots).put("catalogProgress",CloudLibrary.listed(p));
        for(Map.Entry<String,List<Book>> row:library.local.entrySet()){
            String digest=row.getKey(),original=roots.optString(digest,digest);
            if(!hidden.contains(digest)&&!hidden.contains(original))
                readingBooks.computeIfAbsent(original,k->new ArrayList<>()).addAll(row.getValue());
        }
        for(String kind:enabled){
            if(CloudLibrary.CATALOG.equals(kind))continue;
            JSONArray peers=sections.fetch(kind);
            for(int i=0;i<peers.length();i++)validate(kind,peers.getJSONObject(i));
            JSONObject data=new JSONObject().put("docs",peers);
            if(p.contains("base-"+kind))data.put("base",new JSONObject(p.getString("base-"+kind,"")));
            if(SHELVES.equals(kind)){
                JSONObject prior=new JSONObject(p.getString("linked","{}")),linked=new JSONObject();
                for(Map.Entry<String,List<Book>> entry:readingBooks.entrySet()){
                    String hash=entry.getKey();
                    String id=entry.getValue().get(0).readerId();
                    if(hidden.contains(hash))continue;
                    applied.put(hash,id);
                    if(id.equals(prior.optString(hash)))linked.put(hash,true);
                }
                data.put("linked",linked);
            }
            if(WORDS.equals(kind)){
                data.put("local",portableWords=vocabulary());
                extra.put("localWords",CloudPrivacy.localWords(app,words));
            }
            else data.put("local",SHELVES.equals(kind)?memberships():dates());
            // If Android was interrupted between applying a section and recording
            // its baseline, acknowledge only records that actually made it to disk.
            if(!STATS.equals(kind)&&p.contains("applying-"+kind)){
                JSONObject pending=new JSONObject(p.getString("applying-"+kind,"{}"));
                JSONObject prior=data.optJSONObject("base");
                if(prior==null)prior=new JSONObject().put("items",new JSONObject());
                JSONObject items=prior.getJSONObject("items"),local=data.getJSONObject("local");
                for(Iterator<String> it=pending.keys();it.hasNext();){
                    String key=it.next();
                    Object value=pending.getJSONObject(key).get("value");
                    if(value==JSONObject.NULL?!local.has(key):sameValue(value,local.opt(key)))
                        items.put(key,pending.get(key));
                }
                data.put("base",prior);
            }
            extra.put(kind,data);
        }
        input=extra.toString();
    }

    private static void restoreBooks(Map<String,List<Book>> books,JSONObject groups,JSONObject dates,
                                     LibraryShelves shelves,ReadingStatus status)throws Exception{
        if(groups!=null){
            for(Iterator<String> it=groups.keys();it.hasNext();){
                String key=it.next();
                JSONObject value=groups.getJSONObject(key).optJSONObject("value");
                for(Book b:books.getOrDefault(key.substring(0,64),Collections.emptyList()))
                    shelves.syncMember(key.substring(65),b.identity,value!=null,value==null?-1:value.getInt("rank"));
            }
            shelves.save();
        }
        if(dates!=null)for(Iterator<String> it=dates.keys();it.hasNext();){
            String hash=it.next();
            for(Book b:books.getOrDefault(hash,Collections.emptyList()))status.syncDates(b.identity,dates.getString(hash));
        }
    }
    static void received(Context app,Map<String,Book> completed)throws Exception{
        if(completed.isEmpty())return;
        SharedPreferences p=CloudSync.prefs(app);
        JSONObject available=new JSONObject(p.getString(CloudLibrary.REMOTE,"{}"));
        LibraryShelves shelves=new LibraryShelves(app);
        JSONObject groups=p.getBoolean(SHELVES,false)?new JSONObject(p.getString("base-shelves","{}")).optJSONObject("items"):null;
        JSONObject dates=p.getBoolean(STATS,false)?new JSONObject(p.getString("base-stats","{}")).optJSONObject("dates"):null;
        Map<String,List<Book>> books=new LinkedHashMap<>();
        Set<String> copies=new HashSet<>(p.getStringSet(CloudLibrary.SYNCED,Collections.emptySet()));
        JSONObject linked=groups==null?null:new JSONObject(p.getString("linked","{}"));
        JSONObject known=CatalogState.read(p,CatalogState.KNOWN),roots=CatalogState.read(p,CatalogState.ROOTS);
        for(Map.Entry<String,Book> entry:completed.entrySet()){
            String digest=entry.getKey();
            Book book=entry.getValue();
            available.remove(digest);
            String original=roots.optString(digest,digest);
            books.computeIfAbsent(original,k->new ArrayList<>()).add(book);
            copies.add(CloudLibrary.stamp(book));
            known.put(book.readerId(),digest);
            if(linked!=null)linked.put(original,book.readerId());
        }
        restoreBooks(books,groups,dates,shelves,new ReadingStatus(app));
        SharedPreferences.Editor change=p.edit().putString(CloudLibrary.REMOTE,available.toString());
        change.putString(CatalogState.KNOWN,known.toString()).putStringSet(CloudLibrary.SYNCED,copies);
        if(linked!=null)change.putString("linked",linked.toString());
        change.apply();
    }

    void applyResult(JSONObject result)throws Exception{
        apply(result.getJSONObject("sections"));
        JSONObject progress=result.optJSONObject("catalogProgress");
        if(progress!=null)p.edit().putString(CloudLibrary.PROGRESS,progress.toString()).apply();
    }

    void apply(JSONObject sections)throws Exception{
        if(sections.length()==0)return;
        if(words!=null&&!words.equals(Vocabulary.storage(app).getAll())||
            shelves!=null&&!shelves.equals(app.getSharedPreferences("library-shelves",0).getAll()))
            throw new CloudFiles.Problem(R.string.sync_paused);
        SharedPreferences.Editor state=p.edit(),journal=p.edit();
        JSONObject groups=null,dates=null;
        SharedPreferences.Editor cards=null;
        for(Iterator<String> it=sections.keys();it.hasNext();){
            String kind=it.next();
            JSONObject section=sections.getJSONObject(kind),doc=section.getJSONObject("doc");
            validate(kind,doc);
            state.putString("base-"+kind,doc.toString()).remove("applying-"+kind);
            JSONObject items=doc.optJSONObject("items");
            JSONArray skip=section.optJSONArray("skip");
            if(skip!=null){
                items=new JSONObject(items.toString());
                for(int i=0;i<skip.length();i++)items.remove(skip.getString(i));
            }
            if(items!=null)journal.putString("applying-"+kind,items.toString());
            if(kind.equals(WORDS)){
                cards=Vocabulary.storage(app).edit();
                for(Iterator<String> keys=items.keys();keys.hasNext();){
                    String key=keys.next();
                    JSONObject value=items.getJSONObject(key).optJSONObject("value");
                    if(value==null)cards.remove(key);
                    else{
                        if(!sameValue(value,portableWords.opt(key))){
                            JSONObject portable=VocabularyTransfer.portable(VocabularyTransfer.read(value));
                            cards.putString(key,VocabularyTransfer.keepLocalLinks(portable,(String)words.get(key)).toString());
                        }
                    }
                }
            }else if(kind.equals(SHELVES)){
                groups=items;
                state.putString("linked",applied.toString());
            }else if(kind.equals(STATS))dates=doc.getJSONObject("dates");
        }
        journal.apply();
        if(groups!=null||dates!=null){
            LibraryShelves target=new LibraryShelves(app);
            ReadingStatus status=new ReadingStatus(app);
            restoreBooks(readingBooks,groups,dates,target,status);
        }
        if(cards!=null)cards.apply();
        state.apply();
    }

    void publish(CloudFiles files,String device,JSONObject sections)throws Exception{
        for(Iterator<String> it=sections.keys();it.hasNext();){
            String kind=it.next();
            JSONObject result=sections.getJSONObject(kind);
            if(result.getBoolean("upload"))files.upload(kind,result.getJSONObject(result.has("wire")?"wire":"doc"));
        }
        if(waitingForFiles)throw new CloudFiles.Problem(R.string.sync_wifi_wait);
        if(enabled.contains(CloudLibrary.CATALOG)){
            if(p.getBoolean(CloudLibrary.CATALOG,false))files.fileNetwork(app,p);
            if(!enabled.contains(SHELVES)&&!enabled.contains(STATS))library.index(files);
            library.publish(files,device,p);
            synchronized(CloudData.class){
                if(changes.get()==revision)lastCatalog=android.os.SystemClock.elapsedRealtime();
            }
        }
    }
}
