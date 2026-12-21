package ru.readex.reader;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.util.*;

/** Only locally verified full-file hashes can stand in for local books. */
final class CloudLibrary {
    static final String CATALOG="catalog", REMOTE="available", SYNCED="cloud-copies";
    static final String SELECTIVE="selected-only", SELECTED="selected-books", WIFI="files-wifi-only";

    static final String PROGRESS="catalog-progress",LIST="book-list", INVENTORY="catalog-inventory", LINKS="catalog-links";
    static boolean listed(SharedPreferences p){
        return p.getBoolean(CATALOG,false)||p.getBoolean(LIST,!p.contains(CloudSync.TYPE));
    }
    static boolean allowed(Context c,CatalogRules rules,Book b){
        return rules.allows(b)&&Book.FORMATS.contains(Book.extension(b.name))&&b.size<=BookContent.MAX_BYTES;
    }
    static final String PREFERRED="selected-path-hints",REVISIONS="edited-files";
    static boolean legacySelection(SharedPreferences p){
        if(!p.getBoolean(SELECTIVE,false))return false;
        for(String key:p.getStringSet(SELECTED,Collections.emptySet()))if(key.length()!=64)return true;
        return false;
    }

    // Only the digest authorizes publication. Paths are hints for choosing the
    // preferred metadata when multiple copies contain exactly the same bytes.
    static final class Uploads {
        private final Set<String> selected,preferred;
        Uploads(SharedPreferences prefs){
            selected=prefs.getBoolean(SELECTIVE,false)?prefs.getStringSet(SELECTED,Collections.emptySet()):null;
            preferred=prefs.getStringSet(PREFERRED,Collections.emptySet());
        }
        boolean mayNeedSync(){return selected==null||!selected.isEmpty();}
        boolean includes(String hash){return selected==null||selected.contains(hash);}
        Book source(String hash,List<Book> copies){
            if(!includes(hash)||copies.isEmpty())return null;
            if(selected!=null)for(Book book:copies)if(preferred.contains(book.readerId()))return book;
            return copies.get(0);
        }
    }

    // Only Tapex's own verified, atomic metadata rewrite may transfer consent
    // to new bytes. An unrelated replacement at the same path must opt in again.
    static void edited(Context context,BookFileEditor.Draft draft){
        String before=draft.originalFileHash,after=draft.editedFileHash;
        SharedPreferences p=CloudSync.prefs(context);
        CloudPrivacy.edited(context,before,after);
        if(!p.contains(CloudSync.TYPE)||before.equals(after))return;
        Set<String> selected=new HashSet<>(p.getStringSet(SELECTED,Collections.emptySet()));
        SharedPreferences.Editor change=p.edit();
        if(selected.remove(before)){
            selected.add(after);
            change.putStringSet(SELECTED,selected);
        }
        try{
            JSONObject versions=new JSONObject(p.getString(REVISIONS,"{}"));
            String first=versions.optString(before,before);
            versions.remove(before);
            if(!first.equals(after))versions.put(after,first);
            change.putString(REVISIONS,versions.toString());
            JSONObject roots=CatalogState.read(p,CatalogState.ROOTS);
            roots.put(after,roots.optString(before,before));
            if(!draft.member.isEmpty()){
                JSONObject links=CatalogState.read(p,LINKS);
                JSONObject prior=links.optJSONObject(before);
                String start=prior==null?draft.before:prior.getString("from");
                links.remove(before);
                if(!first.equals(after))links.put(after,new JSONObject().put("from",start).put("to",draft.after));
                change.putString(LINKS,links.toString());
                roots.put(draft.after,roots.optString(draft.before,draft.before));
            }
            change.putString(CatalogState.ROOTS,roots.toString());
        }catch(org.json.JSONException invalid){change.remove(REVISIONS);}
        change.apply();
        CloudSyncJob.filesAdded(context);
    }
    static String stamp(Book book){return book.readerId()+":"+book.size+":"+book.modified;}
    static final class Remote extends Book {
        final String digest,preview;
        int progress=-1;
        final boolean customPreview,downloadable;
        Remote(String hash,JSONObject data) throws Exception {
            super(LibraryTransfer.safeName(data.getString("name")),"tapex-cloud/"+hash,
                data.getString("title"),data.getString("author"),0,data.getLong("size"),"",
                data.optString("series"),data.optDouble("volume",0),data.optString("seriesKey"));
            if(!hash.matches("[a-f0-9]{64}")||size<=0||size>BookContent.MAX_BYTES||
                title.length()>4096||author.length()>4096||series.length()>4096||seriesKeyOverride.length()>8192||
                !Double.isFinite(volume)||name.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>255)
                throw new CloudFiles.Problem(R.string.sync_invalid);
            digest=hash;
            downloadable=data.optBoolean("downloadable",true);
            String id=data.optString("preview");
            preview=id.matches("[0-9a-f]{64}")?id:"";
            customPreview=data.optString("source").startsWith("1:");
        }
    }

