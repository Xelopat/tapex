package ru.readex.reader;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import java.util.zip.ZipInputStream;

final class LibraryTransfer {
    static final int FILES = 1, METADATA = 2, READING = 4, SETTINGS = 8, VOCABULARY = 16;
    static final int BOOK_SECTIONS=FILES|METADATA|READING, ALL=BOOK_SECTIONS|SETTINGS|VOCABULARY;
    private static final String WORDS="vocabulary.json";
    private static final String MANIFEST = "manifest.json", PROFILE = "reading-settings.zip";
    private static final String FORMAT = "pochitay-library-transfer";
    private static final int MAX_BOOKS = 30_000, MAX_MANIFEST = 24 * 1024 * 1024;
    private static final long MAX_ARCHIVE = 64L * 1024 * 1024 * 1024;
    private static final String PORTABLE_ID = "00000000-0000-0000-0000-000000000000";
    private static final String PORTABLE_STATUS = "portable-book";

    static boolean has(int sections, int section) { return (sections & section) != 0; }

    static long revision(Context context) {
        return context.getSharedPreferences("library-transfer",Context.MODE_PRIVATE).getLong("revision",0);
    }

    static void changed(Context context) {
        context.getSharedPreferences("library-transfer",Context.MODE_PRIVATE).edit().putLong("revision",revision(context)+1).apply();
    }

    private static File directory(Context context) { return new File(context.getFilesDir(), "transferred-books"); }

    static boolean isStored(Context context,Book book){
        return book.location.contains("/transferred-books/")&&book.location.startsWith(directory(context).getAbsolutePath()+"/");
    }

    // A copy key is only a tie-breaker after the payload hash has matched.
    // Never put source paths in a portable backup or use them as destination paths.
    private static String copyKey(String hash,String source){
        try{
            return BookContent.hex(java.security.MessageDigest.getInstance("SHA-256")
                .digest((hash+"\n"+source).getBytes(StandardCharsets.UTF_8)));
        }catch(java.security.NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
    }

    private static String copyKey(Context context,Book book,String hash){
        File parent=new File(book.location).getParentFile();
        if(parent!=null&&directory(context).equals(parent.getParentFile())&&parent.getName().matches("[0-9a-f]{64}"))
            return parent.getName();
        return copyKey(hash,book.identity);
    }

    static List<Book> storedBooks(Context context) {
        List<Book> books = new ArrayList<>();
        File[] folders = directory(context).listFiles();
        if (folders == null) return books;
        for (File folder : folders) {
            if (!folder.getName().matches("[0-9a-f]{64}")) continue;
            File[] files = folder.listFiles(file -> file.isFile() && Book.FORMATS.contains(Book.extension(file.getName())));
            if (files == null) continue;
            for (File file : files) books.add(new Book(file.getName(),file.getAbsolutePath(),"","",file.lastModified(),file.length()));
        }
        return books;
    }

    static Map<String,Book> library(Context context) {
        Map<String,Book> books = new LinkedHashMap<>();
        try { collectBooks(context,books,BookIndex.load(context)); } catch (JSONException ignored) {}
        return books;
    }

    private static void collectBooks(Context context,Map<String,Book> books,List<Book> indexed) throws JSONException {
        for (Book book : storedBooks(context)) books.put(book.identity, book);
        for (Book book : indexed) books.put(book.identity, book);
        SharedPreferences library = context.getSharedPreferences(LibraryActivity.PREFERENCES, Context.MODE_PRIVATE);
        Set<Uri> grants = BookTreeSources.readGrants(context.getContentResolver());
        JSONArray opened = new JSONArray(library.getString("opened", "[]"));
        List<Book> recent=new ArrayList<>();
        for (int i = 0; i < opened.length(); i++) {
            Book book = Book.read(opened.getJSONArray(i));
            if(BookIndex.missingLocalCopy(context,book))continue;
            // The picker and a folder scan may expose the same file via different URIs.
            // Keep the readable URI used by the reader, which owns its local records.
            boolean readable = book.isDocument() ? BookTreeSources.canRead(grants, Uri.parse(book.location))
                : new File(book.location).canRead();
            if (readable) recent.add(book);
            else books.putIfAbsent(book.identity, book);
        }
        Map<String,Book> merged=BookIndex.combined(books.values(),recent,BookIndex.downloadPaths(context,recent));
        books.clear();
        books.putAll(merged);
    }

    static Set<String> unavailable(Context context,List<Book> books,String member) throws InterruptedIOException {
        Set<String> names = new LinkedHashSet<>();
        for (Book book : books) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            try (InputStream ignored = BookContent.open(context,book,member)) {
                // Open the source before creating a ZIP entry.
            } catch (InterruptedIOException failure) {
                throw failure;
            } catch (IOException | SecurityException failure) {
                names.add(book.identity);
            }
        }
        return names;
    }

