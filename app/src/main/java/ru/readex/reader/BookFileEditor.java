package ru.readex.reader;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.Xml;
import org.xmlpull.v1.XmlPullParser;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

import static ru.readex.reader.BookXml.require;

/** All writes go to a sibling temporary file. The original is never opened for writing. */
final class BookFileEditor {
    static boolean supported(Book book){
        return book.identity.startsWith("/")&&Arrays.asList("fb2","fbz","zip","epub","cbz").contains(Book.extension(book.name));
    }

    static final class Draft implements AutoCloseable {
        final Book original,updated;
        final File target,temp;
        final String before,after,member,originalFileHash,editedFileHash;
        final long modified,size;
        Draft(Book original,Book updated,File target,File temp,String before,String after,String member,String originalFileHash,String editedFileHash){
            this.originalFileHash=originalFileHash;this.editedFileHash=editedFileHash;
            this.original=original;this.updated=updated;this.target=target;this.temp=temp;
            this.before=before;this.after=after;this.member=member;
            modified=target.lastModified();size=target.length();
        }
        void commit() throws IOException {
            require(!Thread.currentThread().isInterrupted()&&target.length()==size&&target.lastModified()==modified
                    &&originalFileHash.equals(hash(target,"")));
            Files.move(temp.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }
        @Override public void close(){temp.delete();}
    }

    private static String hash(File file,String member) throws IOException {
        if(member.isEmpty())try(InputStream in=new FileInputStream(file)){
            return BookContent.read(in,null,BookContent.MAX_BYTES).hash;
        }
        try(ZipFile zip=new ZipFile(file);InputStream in=zip.getInputStream(zip.getEntry(member))){
            return BookContent.read(in,null,BookContent.MAX_BYTES).hash;
        }
    }

    static Draft prepare(Context context,Book book,BookXml edit,CatalogRules rules) throws Exception {
        require(supported(book));
        File file=new File(book.identity);
        require(file.isFile()&&file.canWrite()&&!Files.isSymbolicLink(file.toPath()));
        String format=Book.extension(book.name);
        long modified=file.lastModified(),size=file.length();
        require(size>0&&size<=BookContent.MAX_BYTES&&(!book.isDocument()||file.getCanonicalPath().equals(file.getPath())));
        if(book.size>0)require(book.size==size);
        if(book.modified>0&&!book.isDocument())require(book.modified==modified);
        String member="";
        if(format.equals("zip"))try(ZipFile zip=new ZipFile(file)){
            member=singleFb2(zip).getName();
        }
        // Reading progress is tied to the selected ZIP member. Copies and concurrent edits
        // must be checked against the entire archive, including its other entries.
        String originalFileHash=hash(file,"");
        String before=member.isEmpty()?originalFileHash:hash(file,member);
        if(book.isDocument())require(originalFileHash.equals(BookContent.hash(context,book,"")));
        File temp=File.createTempFile(".tapex-",".part",file.getParentFile());
        try{
            try(FileOutputStream fileOut=new FileOutputStream(temp);BufferedOutputStream out=new BufferedOutputStream(fileOut)){
                if(format.equals("fb2"))edit.fb2(file,out);
                else archive(context,file,format,edit,out);
                out.flush();fileOut.getFD().sync();
            }
            if(temp.lastModified()==modified&&temp.length()==size)require(temp.setLastModified(modified+2000));
            if(format.equals("fb2"))try(InputStream in=new FileInputStream(temp)){validateFb2(in);}
            else verifyZip(temp,format);
            Book result=BookMetadata.read(context,new Book(book.name,temp.getAbsolutePath()),rules);
            if(edit.title!=null)require(result.title.equals(edit.title));
            if(edit.author!=null)require(result.author.equals(edit.author.replaceAll("\\s*;\\s*",", ")));
            if(edit.series!=null)require(result.series.equals(edit.series)&&
                    result.volume==(edit.volume.isEmpty()?0:Double.parseDouble(edit.volume)));
            if(edit.cover!=null){
                Bitmap cover=BookCovers.original(context,result,rules);
                require(cover!=null);
                cover.recycle();
            }
            String editedFileHash=hash(temp,"");
            String after=member.isEmpty()?editedFileHash:hash(temp,member);
            require(file.lastModified()==modified&&file.length()==size);
            Book updated=new Book(book.name,book.location,result.title,result.author,temp.lastModified(),temp.length(),fingerprint(editedFileHash),
                    result.series,result.volume,"",book.addedAt).withOpenedAt(book.openedAt);
            return new Draft(book,updated,file,temp,before,after,member,originalFileHash,editedFileHash);
        }catch(Exception|Error failure){temp.delete();throw failure;}
    }

    private static String fingerprint(String hex){
        byte[] digest=new byte[hex.length()/2];
        for(int i=0;i<digest.length;i++)digest[i]=(byte)Integer.parseInt(hex.substring(i*2,i*2+2),16);
        return Base64.getEncoder().encodeToString(digest);
    }

