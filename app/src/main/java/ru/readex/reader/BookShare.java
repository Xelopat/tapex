package ru.readex.reader;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class BookShare extends ContentProvider {
    private static final String AUTHORITY=BuildConfig.APPLICATION_ID+".share";
    private static final long TOKEN_LIFETIME=24*60*60*1000L;

    private static SharedPreferences shares(Context context){
        return context.getSharedPreferences("book-shares",Context.MODE_PRIVATE);
    }

    static void openChooser(Activity activity,Book book){
        try{prepare(activity,Collections.singletonList(book),false).choose(activity);}
        catch(IOException|SecurityException failure){
            Toast.makeText(activity,failureMessage(failure),Toast.LENGTH_SHORT).show();
        }
    }

    static int failureMessage(Exception failure){
        return failure instanceof FileNotFoundException||failure instanceof SecurityException?
            R.string.book_file_unavailable:R.string.prepare_share_failed;
    }

    static Transfer prepare(Context context,List<Book> books,boolean archive) throws IOException {
        if(books.isEmpty())throw new FileNotFoundException();
        File packed=archive?pack(context,books):null;
        try{
            List<Book> files=archive?Collections.singletonList(new Book("tapex-books.zip",packed.getAbsolutePath())):books;
            return register(context,files,packed);
        }catch(IOException|RuntimeException failure){
            if(packed!=null)packed.delete();
            throw failure;
        }
    }

    static Transfer shareCard(Context context,android.graphics.Bitmap card,int year) throws IOException {
        return shareImage(context,card,"tapex-"+year+".png");
    }

    static Transfer shareImage(Context context,android.graphics.Bitmap card,String name) throws IOException {
        File directory=archiveDirectory(context);
        if(!directory.isDirectory()&&!directory.mkdirs())throw new IOException();
        File file=File.createTempFile("card-",".png",directory);
        try{
            try(FileOutputStream output=new FileOutputStream(file)){
                if(!card.compress(android.graphics.Bitmap.CompressFormat.PNG,100,output))throw new IOException();
            }
            return register(context,Collections.singletonList(new Book(name,file.getAbsolutePath())),file);
        }catch(IOException|RuntimeException failure){
            file.delete();
            throw failure;
        }
    }

    static Transfer shareTransfer(Context context,File file) throws IOException {
        File directory=archiveDirectory(context);
        if(!directory.isDirectory()&&!directory.mkdirs())throw new IOException();
        File shared=File.createTempFile("tapex-transfer-",".zip",directory);
        try{
            if(!file.renameTo(shared))throw new IOException();
            return register(context,Collections.singletonList(new Book("tapex-transfer.zip",shared.getAbsolutePath())),shared);
        }catch(IOException|RuntimeException failure){
            shared.delete();
            throw failure;
        }
    }

    private static synchronized Transfer register(Context context,List<Book> files,File packed) throws IOException {
        long now=System.currentTimeMillis();
        SharedPreferences prefs=shares(context);
        SharedPreferences.Editor edit=prefs.edit();
        for(Map.Entry<String,?> entry:prefs.getAll().entrySet()){
            JSONArray saved=parse(entry.getValue());
            if(saved==null||saved.optLong(4)<=now){
                edit.remove(entry.getKey());
                if(saved!=null)deleteArchivedShare(context,saved.optString(1));
            }
        }
        List<String> tokens=new ArrayList<>(files.size());
        ArrayList<Uri> uris=new ArrayList<>(files.size());
        ClipData clips=null;
        String mime=mimeType(files.get(0).name);
        for(Book book:files){
            long size=book.size;
            if(!book.isDocument()){
                File file=new File(book.location);
                if(!file.isFile()||!file.canRead())throw new FileNotFoundException(book.name);
                size=file.length();
            }
            String type=mimeType(book.name);
            mime=commonType(mime,type);
            String token=UUID.randomUUID().toString();
            JSONArray saved=new JSONArray().put(book.name).put(book.location).put(size).put(type).put(now+TOKEN_LIFETIME);
            edit.putString(token,saved.toString());
            Uri uri=new Uri.Builder().scheme("content").authority(AUTHORITY).appendPath("book").appendPath(token).build();
            if(clips==null)clips=ClipData.newRawUri(book.name,uri);else clips.addItem(new ClipData.Item(uri));
            uris.add(uri);
            tokens.add(token);
        }
        if(!edit.commit())throw new IOException("Could not register shared files");
        boolean multiple=uris.size()>1;
        Intent send=new Intent(multiple?Intent.ACTION_SEND_MULTIPLE:Intent.ACTION_SEND).setType(mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if(multiple)send.putParcelableArrayListExtra(Intent.EXTRA_STREAM,uris);else send.putExtra(Intent.EXTRA_STREAM,uris.get(0));
        send.setClipData(clips);
        return new Transfer(send,tokens,packed,multiple);
    }

    private static String commonType(String first,String second){
        if(first.equals(second))return first;
        String family=first.substring(0,first.indexOf('/'));
        return second.startsWith(family+"/")?family+"/*":"*/*";
    }

    private static File archiveDirectory(Context context){return new File(context.getCacheDir(),"shared-book-archives");}

    private static void deleteArchivedShare(Context context,String path){
        File file=new File(path);
        if(archiveDirectory(context).equals(file.getParentFile()))file.delete();
    }

    private static File pack(Context context,List<Book> books) throws IOException {
        File directory=archiveDirectory(context);
        if(!directory.isDirectory()&&!directory.mkdirs()&&!directory.isDirectory())throw new IOException("No share cache directory");
        File archive=File.createTempFile("readex-",".zip",directory);
        byte[] buffer=new byte[64*1024];
        Set<String> names=new HashSet<>();
        try(ZipOutputStream zip=new ZipOutputStream(new FileOutputStream(archive))){
            zip.setLevel(Deflater.BEST_SPEED);
            for(Book book:books){
                try(InputStream input=BookMetadata.open(context,book)){
                    zip.putNextEntry(new ZipEntry(entryName(book.name,names)));
                    for(int size;(size=input.read(buffer))!=-1;){
                        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                        zip.write(buffer,0,size);
                    }
                    zip.closeEntry();
                }
            }
        }catch(IOException|RuntimeException failure){
            archive.delete();
            throw failure;
        }
        return archive;
    }

    private static String entryName(String original,Set<String> names){
        String path=original.replace('\\','/');
        String name=path.substring(path.lastIndexOf('/')+1).replace('\u0000','_');
        if(name.isEmpty()||name.equals(".")||name.equals(".."))name="book";
        int dot=Book.extension(name).equals("fbz")&&name.toLowerCase(Locale.ROOT).endsWith(".fb2.zip")?
            name.length()-8:name.lastIndexOf('.');
        String base=dot>0?name.substring(0,dot):name;
        String extension=dot>0?name.substring(dot):"";
        for(int i=2;!names.add(Normalizer.normalize(name,Normalizer.Form.NFC).toLowerCase(Locale.ROOT));i++)
            name=base+" ("+i+")"+extension;
        return name;
    }

    static final class Transfer {
        final Intent send;
        private final List<String> tokens;
        private final File archive;
        private final boolean multiple;

        Transfer(Intent send,List<String> tokens,File archive,boolean multiple){
            this.send=send;this.tokens=tokens;this.archive=archive;this.multiple=multiple;
        }

        void choose(Activity activity){
            choose(activity,multiple?R.string.share_selection:R.string.share_book);
        }
        void choose(Activity activity,int title){
            try{activity.startActivity(Intent.createChooser(send,activity.getString(title)));}
            catch(ActivityNotFoundException e){
                discard(activity);
                Toast.makeText(activity,R.string.no_sharing_app,Toast.LENGTH_SHORT).show();
            }
        }

        void discard(Context context){
            SharedPreferences.Editor edit=shares(context).edit();
            for(String token:tokens)edit.remove(token);
            edit.apply();
            if(archive!=null)archive.delete();
        }
    }

    private static String mimeType(String name){
        String extension=name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);
        switch(extension){
            case "epub":return "application/epub+zip";
            case "fb2":return "application/x-fictionbook+xml";
            case "zip":return "application/zip";
            case "mobi":case "azw":case "azw3":return "application/x-mobipocket-ebook";
            default:
                String type=MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension);
                return type==null?"application/octet-stream":type;
        }
    }
    private static JSONArray parse(Object value){
        if(!(value instanceof String))return null;
        try{return new JSONArray((String)value);}
        catch(JSONException e){return null;}
    }
    private JSONArray find(Uri uri){
        if(!AUTHORITY.equals(uri.getAuthority())||uri.getPathSegments().size()!=2
                ||!"book".equals(uri.getPathSegments().get(0)))return null;
        JSONArray share=parse(shares(getContext()).getString(uri.getLastPathSegment(),null));
        return share!=null&&share.optLong(4)>System.currentTimeMillis()?share:null;
    }
    @Override public boolean onCreate(){return true;}
    @Override public String getType(Uri uri){
        JSONArray share=find(uri);
        return share==null?null:share.optString(3);
    }
    @Override public Cursor query(Uri uri,String[] projection,String selection,String[] selectionArgs,String sortOrder){
        JSONArray share=find(uri);
        if(share==null)return null;
        String[] columns=projection==null?new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE}:projection;
        MatrixCursor cursor=new MatrixCursor(columns,1);
        Object[] row=new Object[columns.length];
        for(int i=0;i<columns.length;i++){
            if(OpenableColumns.DISPLAY_NAME.equals(columns[i]))row[i]=share.optString(0);
            if(OpenableColumns.SIZE.equals(columns[i])&&share.optLong(2,-1)>=0)row[i]=share.optLong(2);
        }
        cursor.addRow(row);
        return cursor;
    }
    @Override public ParcelFileDescriptor openFile(Uri uri,String mode)throws FileNotFoundException{
        JSONArray share=find(uri);
        if(share==null||!"r".equals(mode))throw new FileNotFoundException();
        String source=share.optString(1);
        if(source.startsWith("content://")){
            try{
                ParcelFileDescriptor descriptor=getContext().getContentResolver().openFileDescriptor(Uri.parse(source),"r");
                if(descriptor!=null)return descriptor;
            }catch(SecurityException ignored){}
            throw new FileNotFoundException();
        }
        File file=new File(source);
        if(!file.isFile())throw new FileNotFoundException();
        return ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY);
    }
    @Override public Uri insert(Uri uri,ContentValues values){throw new UnsupportedOperationException();}
    @Override public int update(Uri uri,ContentValues values,String selection,String[] selectionArgs){throw new UnsupportedOperationException();}
    @Override public int delete(Uri uri,String selection,String[] selectionArgs){throw new UnsupportedOperationException();}
}