    static List<Remote> available(SharedPreferences p){
        List<Remote> books=new ArrayList<>();
        if(!listed(p)||!p.contains(CloudSync.TYPE))return books;
        try{
            JSONObject data=new JSONObject(p.getString(REMOTE,"{}"));
            JSONObject progress=CatalogState.read(p,PROGRESS),roots=CatalogState.read(p,CatalogState.ROOTS);
            for(Iterator<String> it=data.keys();it.hasNext();){
                String hash=it.next();
                Remote book=new Remote(hash,data.getJSONObject(hash));
                book.progress=progress.optInt(roots.optString(hash,hash),-1);
                books.add(book);
            }
        }catch(Exception invalid){books.clear();}
        books.sort(Comparator.comparing(Book::displayTitle,String.CASE_INSENSITIVE_ORDER));
        return books;
    }

    final Map<String,List<Book>> local=new LinkedHashMap<>();
    private final Context app;
    CloudLibrary(Context app){this.app=app;}

    void index(CloudFiles files)throws CloudFiles.Problem {
        CatalogRules rules=CatalogRules.load(app);
        for(Book b:LibraryTransfer.library(app).values()){
            if(files!=null)files.checkActive();
            if(!allowed(app,rules,b))continue;
            try{
                LibraryTransfer.safeName(b.name);
                String hash=BookContent.hashForOpening(app,b,"");
                local.computeIfAbsent(hash,k->new ArrayList<>()).add(b);
            }catch(IOException|SecurityException ignored){} // Revoked grants are not removals.
        }
    }

    private CatalogState state;
    JSONObject prepare(CloudFiles files,SharedPreferences prefs)throws Exception{
        state=new CatalogState(app,prefs,prefs.getString("device",""),files.section(CATALOG),local);
        return state.roots();
    }

    private void upload(CloudFiles files,Book book,String hash)throws Exception{
        File temp=File.createTempFile("publish-",".part",app.getCacheDir());
        try{
            try(InputStream in=BookContent.open(app,book,"");OutputStream out=new FileOutputStream(temp)){
                BookContent.Fingerprint copy=BookContent.read(in,out,BookContent.MAX_BYTES);
                if(!copy.hash.equals(hash)||copy.length==0)throw new IOException();
            }
            files.putBook(hash,temp);
        }finally{temp.delete();}
    }

    void publish(CloudFiles files,String device,SharedPreferences prefs)throws Exception{
        if(state==null||!device.equals(prefs.getString("device",""))||state.deviceChanged(device))
            state=new CatalogState(app,prefs,device,files.section(CATALOG),local);
        boolean transfer=prefs.getBoolean(CATALOG,false);
        Uploads uploads=new Uploads(prefs);
        Set<String> hidden=CloudPrivacy.excluded(app);
        CloudPreviews previews=new CloudPreviews(app,files);
        BookEdits edits=new BookEdits(app);
        CatalogRules rules=CatalogRules.load(app);
        boolean failed=false;
        CloudSync.total=local.size();
        int progress=0;
        for(Map.Entry<String,List<Book>> row:local.entrySet()){
            files.checkActive();
            String hash=row.getKey();
            if(hidden.contains(hash)||state.blocked(hash))continue;
            Book selected=uploads.source(hash,row.getValue());
            if(selected==null&&!prefs.getBoolean(LIST,false))continue;
            Book b=edits.apply(selected!=null?selected:row.getValue().get(0));
            if(!allowed(app,rules,b)||CloudPrivacy.excluded(app).contains(hash))continue;
            boolean send=transfer&&selected!=null&&!state.noFile(hash);
            JSONObject old=state.own.optJSONObject(hash),other=state.records.get(hash);
            if(send)CloudSync.sending=++progress;
            try{
                if(send&&!files.containsBook(hash))upload(files,b,hash);
                if(b.size<=0)continue;
                if(b.title.isEmpty()&&LibraryTransfer.isStored(app,b)&&!edits.hasDisplayEdits(b.identity)){
                    if(old==null)b=BookMetadata.read(app,b,rules);
                    else b=new Book(b.name,b.location,old.optString("title"),old.optString("author"),
                        b.modified,b.size,b.fingerprint,old.optString("series"),old.optDouble("volume",0),old.optString("seriesKey"),b.addedAt);
                }
                JSONObject data=new JSONObject().put("name",b.name).put("title",b.displayTitle())
                    .put("author",b.author).put("size",b.size).put("series",b.series)
                    .put("seriesKey",b.seriesKeyOverride).put("volume",b.volume);
                new Remote(hash,data);
                if(other!=null&&old==null&&files.containsBook(hash)&&!state.revisions.has(hash)&&
                    !edits.hasDisplayEdits(b.identity)&&(!send||other.has("source")))continue;
                if(old!=null){
                    long version=old.optLong("version");
                    if(!b.name.equals(old.optString("name"))||!b.displayTitle().equals(old.optString("title"))||
                        !b.author.equals(old.optString("author"))||!b.series.equals(old.optString("series")))
                        version=Math.max(version,other==null?0:other.optLong("version"))+1;
                    if(version>0)data.put("version",version);
                }
                if(send)previews.stage(b,data,old);
                else if(old!=null&&!state.noFile(hash))for(String k:new String[]{"source","image","pack"})
                    if(old.has(k))data.put(k,old.get(k));
                state.own.put(hash,data);
            }catch(CloudFiles.Problem e){throw e;}
            catch(IOException|SecurityException unavailable){failed=true;}
        }
        previews.flush();
        state.commit(files);
        state.finish(files,previews,transfer);
        if(failed)throw new CloudFiles.Problem(R.string.sync_book_failed);
        try{files.compactObjects();}catch(IOException ignored){files.checkActive();}
    }