    private static ZipEntry singleFb2(ZipFile zip) throws IOException {
        ZipEntry result=null;
        Enumeration<? extends ZipEntry> entries=zip.entries();
        while(entries.hasMoreElements()){
            ZipEntry e=entries.nextElement();
            if(e.isDirectory()||e.getName().startsWith("__MACOSX/"))continue;
            String ext=Book.extension(e.getName());
            if(ext.equals("fb2")){require(result==null);result=e;}
            else if(Book.FORMATS.contains(ext))throw new IOException("Multiple books in archive");
        }
        require(result!=null);
        return result;
    }

    private static void validateFb2(InputStream input) throws Exception {
        XmlPullParser xml=Xml.newPullParser();
        xml.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false);
        xml.setInput(input,null);
        int art=0;
        boolean body=false;
        for(int token=xml.next();token!=XmlPullParser.END_DOCUMENT;token=xml.next()){
            if(token!=XmlPullParser.START_TAG)continue;
            if(xml.getDepth()==2&&xml.getName().equals("body"))body=true;
            if(xml.getName().equals("binary")&&"tapex-editor-cover.jpg".equals(xml.getAttributeValue(null,"id")))art++;
        }
        require(body&&art<=1);
    }

    private static void verifyZip(File file,String format) throws Exception {
        try(ZipFile zip=new ZipFile(file)){
            byte[] buffer=new byte[65536];
            Enumeration<? extends ZipEntry> entries=zip.entries();
            while(entries.hasMoreElements()){
                ZipEntry entry=entries.nextElement();
                if(entry.isDirectory())continue;
                CRC32 crc=new CRC32();
                try(InputStream in=zip.getInputStream(entry)){
                    for(int n;(n=in.read(buffer))!=-1;)crc.update(buffer,0,n);
                }
                require(crc.getValue()==entry.getCrc());
                if((format.equals("fbz")||format.equals("zip"))&&Book.extension(entry.getName()).equals("fb2"))
                    try(InputStream in=zip.getInputStream(entry)){validateFb2(in);}
            }
        }
    }

    private static void put(ZipOutputStream out,String name,byte[] bytes) throws IOException {
        ZipEntry e=new ZipEntry(name);
        e.setTime(315619200000L); // Rewriting identical copies must yield identical bytes.
        if("mimetype".equals(name)){
            CRC32 crc=new CRC32();crc.update(bytes);
            e.setMethod(ZipEntry.STORED);e.setSize(bytes.length);e.setCompressedSize(bytes.length);e.setCrc(crc.getValue());
        }
        out.putNextEntry(e);out.write(bytes);out.closeEntry();
    }
    private static void archive(Context context,File file,String format,BookXml edit,OutputStream output) throws Exception {
        try(ZipFile zip=new ZipFile(file);ZipOutputStream out=new ZipOutputStream(new FilterOutputStream(output){
            @Override public void write(byte[] b,int off,int len)throws IOException{out.write(b,off,len);}
            @Override public void close()throws IOException{flush();}
        })){
            require(zip.size()<=30000&&zip.getEntry("META-INF/signatures.xml")==null&&zip.getEntry("META-INF/encryption.xml")==null);
            out.setLevel(Deflater.BEST_SPEED);
            BookXml.Package data=null;
            String fb2=null;
            if(format.equals("epub")){
                data=edit.epub(zip);
                put(out,"mimetype","application/epub+zip".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            }else if(format.equals("cbz"))data=edit.comic(zip);
            else fb2=singleFb2(zip).getName();
            long remaining=BookContent.MAX_BYTES;
            Enumeration<? extends ZipEntry> entries=zip.entries();
            while(entries.hasMoreElements()){
                ZipEntry entry=entries.nextElement();
                String name=entry.getName();
                if(format.equals("epub")&&name.equals("mimetype"))continue;
                if(data!=null&&(name.equals(data.path)||name.equals(data.artwork)))continue;
                require(entry.getSize()>=0&&entry.getSize()<=remaining);
                remaining-=entry.getSize();
                ZipEntry copy=new ZipEntry(name);
                copy.setTime(entry.getTime()>0?entry.getTime():315619200000L);
                out.putNextEntry(copy);
                try(InputStream raw=zip.getInputStream(entry);CheckedInputStream input=new CheckedInputStream(raw,new CRC32())){
                    if(name.equals(fb2)){
                        File unpacked=File.createTempFile("edit-",".fb2",context.getCacheDir());
                        try{
                            try(OutputStream target=new FileOutputStream(unpacked)){
                                BookContent.read(input,target,entry.getSize());
                            }
                            edit.fb2(unpacked,out);
                        }finally{unpacked.delete();}
                    }else BookContent.read(input,out,entry.getSize());
                    require(input.getChecksum().getValue()==entry.getCrc());
                }
                out.closeEntry();
            }
            if(data!=null){
                put(out,data.path,data.xml);
                if(data.artwork!=null)put(out,data.artwork,edit.image(data.png));
            }
            out.finish();
        }
    }
}
