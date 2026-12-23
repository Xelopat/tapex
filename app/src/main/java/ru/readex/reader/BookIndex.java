package ru.readex.reader;

import android.content.Context;
import android.database.Cursor;
import android.os.Build;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.net.Uri;
import android.provider.MediaStore;
import android.system.OsConstants;
import android.system.StructStat;
import android.util.AtomicFile;
import org.json.JSONArray;
import java.io.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

class BookIndex {
    // Keep diagnostics bounded and in memory. An unrelated ZIP is not a scan failure.
    static final class Report {
        private static final int LIMIT=60;
        final List<String> lines=new ArrayList<>();
        int errors;
        void add(Context context,String path,int reason){
            if(++errors>LIMIT)return;
            String root=Environment.getExternalStorageDirectory().getAbsolutePath()+"/";
            String display=path.startsWith(root)?path.substring(root.length()):path;
            lines.add(display+"\n"+context.getString(reason));
        }
    }
    static final class Scan {
        final List<Book> books;
        final Report report;
        Scan(List<Book> books,Report report){this.books=books;this.report=report;}
    }

    static Scan scan(Context ctx,CatalogRules rules,List<Book> previous,boolean indexed,boolean allFiles,
                     List<Uri> trees,boolean refreshMetadata,boolean refreshArchives,boolean reuseListings) throws IOException {
        Map<String,Book> cached = new HashMap<>();
        for(Book book:previous)cached.put(book.location,book);
        Map<String,Book> found=new LinkedHashMap<>();
        Report report=new Report();
        if(allFiles)scanFiles(ctx,rules,cached,found,refreshMetadata,refreshArchives,trees.isEmpty(),report,reuseListings);
        Set<Uri> unavailable=BookTreeSources.scan(ctx,trees,rules,cached,found,refreshMetadata,refreshArchives,report);
        if(!unavailable.isEmpty()){
            Map<Uri,String> names=new BookTreeSources(ctx).folders();
            for(Uri tree:unavailable)report.add(ctx,names.getOrDefault(tree,tree.getLastPathSegment()),R.string.scan_folder_denied);
        }
        for(Book book:LibraryTransfer.storedBooks(ctx)){
            Book prior=cached.get(book.location);
            Book source=prior!=null && prior.size==book.size && prior.modified==book.modified && !refreshMetadata?
                prior:BookMetadata.read(ctx,book,rules);
            found.putIfAbsent(source.identity,source);
        }
        List<Book> books=new ArrayList<>(found.values());
        assignDates(ctx,books,cached,indexed);
        fingerprintCopies(ctx,books);
        java.text.Collator titles = java.text.Collator.getInstance();
        books.sort(Comparator.comparing(Book::displayTitle,titles).thenComparing(book->book.name));
        return new Scan(books,report);
    }

