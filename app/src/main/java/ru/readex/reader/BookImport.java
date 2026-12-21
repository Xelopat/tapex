package ru.readex.reader;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.AtomicFile;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.FileInputStream;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Enumeration;
import java.util.zip.CheckedInputStream;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import java.util.UUID;

final class BookImport {
    private static final long MAX_COPY_SIZE=512L*1024*1024;

    private static File directory(Context context){return new File(context.getFilesDir(),"opened-books");}

    private static File catalogDirectory(Context context){return new File(context.getFilesDir(),"catalog-books");}

    static boolean isLocalCopy(Context context,Book book){
        return directory(context).equals(new File(book.location).getParentFile())||isCatalogCopy(context,book);
    }

    static boolean isCatalogCopy(Context context,Book book){
        return book.location.contains("/catalog-books/")&&catalogDirectory(context).equals(new File(book.location).getParentFile());
    }

    static Book receive(Context context,InputStream input,long length,Opds.Entry entry,String format,List<Book> known) throws IOException {
        if(!Book.FORMATS.contains(format))throw new CatalogClient.Problem(R.string.net_bad_book);
        if(length>MAX_COPY_SIZE)throw new CatalogClient.Problem(R.string.net_limit);
        File directory=catalogDirectory(context);
        if(!directory.isDirectory()&&!directory.mkdirs())throw new IOException();
        File temp=File.createTempFile("catalog-",".part",context.getCacheDir());
        File payload=temp;
        try{
            BookContent.Fingerprint copy;
            try(FileOutputStream output=new FileOutputStream(temp)){
                copy=BookContent.read(input,output,MAX_COPY_SIZE);
            }
            if(copy.length==0||(length>=0&&length!=copy.length))
                throw new CatalogClient.Problem(R.string.net_bad_book);
            if(format.equals("cbz")||format.equals("zip")){
                // Some catalogs wrap one .cbz in an outer ZIP. Hash and store the actual
                // comic so that re-downloading a differently packed copy finds it again.
                try(ZipFile outer=new ZipFile(temp)){
                    ZipEntry comic=singleComic(outer);
                    if(comic!=null){
                        payload=File.createTempFile("comic-",".part",context.getCacheDir());
                        copy=extractComic(outer,comic,payload);
                        format="cbz";
                    }
                }catch(ZipException invalid){throw new CatalogClient.Problem(R.string.net_bad_book);}
            }
            if(!validBook(payload,format))throw new CatalogClient.Problem(R.string.net_bad_book);
            for(Book book:known){
                if((book.size>=0&&book.size!=copy.length)||!Book.extension(book.name).equals(format))continue;
                if(book.size<0&&book.isDocument()){
                    try(android.os.ParcelFileDescriptor fd=context.getContentResolver()
                            .openFileDescriptor(Uri.parse(book.location),"r")){
                        if(fd==null||fd.getStatSize()!=copy.length)continue;
                    }catch(IOException|RuntimeException missing){continue;}
                }
                try{
                    if(copy.hash.equals(BookContent.hash(context,book,"")))return book;
                }catch(InterruptedIOException interrupted){throw interrupted;}
                catch(IOException|SecurityException unreadable){/* Keep the accessible download. */}
            }
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            File target=new File(directory,copy.hash+"."+format);
            // The original download may have been edited in place since it was named.
            if(target.isFile()&&!copy.hash.equals(BookContent.hash(context,new Book(target.getName(),target.getPath()),"")))
                target=new File(directory,UUID.randomUUID()+"."+format);
            if(!target.isFile()&&!payload.renameTo(target)&&!target.isFile())throw new IOException();
            String name=entry.title.replaceAll("[/\\\\\\p{Cntrl}:*?\"<>|]"," ").trim();
            if(name.length()>90)name=name.substring(0,90);
            return new Book(name+"."+format,target.getAbsolutePath(),entry.title,entry.author,target.lastModified(),target.length());
        }finally{
            if(payload!=temp)payload.delete();
            temp.delete();
        }
    }

    // Leave ordinary multi-book ZIPs to the existing book picker. An archive
    // entry name is never used as a filesystem path.
    private static ZipEntry singleComic(ZipFile zip){
        ZipEntry comic=null;
        Enumeration<? extends ZipEntry> files=zip.entries();
        while(files.hasMoreElements()){
            ZipEntry entry=files.nextElement();
            String name=entry.getName();
            if(entry.isDirectory()||name.startsWith("__MACOSX/")||name.endsWith(".DS_Store"))continue;
            if(comic!=null||!"cbz".equals(Book.extension(name)))return null;
            comic=entry;
        }
        return comic;
    }

    private static BookContent.Fingerprint extractComic(ZipFile zip,ZipEntry comic,File file) throws IOException {
        if(comic.getSize()>MAX_COPY_SIZE)throw new CatalogClient.Problem(R.string.net_limit);
        if(comic.getSize()<=0)throw new CatalogClient.Problem(R.string.net_bad_book);
        try(CheckedInputStream in=new CheckedInputStream(zip.getInputStream(comic),new CRC32());
                FileOutputStream out=new FileOutputStream(file)){
            BookContent.Fingerprint copy=BookContent.read(in,out,MAX_COPY_SIZE);
            if(copy.length!=comic.getSize()||in.getChecksum().getValue()!=comic.getCrc())
                throw new CatalogClient.Problem(R.string.net_bad_book);
            return copy;
        }
    }