    // A restore must see all candidates. Only the default ZIP selection follows the shelf.
    static final class ExportScope {
        final List<Book> files=new ArrayList<>();
        final Set<String> archived=new LinkedHashSet<>(), outside=new LinkedHashSet<>();

        ExportScope(Context context,Map<String,Book> library,List<String> explicit) {
            CatalogRules rules=CatalogRules.load(context);
            Set<String> archive=new LibraryShelves(context).archive;
            for(String id:explicit==null?library.keySet():explicit){
                Book file=library.get(id);
                if(file==null)continue;
                files.add(file);
                if(explicit!=null)continue;
                if(archive.contains(id))archived.add(id);
                else if(!rules.visibleInLibrary(context,file))outside.add(id);
            }
        }

        List<Book> selected(List<String> selection){
            Set<String> ids=selection==null?null:new LinkedHashSet<>(selection);
            List<Book> result=new ArrayList<>();
            for(Book file:files){
                String id=file.identity;
                if(ids!=null?ids.contains(id):!archived.contains(id)&&!outside.contains(id))result.add(file);
            }
            return result;
        }
    }

    static File export(Context context,List<Book> books,String member,int sections,JSONObject snapshot)
            throws IOException, JSONException {
        if (books.size() > MAX_BOOKS) throw new IOException();
        Map<String,?> words=has(sections,VOCABULARY)?Vocabulary.storage(context).getAll():null;
        JSONObject records = has(sections,READING)?snapshot.getJSONObject("records"):new JSONObject();
        Map<String,List<String>> recordKeys=recordKeys(records);
        JSONObject status = new ReadingStatus(context).backup();
        LibraryShelves shelves = new LibraryShelves(context);
        BookEdits edits = new BookEdits(context);
        File archive = File.createTempFile("pochitay-transfer-", ".zip", context.getCacheDir());
        File profile = null;
        try {
            JSONArray entries = new JSONArray();
            JSONObject settings = null;
            try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(archive))) {
                zip.setLevel(Deflater.BEST_SPEED);
                if (has(sections, SETTINGS)) {
                    profile = File.createTempFile("pochitay-settings-", ".zip", context.getCacheDir());
                    String saved = ReadingSettingsActivity.savedOptions(context);
                    try (OutputStream output = new FileOutputStream(profile)) {
                        ReadingProfile.write(context, output, new JSONObject(saved==null||saved.isEmpty()?"{}":saved),
                            snapshot.getJSONObject("defaults"), snapshot.getJSONObject("catalog"),
                            ReaderActivity.savedOrientation(context), null);
                    }
                    try (InputStream input = new FileInputStream(profile)) {
                        settings = descriptor(put(zip, PROFILE, input, BookContent.MAX_BYTES));
                    }
                }
                if (has(sections,BOOK_SECTIONS)) {
                    for (int i = 0; i < books.size(); i++) {
                        Book book = books.get(i);
                        String name = safeName(member.isEmpty()?book.name:leaf(member));
                        BookContent.Fingerprint fingerprint;
                        if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
                        try (InputStream input = BookContent.open(context, book, member)) {
                            fingerprint = put(zip, has(sections,FILES)?payload(i):null, input, BookContent.MAX_BYTES);
                        }
                        JSONObject item = descriptor(fingerprint).put("name",name)
                            .put("copy",copyKey(context,book,fingerprint.hash));
                        if (has(sections, METADATA)) {
                            JSONArray groups = new JSONArray();
                            for (Map.Entry<String,Set<String>> group : shelves.groups.entrySet())
                                if (group.getValue().contains(book.identity)) groups.put(group.getKey());
                            item.put("edits",edits.transferFields(book.identity)).put("groups",groups)
                                .put("archived",shelves.archive.contains(book.identity))
                                .put("shelfRanks",shelves.exportRanks(book.identity));
                        }
                        if (has(sections, READING)) {
                            item.put("reading",portableRecords(records,recordKeys,book,member,
                                snapshot.getJSONObject("sources").optString(fingerprint.hash,"")));
                            item.put("status",remapStatus(status,book.identity,PORTABLE_STATUS));
                        }
                        entries.put(item);
                    }
                }
                JSONObject manifest = new JSONObject().put("format",FORMAT).put("version",words==null?1:2)
                    .put("sections",sections).put("books",entries);
                if (settings != null) manifest.put("settings",settings);
                if(words!=null){
                    byte[] data=VocabularyTransfer.encode(words);
                    manifest.put("vocabulary",descriptor(put(zip,WORDS,new ByteArrayInputStream(data),VocabularyTransfer.LIMIT)));
                }
                byte[] json = manifest.toString().getBytes(StandardCharsets.UTF_8);
                if (json.length > MAX_MANIFEST) throw new IOException();
                zip.putNextEntry(new ZipEntry(MANIFEST));
                zip.write(json);
                zip.closeEntry();
            }
            return archive;
        } catch (IOException | JSONException | RuntimeException failure) {
            archive.delete();
            throw failure;
        } finally {
            if (profile != null) profile.delete();
        }
    }

    private static BookContent.Fingerprint put(ZipOutputStream zip,String path,InputStream input,long limit) throws IOException {
        if (path == null) return BookContent.read(input,null,limit);
        zip.putNextEntry(new ZipEntry(path));
        BookContent.Fingerprint fingerprint = BookContent.read(input,zip,limit);
        zip.closeEntry();
        return fingerprint;
    }

    private static JSONObject descriptor(BookContent.Fingerprint file) throws JSONException {
        return new JSONObject().put("sha256",file.hash).put("size",file.length);
    }

    private static Map<String,List<String>> recordKeys(JSONObject records){
        Map<String,List<String>> result=new LinkedHashMap<>();
        for(Iterator<String> keys=records.keys();keys.hasNext();){
            String key=keys.next();
            int position=key.indexOf("position:");
            if(position<0)continue;
            int first=position+"position:".length(),last=first+36;
            if(key.length()>=last)result.computeIfAbsent(key.substring(first,last),ignored->new ArrayList<>()).add(key);
        }
        return result;
    }

    private static JSONObject portableRecords(JSONObject records,Map<String,List<String>> keys,Book book,String member,
                                               String source) throws JSONException {
        JSONObject result = new JSONObject();
        String id=book.readerId();
        for(String key:keys.getOrDefault(id,Collections.emptyList())){
            int first=key.indexOf(id),last=first+id.length();
            String suffix=key.substring(last);
            if(member.isEmpty())result.put(key.substring(0,first)+PORTABLE_ID+suffix,records.get(key));
            else if(suffix.equals(":"+member))result.put(key.substring(0,first)+PORTABLE_ID,records.get(key));
        }
        // If a grant was lost, recover missing fields only for identical bytes and the same member.
        String suffix = member.isEmpty() ? "" : ":"+member;
        if (source.length() == "position:".length()+36+suffix.length() && source.endsWith(suffix)) {
            for (String prefix : Arrays.asList("", "bookmarks:", "elapsed:")) {
                String portable = prefix+"position:"+PORTABLE_ID;
                if (!result.has(portable) && records.has(prefix+source))
                    result.put(portable, records.get(prefix+source));
            }
        }
        String entry = "archive-entry:"+id;
        if (member.isEmpty() && records.has(entry)) result.put("archive-entry:"+PORTABLE_ID,records.get(entry));
        return result;
    }

    private static JSONObject remapStatus(JSONObject source,String from,String to) throws JSONException {
        JSONObject result = new JSONObject();
        for (String prefix : Arrays.asList("progress:", "read:", ReadingStatus.DATES))
            if (source.has(prefix+from)) result.put(prefix+to,source.get(prefix+from));
        return result;
    }

    static Preview inspect(Context context,Uri uri,Map<String,Book> library) throws IOException, JSONException {
        File archive = File.createTempFile("pochitay-restore-", ".zip",context.getCacheDir());
        try {
            try (InputStream input = context.getContentResolver().openInputStream(uri);
                 OutputStream output = new FileOutputStream(archive)) {
                if (input == null) throw new FileNotFoundException();
                BookContent.read(input,output,MAX_ARCHIVE);
            }
            try (ZipFile zip = new ZipFile(archive)) {
                ZipEntry manifestFile = zip.getEntry(MANIFEST);
                if (manifestFile == null) {
                    if (zip.getEntry("settings.json") != null) return new Preview(archive);
                    throw new IOException("Missing transfer manifest");
                }
                JSONObject manifest;
                try (InputStream input = zip.getInputStream(manifestFile)) {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    BookContent.read(input,bytes,MAX_MANIFEST);
                    manifest = new JSONObject(new String(bytes.toByteArray(),StandardCharsets.UTF_8));
                }
                int sections = manifest.getInt("sections");
                boolean dictionary=has(sections,VOCABULARY);
                if (!FORMAT.equals(manifest.optString("format")) || manifest.optInt("version")!=(dictionary?2:1) || sections<=0 || sections>ALL)
                    throw new IOException("Unknown transfer format");
                JSONArray bookList = manifest.getJSONArray("books");
                if (bookList.length()>MAX_BOOKS || !has(sections,BOOK_SECTIONS) && bookList.length()!=0) throw new IOException();
                List<Item> items = new ArrayList<>(bookList.length());
                long total=0;
                Set<String> expected = new HashSet<>();
                expected.add(MANIFEST);
                VocabularyTransfer words=null;
                if(dictionary){
                    JSONObject descriptor=manifest.getJSONObject("vocabulary");
                    if(descriptor.getLong("size")>VocabularyTransfer.LIMIT)throw new IOException("Dictionary too large");
                    ByteArrayOutputStream bytes=new ByteArrayOutputStream();
                    verify(zip,WORDS,descriptor,bytes);
                    words=new VocabularyTransfer(context,bytes.toByteArray());
                    expected.add(WORDS);
                }
                if (has(sections,SETTINGS)) {
                    verify(zip,PROFILE,manifest.getJSONObject("settings"),null);
                    expected.add(PROFILE);
                }
                for (int i = 0; i < bookList.length(); i++) {
                    Item item = new Item(bookList.getJSONObject(i),i,sections);
                    items.add(item);
                    if (has(sections,FILES)) {
                        total+=item.json.getLong("size");
                        if(total>MAX_ARCHIVE)throw new IOException("Transfer is too large");
                        verify(zip,payload(i),item.json,null);
                        expected.add(payload(i));
                    }
                }
                Enumeration<? extends ZipEntry> files = zip.entries();
                while (files.hasMoreElements()) {
                    ZipEntry file = files.nextElement();
                    if (file.isDirectory() || !expected.remove(file.getName())) throw new IOException("Unexpected ZIP entry");
                }
                if (!expected.isEmpty()) throw new IOException("Missing ZIP entry");
                match(context,items,library.values());
                return new Preview(archive,sections,items,words);
            }
        } catch (IOException | JSONException | RuntimeException failure) {
            archive.delete();
            throw failure;
        }
    }

    private static void match(Context context,List<Item> items,Iterable<Book> books) throws IOException {
        Map<String,List<Item>> byHash = new LinkedHashMap<>();
        Set<Long> sizes = new HashSet<>();
        for (Item item : items) {
            byHash.computeIfAbsent(item.hash,ignored->new ArrayList<>()).add(item);
            sizes.add(item.json.optLong("size"));
        }
        if (byHash.isEmpty()) return;
        for (Book book : books) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            long size = book.isDocument()?book.size:new File(book.location).length();
            if (size>0 && !sizes.contains(size)) continue;
            try {
                List<Item> matches = byHash.get(BookContent.hash(context,book,""));
                if (matches != null) for (Item item : matches) item.matches.add(new Match(book,""));
            } catch (InterruptedIOException failure) {
                throw failure;
            } catch (IOException | SecurityException unavailable) {
                // The user can pick this source later.
            }
        }
        Map<String,List<Item>> unmatched = new LinkedHashMap<>();
        for(Item item:items)if(item.matches.isEmpty()&&!Book.extension(item.name).matches("zip|rar"))
            unmatched.computeIfAbsent(item.hash,ignored->new ArrayList<>()).add(item);
        if(!unmatched.isEmpty())for(Book book:books)if(book.type().equals("ZIP")){
            try(ZipInputStream zip=new ZipInputStream(BookMetadata.open(context,book))){
                for(ZipEntry entry;(entry=zip.getNextEntry())!=null;){
                    if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                    if(entry.isDirectory()||!Book.FORMATS.contains(Book.extension(entry.getName()))||
                        entry.getSize()>=0&&!sizes.contains(entry.getSize()))continue;
                    List<Item> matches=unmatched.get(BookContent.read(zip,null,BookContent.MAX_BYTES).hash);
                    if(matches!=null)for(Item item:matches)item.matches.add(new Match(book,entry.getName()));
                }
            }catch(InterruptedIOException interrupted){throw interrupted;}
            catch(IOException|SecurityException unavailable){/* This source can be selected again. */}
        }
        for(List<Item> copies:byHash.values()){
            Map<String,Integer> counts=new HashMap<>();
            Map<String,Match> byKey=new HashMap<>(),byName=new HashMap<>();
            Set<String> claimed=new HashSet<>(),keys=new HashSet<>();
            for(Match candidate:copies.get(0).matches){
                String key=copyKey(context,candidate.book,copies.get(0).hash);
                byKey.put(key,byKey.containsKey(key)?null:candidate);
                String name=candidate.entry.isEmpty()?candidate.book.name:leaf(candidate.entry);
                byName.put(name,byName.containsKey(name)?null:candidate);
            }
            for(Item item:copies){
                counts.merge(item.name,1,Integer::sum);
                if(!keys.add(item.copy))throw new IOException("Duplicate transfer copy");
                item.target=byKey.get(item.copy);
                if(item.target!=null)claimed.add(item.target.label());
            }
            for(Item item:copies){
                if(item.target!=null)continue;
                Match candidate=byName.get(item.name);
                if(candidate!=null&&counts.get(item.name)==1&&claimed.add(candidate.label()))item.target=candidate;
            }
            for(Item item:copies)if(item.target==null){
                item.matches.removeIf(candidate->claimed.contains(candidate.label()));
                if(copies.size()==1&&item.matches.size()==1)item.target=item.matches.get(0);
            }
        }
    }

    static void verify(ZipFile zip,String path,JSONObject expected,OutputStream output) throws IOException,JSONException {
        ZipEntry entry = zip.getEntry(path);
        long length = expected.getLong("size");
        if (entry==null || entry.isDirectory() || length<0 || length>BookContent.MAX_BYTES || entry.getSize()!=length)
            throw new IOException("Invalid transfer entry size");
        try (InputStream input = zip.getInputStream(entry)) {
            BookContent.Fingerprint actual = BookContent.read(input,output,length);
            if (actual.length!=length || !actual.hash.equals(expected.getString("sha256"))) throw new IOException("Transfer content mismatch");
        }
    }

    static void save(Context context,File archive,Uri uri) throws IOException {
        try (InputStream input = new FileInputStream(archive);
             OutputStream output = context.getContentResolver().openOutputStream(uri,"wt")) {
            if (output==null || BookContent.read(input,output,archive.length()).length!=archive.length()) throw new IOException();
        }
    }

    private static String payload(int index) { return "books/"+index; }

    private static String leaf(String name) { return name.substring(Math.max(name.lastIndexOf('/'),name.lastIndexOf('\\'))+1); }

    static String safeName(String name) throws IOException {
        if (!leaf(name).equals(name) || name.length()>250 || name.matches("(?s).*\\p{Cntrl}.*") ||
            !Book.FORMATS.contains(Book.extension(name))) throw new IOException("Invalid transfer book name");
        return name;
    }

    static final class Match {
        final Book book;
        final String entry;
        final String chosenHash;

        Match(Book book,String entry){this(book,entry,null);}

        Match(Book book,String entry,String chosenHash){this.book=book;this.entry=entry;this.chosenHash=chosenHash;}

        String label(){return book.identity+(entry.isEmpty()?"":" / "+entry);}
    }

    static final class Item {
        final JSONObject json;
        final String hash,name,copy;
        final int index;
        final List<Match> matches = new ArrayList<>();
        Match target;

        Item(JSONObject json,int index,int sections) throws JSONException,IOException {
            this.json=json;
            this.index=index;
            name=safeName(json.getString("name"));
            hash=json.getString("sha256");
            copy=json.has("copy")?json.getString("copy"):copyKey(hash,index+"\n"+name);
            if(!copy.matches("[0-9a-f]{64}"))throw new IOException("Invalid copy key");
            long size=json.getLong("size");
            if (!hash.matches("[0-9a-f]{64}") || size<0 || size>BookContent.MAX_BYTES) throw new IOException();
            if (has(sections,READING)) {
                JSONObject records=json.getJSONObject("reading");
                for (Iterator<String> keys=records.keys();keys.hasNext();) {
                    String key=keys.next();
                    if (!key.matches("(?:(?:bookmarks|elapsed):)?position:"+PORTABLE_ID+"(?::[\\s\\S]+)?") &&
                        !key.equals("archive-entry:"+PORTABLE_ID)) throw new IOException();
                }
                JSONObject status=ReadingStatus.validateBackup(json.getJSONObject("status"));
                if (remapStatus(status,PORTABLE_STATUS,PORTABLE_STATUS).length()!=status.length()) throw new IOException();
            }
            if (has(sections,METADATA)) {
                JSONObject edits=json.getJSONObject("edits");
                for (Iterator<String> keys=edits.keys();keys.hasNext();) {
                    String key=keys.next();
                    switch (key) {
                        case "title": case "author": case "series": case "seriesKey":
                            if (!(edits.get(key) instanceof String)) throw new IOException();
                            break;
                        case "volume":
                            if (!(edits.get(key) instanceof Number) || !Double.isFinite(edits.getDouble(key))) throw new IOException();
                            break;
                        default: throw new IOException();
                    }
                }
                JSONArray groups=json.getJSONArray("groups");
                for (int i=0;i<groups.length();i++)
                    if (!(groups.get(i) instanceof String) || groups.getString(i).trim().isEmpty()) throw new IOException();
                json.getBoolean("archived");
            }
        }

        void addRecords(JSONObject result,JSONObject verified,Match match) throws JSONException {
            JSONObject records=json.getJSONObject("reading");
            String id=match.book.readerId();
            if(changedEdition(match)){
                addUnlocatedNotes(result,records,id);
                return;
            }
            for (Iterator<String> keys=records.keys();keys.hasNext();) {
                String key=keys.next();
                int start=key.indexOf(PORTABLE_ID);
                String translated=key.substring(0,start)+id+key.substring(start+PORTABLE_ID.length());
                if(!match.entry.isEmpty()){
                    if(key.startsWith("archive-entry:"))continue;
                    translated+=":"+match.entry;
                }
                // A digest of the container cannot verify its individual ZIP members.
                if(key.equals("bookmarks:position:"+PORTABLE_ID))
                    verified.put(translated.substring("bookmarks:".length()),hash);
                Object value=records.get(key);
                if(!result.has(translated))result.put(translated,value instanceof JSONArray?new JSONArray(value.toString()):value);
                else if(value instanceof JSONArray)merge(result.getJSONArray(translated),(JSONArray)value);
            }
            if(!match.entry.isEmpty())result.put("archive-entry:"+id,match.entry);
        }

        boolean changedEdition(Match match){return match.chosenHash!=null&&!hash.equals(match.chosenHash);}

        private void addUnlocatedNotes(JSONObject result,JSONObject records,String id) throws JSONException {
            JSONArray notes=new JSONArray();
            for(Iterator<String> keys=records.keys();keys.hasNext();){
                Object value=records.get(keys.next());
                if(!(value instanceof JSONArray))continue;
                JSONArray bookmarks=(JSONArray)value;
                for(int i=0;i<bookmarks.length();i++){
                    JSONObject bookmark=bookmarks.getJSONObject(i);
                    String quote=bookmark.isNull("quote")?"":bookmark.optString("quote").trim();
                    String note=bookmark.isNull("note")?"":bookmark.optString("note").trim();
                    JSONArray tags=bookmark.optJSONArray("tags");
                    if(quote.isEmpty()&&note.isEmpty()&&(tags==null||tags.length()==0))continue;
                    String signature=hash+":"+bookmark;
                    JSONObject detached=new JSONObject(bookmark.toString()).put("position",new JSONObject().put("index",0).put("offset",0))
                        .put("transferId",java.util.UUID.nameUUIDFromBytes(signature.getBytes(StandardCharsets.UTF_8)).toString())
                        .put("unlocated",quote.isEmpty()?"missing":"search");
                    detached.remove("highlightCfi");
                    detached.remove("page");
                    notes.put(detached);
                }
            }
            String key="bookmarks:position:"+id;
            if(notes.length()==0)return;
            if(result.has(key))merge(result.getJSONArray(key),notes);else result.put(key,notes);
        }

        private static void merge(JSONArray target,JSONArray incoming) throws JSONException {
            Set<String> existing=new HashSet<>();
            for(int i=0;i<target.length();i++)existing.add(target.get(i).toString());
            for(int i=0;i<incoming.length();i++){
                Object value=incoming.get(i);
                if(existing.add(value.toString()))target.put(value);
            }
        }
    }

    static final class Preview implements AutoCloseable {
        final File archive;
        final int sections;
        final List<Item> items;
        final VocabularyTransfer words;
        final boolean legacy;
        final List<File> created = new ArrayList<>();
        final JSONObject reading = new JSONObject();
        final JSONObject verified = new JSONObject();
        int added, matched, missing, notes, conflicts;

        Preview(File archive) {
            this.archive=archive;
            sections=ALL;
            items=Collections.emptyList();
            words=null;
            legacy=true;
        }

        Preview(File archive,int sections,List<Item> items,VocabularyTransfer words) {
            this.archive=archive;
            this.sections=sections;
            this.items=items;
            this.words=words;
            legacy=false;
        }

        JSONObject validation() throws JSONException {
            JSONObject result = new JSONObject();
            for (Item item : items) {
                JSONObject reading = item.json.optJSONObject("reading");
                if (reading==null) continue;
                String id = new java.util.UUID(0,item.index+1L).toString();
                for (Iterator<String> keys=reading.keys();keys.hasNext();) {
                    String key=keys.next();
                    result.put(key.replaceFirst(PORTABLE_ID,id),reading.get(key));
                }
            }
            return result;
        }

        ReadingProfile settings(Context context,JSONObject snapshot,boolean install) throws IOException,JSONException {
            JSONObject defaults=snapshot.getJSONObject("defaults"),catalog=snapshot.getJSONObject("catalog");
            if (legacy) return ReadingProfile.read(context,new FileInputStream(archive),defaults,catalog,install,false);
            try (ZipFile zip=new ZipFile(archive)) {
                return ReadingProfile.read(context,zip.getInputStream(zip.getEntry(PROFILE)),defaults,catalog,install,true);
            }
        }

        void prepare(Context context,int chosen) throws JSONException,IOException {
            if(!has(chosen,BOOK_SECTIONS))return;
            try (ZipFile zip=new ZipFile(archive)) {
                for (Item item : items) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                    Match match=item.target;
                    if (match!=null) {
                        String expected=match.chosenHash==null?item.hash:match.chosenHash;
                        if(!expected.equals(BookContent.hash(context,match.book,match.entry)))throw new IOException("A matched book changed");
                        matched++;
                    }
                    if (match==null && item.matches.isEmpty() && has(chosen,FILES)) {
                        match=new Match(store(context,zip,item),"");
                        added++;
                    }
                    item.target=match;
                    if (match==null) missing++;
                    else if (has(chosen,READING)) item.addRecords(reading,verified,match);
                }
            }
        }

        private Book store(Context context,ZipFile zip,Item item) throws IOException,JSONException {
            File folder=new File(directory(context),item.copy);
            if (!folder.isDirectory() && !folder.mkdirs() && !folder.isDirectory()) throw new IOException();
            File file=new File(folder,item.name);
            if (file.exists()) {
                Book candidate=new Book(item.name,file.getAbsolutePath());
                if (!item.hash.equals(BookContent.hash(context,candidate,""))) throw new IOException("Existing import changed");
                return candidate;
            }
            AtomicFile atomic=new AtomicFile(file);
            FileOutputStream output=atomic.startWrite();
            try {
                verify(zip,payload(item.index),item.json,output);
                atomic.finishWrite(output);
                created.add(file);
            } catch (IOException | JSONException | RuntimeException failure) {
                atomic.failWrite(output);
                throw failure;
            }
            return new Book(item.name,file.getAbsolutePath());
        }

        void commit(Context context,int chosen,boolean preferLocal) throws JSONException {
            if(has(chosen,VOCABULARY)&&words!=null)words.commit(context);
            if(!has(chosen,BOOK_SECTIONS))return;
            LibraryShelves shelves=new LibraryShelves(context);
            BookEdits edits=new BookEdits(context);
            ReadingStatus statuses=new ReadingStatus(context);
            JSONObject current=statuses.backup();
            JSONObject incoming=new JSONObject();
            for (Item item : items) {
                if (item.target==null) {
                    if (item.matches.isEmpty()&&(chosen & (METADATA|READING))!=0) remember(context,item,chosen,preferLocal);
                    continue;
                }
                if (applyMetadata(item,item.target.book,shelves,edits,chosen)) conflicts++;
                if (has(chosen,READING)&&!item.changedEdition(item.target))
                    addStatus(item,item.target.book,current,incoming,preferLocal);
            }
            if (has(chosen,METADATA)) shelves.save();
            statuses.restoreBackup(incoming);
            if(!created.isEmpty())CloudSyncJob.filesAdded(context);
            created.clear();
            changed(context);
        }

        @Override public void close() {
            for (File file : created) file.delete();
            created.clear();
            archive.delete();
        }
    }

    private static boolean applyMetadata(Item item,Book book,LibraryShelves shelves,BookEdits edits,int sections) throws JSONException {
        if (!has(sections,METADATA)) return false;
        JSONArray groups=item.json.getJSONArray("groups");
        for (int i=0;i<groups.length();i++) {
            String group=shelves.groupFor(groups.getString(i));
            shelves.groups.computeIfAbsent(group,ignored->new LinkedHashSet<>()).add(book.identity);
        }
        shelves.importRanks(book.identity,item.json.optJSONObject("shelfRanks"));
        if (item.json.optBoolean("archived")) shelves.archive.add(book.identity);
        return edits.restoreTransferFields(book.identity,item.json.getJSONObject("edits"));
    }

    private static void addStatus(Item item,Book book,JSONObject current,JSONObject incoming,boolean preferLocal) throws JSONException {
        String identity=book.identity;
        if (!preferLocal || !current.has("progress:"+identity) && !current.has("read:"+identity) && !current.has(ReadingStatus.DATES+identity)) {
            JSONObject status=remapStatus(item.json.getJSONObject("status"),PORTABLE_STATUS,identity);
            for (Iterator<String> keys=status.keys();keys.hasNext();) {
                String key=keys.next();
                incoming.put(key,status.get(key));
            }
        }
    }

    private static SharedPreferences pending(Context context) {
        return context.getSharedPreferences("pending-library-transfer",Context.MODE_PRIVATE);
    }

    private static void remember(Context context,Item item,int chosen,boolean preferLocal) throws JSONException {
        JSONObject pending=new JSONObject().put("sections",chosen).put("preferLocal",preferLocal).put("book",item.json);
        String value=pending.toString();
        String key=item.hash+":"+java.util.UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8));
        pending(context).edit().putString(key,value).apply();
    }

    static final class Pending {
        final String key;
        final Item item;
        final int chosen;
        final boolean preferLocal;

        Pending(String key,String json) throws JSONException,IOException {
            this.key=key;
            JSONObject value=new JSONObject(json);
            chosen=value.getInt("sections");
            preferLocal=value.getBoolean("preferLocal");
            item=new Item(value.getJSONObject("book"),0,chosen);
        }

        void apply(Context context,Book book) throws JSONException {
            BookEdits edits=new BookEdits(context);
            LibraryShelves shelves=new LibraryShelves(context);
            applyMetadata(item,book,shelves,edits,chosen);
            if (has(chosen,METADATA)) shelves.save();
            if (has(chosen,READING)) {
                ReadingStatus statuses=new ReadingStatus(context);
                JSONObject incoming=new JSONObject();
                addStatus(item,book,statuses.backup(),incoming,preferLocal);
                statuses.restoreBackup(incoming);
            }
            pending(context).edit().remove(key).apply();
        }
    }

    static List<Pending> pendingMatches(Context context,Book book) throws IOException,JSONException {
        Map<String,?> saved=pending(context).getAll();
        if (saved.isEmpty()) return Collections.emptyList();
        String prefix=BookContent.hash(context,book,"")+":";
        List<Pending> matches=new ArrayList<>();
        for (Map.Entry<String,?> entry : saved.entrySet())
            if (entry.getKey().startsWith(prefix)) matches.add(new Pending(entry.getKey(),String.valueOf(entry.getValue())));
        if(matches.size()<=1)return matches;
        String key=copyKey(context,book,matches.get(0).item.hash);
        List<Pending> exact=new ArrayList<>(),named=new ArrayList<>();
        for(Pending pending:matches){
            if(pending.item.copy.equals(key))exact.add(pending);
            if(pending.item.name.equals(book.name))named.add(pending);
        }
        if(!exact.isEmpty())return exact;
        return named.size()==1?named:Collections.emptyList();
    }

    static boolean hasPending(Context context) {return !pending(context).getAll().isEmpty();}
}