    private static void scanFiles(Context ctx,CatalogRules rules,Map<String,Book> cached,Map<String,Book> books,
                                  boolean refreshMetadata,boolean refreshArchives,boolean required,Report report,boolean reuseListings) throws IOException {
        ArrayDeque<File> pending=new ArrayDeque<>();
        if(Build.VERSION.SDK_INT>=30) {
            for(StorageVolume v:ctx.getSystemService(StorageManager.class).getStorageVolumes()) {
                File root=v.getDirectory();
                if(root!=null && root.canRead()) pending.add(root);
            }
        } else {
            for(File dir:ctx.getExternalFilesDirs(null)) {
                if(dir==null) continue;
                File root=dir;
                for(int i=0;i<4 && root!=null;i++) root=root.getParentFile();
                if(root!=null) pending.add(root);
            }
        }
        if(pending.isEmpty()) pending.add(Environment.getExternalStorageDirectory());
        Set<File> roots=new HashSet<>(pending);
        BookFolders folders=new BookFolders(ctx,reuseListings);
        Set<String> seen=new HashSet<>();
        boolean readable=false;
        while(!pending.isEmpty()) {
            if(Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            File dir=pending.removeLast();
            String path=dir.getAbsolutePath();
            if(rules.blocksFolder(path)||!seen.add(path)) continue;
            BookFolders.Contents contents=folders.read(dir,roots.contains(dir));
            if(contents==null){
                // Android routinely hides system folders. Report roots and previously indexed folders only.
                if(roots.contains(dir)||cached.values().stream().anyMatch(b->b.location.startsWith(path+"/")))
                    report.add(ctx,path,R.string.scan_folder_denied);
                continue;
            }
            readable=true;
            for(String child:contents.folders)pending.add(new File(dir,child));
            for(String name:contents.books){
                if(!rules.allowsExtension(name))continue;
                File file=new File(dir,name);
                String location=file.getAbsolutePath();
                StructStat attributes=BookFolders.stat(location,false);
                if(attributes==null||!OsConstants.S_ISREG(attributes.st_mode)){
                    report.add(ctx,location,R.string.scan_file_denied);continue;
                }
                if(attributes.st_size==0){report.add(ctx,location,R.string.scan_empty_file);continue;}
                Book prior=cached.get(location);
                boolean archive=Book.extension(name).equals("zip");
                long modified=Build.VERSION.SDK_INT>=27?attributes.st_mtim.tv_sec*1000+attributes.st_mtim.tv_nsec/1_000_000:
                    file.lastModified();
                boolean unchanged=prior!=null&&prior.modified==modified&&prior.size==attributes.st_size;
                if(unchanged&&!refreshMetadata&&!(archive&&refreshArchives)){
                    books.putIfAbsent(prior.identity,prior);
                    continue;
                }
                if(!file.canRead()){report.add(ctx,location,R.string.scan_file_denied);continue;}
                if(archive&&!containsBook(ctx,file,rules,report,location))continue;
                Book book=BookMetadata.read(ctx,new Book(name,location),rules);
                books.putIfAbsent(book.identity,prior==null?book:book.withAddedAt(prior.addedAt));
            }
        }
        if(required&&!readable)throw new IOException(ctx.getString(R.string.storage_unavailable));
        folders.save();
    }
    private static void assignDates(Context context,List<Book> books,Map<String,Book> previous,boolean indexed){
        List<String> paths=new ArrayList<>();
        for(Book book:books)if(!book.isDocument()&&book.addedAt<=0&&(!indexed||previous.containsKey(book.location)))paths.add(book.location);
        Map<String,Long> dates=new HashMap<>();
        String data=MediaStore.MediaColumns.DATA,added=MediaStore.MediaColumns.DATE_ADDED;
        long now=System.currentTimeMillis();
        for(int offset=0;offset<paths.size();offset+=120){
            List<String> batch=paths.subList(offset,Math.min(offset+120,paths.size()));
            String placeholders=String.join(",",Collections.nCopies(batch.size(),"?"));
            try(Cursor cursor=context.getContentResolver().query(MediaStore.Files.getContentUri("external"),
                new String[]{data,added},data+" IN ("+placeholders+")",batch.toArray(new String[0]),null)){
                if(cursor==null)break;
                while(cursor.moveToNext()){
                    long seconds=cursor.getLong(1);
                    if(seconds>0&&seconds<=now/1000)dates.merge(cursor.getString(0),seconds*1000,Math::max);
                }
            }catch(RuntimeException unavailable){break;}
        }
        BookDiscovery discovery=new BookDiscovery(context);
        for(int i=0;i<books.size();i++){
            Book book=books.get(i);
            Book prior=previous.get(book.location);
            if(book==prior&&book.addedAt>0)continue;
            long discovered=book.addedAt>0?book.addedAt:prior!=null&&prior.addedAt>0?prior.addedAt:
                indexed&&prior==null?now:dates.getOrDefault(book.location,book.modified);
            books.set(i,discovery.record(book,discovered>0?discovered:now));
        }
        discovery.save();
    }
    private static void fingerprintCopies(Context context,List<Book> books) throws InterruptedIOException {
        Map<Long,Integer> sizes=new HashMap<>();
        for(Book book:books)sizes.merge(book.size,1,Integer::sum);
        byte[] buffer=new byte[64*1024];
        for(int i=0;i<books.size();i++){
            Book book=books.get(i);
            String fingerprint="";
            if(book.size>0&&book.modified>0&&sizes.get(book.size)>1)
                fingerprint=book.fingerprint.isEmpty()?fingerprint(context,book,buffer):book.fingerprint;
            books.set(i,book.withFingerprint(fingerprint));
        }
    }
    // A book opened from Downloads may outlive its original path in the recent
    // list even after its separate Drive copy has gone. Ignore unmounted volumes,
    // revoked URI grants and indeterminate stat results.
    static boolean missingLocalCopy(Context context,Book book){
        if(book.isDocument()||!book.location.startsWith("/"))return false;
        if(!BookImport.isLocalCopy(context,book)&&!LibraryTransfer.isStored(context,book)){
            String downloads=Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).getAbsolutePath();
            if(!book.identity.startsWith(downloads+"/"))return false;
            String state=Environment.getExternalStorageState();
            if(!Environment.MEDIA_MOUNTED.equals(state)&&!Environment.MEDIA_MOUNTED_READ_ONLY.equals(state))return false;
        }
        return java.nio.file.Files.notExists(new File(book.location).toPath());
    }

    // Resolve only system-provided identities on a worker. Equal contents alone
    // are not evidence that two addresses refer to one physical file.
    static Map<String,String> downloadPaths(Context context,Collection<Book> opened){
        Map<String,String> paths=new HashMap<>();
        for(Book book:opened){
            if(!book.isDocument()||book.identity.startsWith("/"))continue;
            Book local=BookImport.downloadedFile(context,book);
            if(local!=null)paths.put(book.identity,local.identity);
        }
        return paths;
    }

