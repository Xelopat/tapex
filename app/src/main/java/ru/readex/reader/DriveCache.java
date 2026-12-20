package ru.readex.reader;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Comparator;

/** Disposable private cache. A filename never substitutes for checking the bytes. */
final class DriveCache {
    private static final long MAX_BYTES=16L*1024*1024;
    private static final int MAX_FILES=512;
    private final File dir;
    private final int limit;

    DriveCache(File root,int limit){
        dir=new File(root,"drive-snapshots");
        this.limit=limit;
    }

    private File file(String account,String digest){
        return new File(dir,CloudPreviews.hash((account+"/"+digest).getBytes(StandardCharsets.UTF_8)));
    }
    byte[] get(String account,String digest){
        File f=file(account,digest);
        try{
            if(!f.isFile())return null;
            if(f.length()<=limit){
                byte[] data=Files.readAllBytes(f.toPath());
                if(digest.equals(CloudPreviews.hash(data))){
                    f.setLastModified(System.currentTimeMillis());
                    return data;
                }
            }
            f.delete();
        }catch(IOException|SecurityException ignored){}
        return null;
    }
    void put(String account,String digest,byte[] bytes){
        if(bytes.length>limit)return;
        File temp=null;
        try{
            if(!dir.isDirectory()&&!dir.mkdirs())return;
            temp=File.createTempFile("new-",".part",dir);
            Files.write(temp.toPath(),bytes);
            if(!temp.renameTo(file(account,digest)))return;
            temp=null;
            File[] files=dir.listFiles();
            if(files==null)return;
            Arrays.sort(files,Comparator.comparingLong(File::lastModified).reversed());
            long size=0;
            for(int i=0;i<files.length;i++){
                size+=files[i].length();
                if(i>=MAX_FILES||size>MAX_BYTES)files[i].delete();
            }
        }catch(IOException|SecurityException ignored){
            // A full cache partition must not abort an otherwise verified upload.
        }finally{if(temp!=null)temp.delete();}
    }
    static void clear(File root){
        File[] files=new File(root,"drive-snapshots").listFiles();
        if(files!=null)for(File f:files)f.delete();
    }
}