    private static boolean validComic(ZipFile zip) throws IOException {
        long remaining=MAX_COPY_SIZE;
        boolean page=false;
        Enumeration<? extends ZipEntry> files=zip.entries();
        while(files.hasMoreElements()){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            ZipEntry entry=files.nextElement();
            if(!BookCovers.isImage(entry))continue;
            long bytes=entry.getSize();
            if(bytes<=0)return false;
            if(bytes>remaining)throw new CatalogClient.Problem(R.string.net_limit);
            remaining-=bytes;
            if(!page){
                android.graphics.BitmapFactory.Options info=new android.graphics.BitmapFactory.Options();
                info.inJustDecodeBounds=true;
                try(InputStream in=zip.getInputStream(entry)){
                    android.graphics.BitmapFactory.decodeStream(in,null,info);
                }
                page=info.outWidth>0&&info.outHeight>0;
            }
        }
        return page;
    }

    private static boolean validBook(File file,String format) throws IOException {
        switch(format){
            case "epub":case "fbz":case "zip":case "cbz":case "fb3":case "docx":case "odt":
                try(ZipFile zip=new ZipFile(file)){
                    if(format.equals("cbz"))return validComic(zip);
                    if(format.equals("epub"))return zip.getEntry("META-INF/container.xml")!=null;
                    if(format.equals("fbz"))return zip.stream().anyMatch(e->Book.extension(e.getName()).equals("fb2"));
                    return zip.size()>0;
                }catch(java.util.zip.ZipException invalid){return false;}
        }
        byte[] head=new byte[4096];
        try(FileInputStream in=new FileInputStream(file)){
            int n=in.read(head);
            if(n<=0)return false;
            String text=new String(head,0,n,StandardCharsets.ISO_8859_1).replace("\0","").toLowerCase(Locale.ROOT);
            if(format.equals("pdf"))return text.contains("%pdf-");
            if(format.equals("fb2"))return text.contains("<fictionbook");
            return !text.contains("<!doctype html")&&!text.contains("<html");
        }
    }

    // Chrome can grant a temporary MediaStore URI for a file we can already
    // read in Download. Only accept paths supplied by the system provider.
    static Book downloadedFile(Context context,Book source){
        if(!source.isDocument())return null;
        Uri uri=Uri.parse(source.location);
        // The Downloads picker uses msf:<MediaStore id>. A numeric Downloads
        // provider id is a different namespace and must never be guessed.
        if("com.android.providers.downloads.documents".equals(uri.getAuthority())){
            String id=uri.getLastPathSegment();
            if(id==null||!id.matches("msf:[0-9]{1,19}"))return null;
            try{uri=MediaStore.Files.getContentUri("external",Long.parseLong(id.substring(4)));}
            catch(NumberFormatException invalid){return null;}
        }else if(!MediaStore.AUTHORITY.equals(uri.getAuthority())||uri.getLastPathSegment()==null||
                !uri.getLastPathSegment().matches("[0-9]{1,19}"))return null;
        try(Cursor row=context.getContentResolver().query(uri,
                new String[]{MediaStore.MediaColumns.DATA},null,null,null)){
            if(row==null||row.getCount()!=1||!row.moveToFirst()||row.isNull(0))return null;
            File root=Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).getCanonicalFile();
            File file=new File(row.getString(0)).getCanonicalFile();
            if(!file.toPath().startsWith(root.toPath())||!file.getName().equals(source.name)||
                    !file.isFile()||!file.canRead())return null;
            return new Book(file.getName(),file.getAbsolutePath());
        }catch(IOException|RuntimeException unavailable){return null;}
    }

    static Book keep(Context context,Book source) throws IOException {
        if(source.identity.startsWith("/")){
            File file=new File(source.identity);
            if(file.isFile()&&file.canRead())return new Book(source.name,source.identity);
        }
        File directory=directory(context);
        if(!directory.isDirectory()&&!directory.mkdirs())throw new IOException("Cannot create the book import directory");
        String key=UUID.nameUUIDFromBytes(source.location.getBytes(StandardCharsets.UTF_8)).toString();
        File file=new File(directory,key+"."+Book.extension(source.name));
        AtomicFile copy=new AtomicFile(file);
        try(InputStream input=BookMetadata.open(context,source)){
            FileOutputStream output=copy.startWrite();
            try{
                byte[] buffer=new byte[64*1024];
                long size=0;
                for(int count;(count=input.read(buffer))!=-1;){
                    if(Thread.currentThread().isInterrupted()||(size+=count)>MAX_COPY_SIZE)
                        throw new IOException("Book import interrupted or too large");
                    output.write(buffer,0,count);
                }
                copy.finishWrite(output);
            }catch(IOException|RuntimeException failure){
                copy.failWrite(output);
                throw failure;
            }
        }
        return new Book(source.name,file.getAbsolutePath());
    }
}