    // Keep the most recently opened address (readerId, progress, notes and
    // persisted grant), taking metadata from the scan. Never rewrite index.json.
    static LinkedHashMap<String,Book> combined(Collection<Book> catalog,Collection<Book> recent,Map<String,String> paths){
        Map<String,Book> remaining=new LinkedHashMap<>();
        for(Book book:catalog)remaining.putIfAbsent(book.identity,book);
        Set<String> seen=new HashSet<>();
        LinkedHashMap<String,Book> result=new LinkedHashMap<>();
        for(Book book:recent){
            String path=paths.getOrDefault(book.identity,book.identity);
            if(seen.add(path))result.put(book.identity,book.withIndexMetadata(remaining.remove(path)));
            remaining.remove(book.identity);
        }
        remaining.forEach(result::putIfAbsent);
        return result;
    }

    // Files opened through another app may be private imports or provider documents.
    // They are intentionally absent from the device scan and must not enter index.json.
    static Map<String,String> openedCopies(Context context,List<Book> catalog,List<Book> opened) throws InterruptedIOException {
        Set<String> indexed=new HashSet<>();
        for(Book b:catalog)indexed.add(b.identity);
        Map<Long,List<Book>> candidates=new HashMap<>();
        for(Book book:opened){
            if(indexed.contains(book.identity))continue;
            long size;
            if(book.isDocument()){
                try(android.os.ParcelFileDescriptor file=context.getContentResolver()
                        .openFileDescriptor(Uri.parse(book.location),"r")){
                    size=file==null?-1:file.getStatSize();
                }catch(IOException|RuntimeException unavailable){continue;}
            }else size=new File(book.location).length();
            if(size>0)candidates.computeIfAbsent(size,k->new ArrayList<>()).add(book);
        }
        for(Book book:catalog){
            List<Book> matches=candidates.get(book.size);
            if(matches!=null)matches.add(book);
        }
        Map<String,String> result=new HashMap<>();
        byte[] buffer=new byte[64*1024];
        for(Map.Entry<Long,List<Book>> group:candidates.entrySet()){
            if(group.getValue().size()<2)continue;
            for(Book book:group.getValue()){
                String hash=indexed.contains(book.identity)?book.fingerprint:"";
                if(hash.isEmpty())hash=fingerprint(context,book,buffer,group.getKey());
                if(!hash.isEmpty())result.put(book.identity,hash);
            }
        }
        return result;
    }

    private static String fingerprint(Context context,Book book,byte[] buffer) throws InterruptedIOException {
        return fingerprint(context,book,buffer,book.size);
    }
    private static String fingerprint(Context context,Book book,byte[] buffer,long expectedSize) throws InterruptedIOException {
        try(InputStream in=BookMetadata.open(context,book)){
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            int count;
            long size=0;
            while((count=in.read(buffer))!=-1){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                digest.update(buffer,0,count);
                size+=count;
            }
            if(size!=expectedSize)return "";
            if(!book.isDocument()){
                File file=new File(book.location);
                if(file.length()!=size||book.modified>0&&file.lastModified()!=book.modified)return "";
            }
            return Base64.getEncoder().encodeToString(digest.digest());
        }catch(InterruptedIOException e){throw e;}
        catch(IOException|NoSuchAlgorithmException|SecurityException e){return "";}
    }
    static boolean containsBook(Context ctx,File file,CatalogRules rules,Report report,String display) {
        try(java.util.zip.ZipFile zip=new java.util.zip.ZipFile(file)){
            if(zip.stream().anyMatch(entry->BookMetadata.archiveBook(entry,rules)))return true;
        } catch(IOException | IllegalArgumentException | SecurityException e){
            report.add(ctx,display,R.string.scan_zip_invalid);
        }
        return false;
    }
    private static AtomicFile index(Context ctx) { return new AtomicFile(new File(ctx.getFilesDir(),"index.json")); }
    static synchronized List<Book> load(Context ctx) {
        List<Book> books=new ArrayList<>();
        try { readIndex(ctx,books); } catch(Exception ignored) {}
        return books;
    }

    private static void readIndex(Context ctx,List<Book> books) throws IOException,org.json.JSONException {
        JSONArray a=new JSONArray(new String(index(ctx).readFully(),StandardCharsets.UTF_8));
        for(int i=0;i<a.length();i++) books.add(Book.read(a.getJSONArray(i)));
    }
    static synchronized void save(Context ctx, List<Book> books) throws IOException {
        JSONArray a=new JSONArray();
        for(Book b:books) a.put(b.json());
        AtomicFile file=index(ctx);
        FileOutputStream out=file.startWrite();
        try { out.write(a.toString().getBytes(StandardCharsets.UTF_8)); file.finishWrite(out); }
        catch(IOException e) { file.failWrite(out); throw e; }
    }
}
