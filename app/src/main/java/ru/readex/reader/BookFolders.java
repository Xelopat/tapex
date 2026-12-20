package ru.readex.reader;

import android.content.Context;
import android.os.Build;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONException;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Caches directory contents independently of book metadata. */
final class BookFolders {
    private final AtomicFile file;
    private final Map<String,Contents> previous;
    private final Map<String,Contents> current=new HashMap<>();

    BookFolders(Context context,boolean reuseListings){
        // Include the supported extensions in the key so a new format invalidates old listings.
        List<String> formats=new ArrayList<>(Book.FORMATS);
        formats.sort(String::compareTo);
        file=new AtomicFile(new File(context.getCacheDir(),"book-folders-v1-"+formats.hashCode()));
        previous=reuseListings?readCache(file):null;
    }

    Contents read(File directory,boolean root){
        String path=directory.getAbsolutePath();
        StructStat stat=stat(path,root);
        if(stat==null||!OsConstants.S_ISDIR(stat.st_mode))return null;
        String stamp=stamp(stat);
        Contents cached=previous==null?null:previous.get(path);
        if(stamp!=null&&cached!=null&&cached.stamp.equals(stamp)){
            current.put(path,cached);
            return cached;
        }
        File[] children=directory.listFiles();
        if(children==null)return null;
        List<String> folders=new ArrayList<>(),books=new ArrayList<>();
        boolean complete=true;
        for(File child:children){
            StructStat attributes=stat(child.getAbsolutePath(),false);
            if(attributes==null){complete=false;continue;}
            if(OsConstants.S_ISDIR(attributes.st_mode))folders.add(child.getName());
            else if(OsConstants.S_ISREG(attributes.st_mode)&&Book.FORMATS.contains(Book.extension(child.getName())))
                books.add(child.getName());
        }
        Contents contents=new Contents(stamp,folders,books);
        if(stamp!=null&&complete){
            StructStat after=stat(path,root);
            if(after!=null&&stamp.equals(stamp(after)))current.put(path,contents);
        }
        return contents;
    }

    void save(){
        if(current.equals(previous))return;
        JSONArray entries=new JSONArray();
        current.forEach((path,contents)->entries.put(new JSONArray().put(path).put(contents.stamp)
            .put(new JSONArray(contents.folders)).put(new JSONArray(contents.books))));
        writeCache(file,entries);
    }

    static StructStat stat(String path,boolean followLinks){
        try{return followLinks?Os.stat(path):Os.lstat(path);}
        catch(ErrnoException|SecurityException unavailable){return null;}
    }

    private static String stamp(StructStat stat){
        // Filesystems with coarse timestamps can register multiple changes in the same tick.
        if(Build.VERSION.SDK_INT<27||stat.st_mtim.tv_nsec==0&&stat.st_ctim.tv_nsec==0)return null;
        return stat.st_dev+":"+stat.st_ino+":"+stat.st_mode+":"+stat.st_mtim.tv_sec+":"+stat.st_mtim.tv_nsec+":"+
            stat.st_ctim.tv_sec+":"+stat.st_ctim.tv_nsec;
    }

    private static synchronized Map<String,Contents> readCache(AtomicFile file){
        Map<String,Contents> contents=new HashMap<>();
        try{
            JSONArray entries=new JSONArray(new String(file.readFully(),StandardCharsets.UTF_8));
            for(int i=0;i<entries.length();i++){
                JSONArray entry=entries.getJSONArray(i);
                contents.put(entry.getString(0),new Contents(entry.getString(1),names(entry.getJSONArray(2)),names(entry.getJSONArray(3))));
            }
        }catch(IOException|JSONException invalid){contents.clear();}
        return contents;
    }

    private static synchronized void writeCache(AtomicFile file,JSONArray entries){
        FileOutputStream out=null;
        try{
            out=file.startWrite();
            out.write(entries.toString().getBytes(StandardCharsets.UTF_8));
            file.finishWrite(out);
        }catch(IOException failure){if(out!=null)file.failWrite(out);}
    }

    private static List<String> names(JSONArray array) throws JSONException {
        List<String> names=new ArrayList<>(array.length());
        for(int i=0;i<array.length();i++)names.add(array.getString(i));
        return names;
    }

    static final class Contents {
        final String stamp;
        final List<String> folders,books;
        Contents(String stamp,List<String> folders,List<String> books){
            this.stamp=stamp;
            this.folders=folders;
            this.books=books;
        }
    }
}