    interface BookSource {
        void checkActive()throws IOException;
        void getBook(String expected,String digest,long size,File target)throws Exception;
    }

    static final class Downloads {
        private final Map<Long,List<Book>> sizes=new HashMap<>();
        private final List<Book> unknown=new ArrayList<>();
        Downloads(Context app){
            for(Book b:LibraryTransfer.library(app).values()){
                if(b.size<=0)unknown.add(b);
                else sizes.computeIfAbsent(b.size,key->new ArrayList<>()).add(b);
            }
        }
        Book receive(Context app,BookSource files,SharedPreferences p,Remote remote)throws Exception{
            if(!remote.downloadable)throw new CloudFiles.Problem(R.string.catalog_only);
            for(List<Book> candidates:Arrays.asList(sizes.getOrDefault(remote.size,Collections.emptyList()),unknown)){
                for(Book b:candidates){
                    files.checkActive();
                    try{if(remote.digest.equals(BookContent.hashForOpening(app,b,"")))return b;}
                    catch(IOException|SecurityException ignored){}
                }
            }
            files.checkActive();
            return fetchBook(app,files,p,remote);
        }
    }

    private static void checkDownloadSpace(Context app,long size)throws CloudFiles.Problem{
        if(size<=0)return;
        File root=app.getFilesDir();
        // Avoid querying cache quotas for every volume in a batch. Do not evict other apps'
        // caches based on a size reported by a remote catalog.
        if(new android.os.StatFs(root.getAbsolutePath()).getAvailableBytes() >= size)return;
        android.os.storage.StorageManager storage=app.getSystemService(android.os.storage.StorageManager.class);
        if(storage!=null){
            try{
                if(storage.getAllocatableBytes(storage.getUuidForPath(root))>=size)return;
            }catch(IOException|SecurityException|UnsupportedOperationException ignored){
                // If the filesystem cannot report quotas, rely on the free space check above.
            }
        }
        throw new CloudFiles.Problem(R.string.sync_no_space);
    }

    private static Book fetchBook(Context app,BookSource files,SharedPreferences p,Remote remote)throws Exception{
        String digest=remote.digest;
        File dir=new File(app.getFilesDir(),"transferred-books/"+digest);
        checkDownloadSpace(app,remote.size);
        if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException();
        File target=new File(dir,remote.name);
        if(target.exists())throw new CloudFiles.Problem(R.string.sync_book_failed);
        File temp=File.createTempFile("download-",".part",dir);
        try{
            try{
                files.getBook(p.getString("account",null),digest,remote.size,temp);
            }catch(IOException failure){
                // The device can run out of space after the initial check.
                if(failure.getCause() instanceof android.system.ErrnoException &&
                    ((android.system.ErrnoException)failure.getCause()).errno==android.system.OsConstants.ENOSPC)
                    throw new CloudFiles.Problem(R.string.sync_no_space);
                throw failure;
            }
            if(target.exists()||!temp.renameTo(target))throw new CloudFiles.Problem(R.string.sync_book_failed);
            Book book=new Book(remote.name,target.getAbsolutePath(),remote.title,remote.author,target.lastModified(),
                target.length(),"",remote.series,remote.volume,remote.seriesKeyOverride);
            if(remote.customPreview&&!BookCovers.hasCustom(app,book.readerId())){
                android.graphics.Bitmap thumb=CloudPreviews.load(app,remote.preview);
                if(thumb!=null)try{BookCovers.setCustom(app,Collections.singletonList(book.readerId()),thumb);}
                catch(IOException ignored){} // The verified book is usable without its custom thumbnail.
            }
            new BookEdits(app).restoreTransferFields(book.identity,new JSONObject().put("title",book.title)
                .put("author",book.author).put("series",book.series).put("volume",book.volume).put("seriesKey",book.seriesKeyOverride));
            return book;
        }finally{temp.delete();}
    }
}
