package ru.readex.reader;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import org.json.JSONObject;

import java.io.*;
import java.security.MessageDigest;
import java.util.*;

/** Optional, immutable WebP packs. Neither scrolling nor decoding requires a cloud token. */
final class CloudPreviews {
    private static final int COUNT=32, LIMIT=16*1024, CACHE_LIMIT=32*1024*1024;
    static final int PACK_LIMIT=COUNT*(LIMIT+4);
    private final Context app;
    interface Store {
        boolean hasCovers(String hash);
        String putCovers(byte[] bytes)throws Exception;
        byte[] getCovers(String hash)throws Exception;
        void checkActive()throws IOException;
    }
    private final Store files;
    private final CatalogRules rules;
    private final Map<String,byte[]> pending=new LinkedHashMap<>();
    private final Map<JSONObject,String> entries=new LinkedHashMap<>();
    private boolean failed;

    CloudPreviews(Context app,Store files){
        this.app=app;
        this.files=files;
        rules=CatalogRules.load(app);
    }

    static String hash(byte[] bytes){
        try{return BookContent.hex(MessageDigest.getInstance("SHA-256").digest(bytes));}
        catch(java.security.NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}
    }

    static byte[] encode(Bitmap bitmap){
        if(bitmap==null)return null;
        float scale=Math.min(1f,Math.min(128f/bitmap.getWidth(),180f/bitmap.getHeight()));
        Bitmap small=Bitmap.createScaledBitmap(bitmap,Math.max(1,Math.round(bitmap.getWidth()*scale)),
            Math.max(1,Math.round(bitmap.getHeight()*scale)),true);
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        for(int quality:new int[]{75,50}){
            out.reset();
            if(small.compress(Bitmap.CompressFormat.WEBP,quality,out)&&out.size()>0&&out.size()<=LIMIT)
                return out.toByteArray();
        }
        return null;
    }

    void stage(Book book,JSONObject data,JSONObject old)throws Exception{
        String version=BookCovers.previewVersion(app,book);
        if(old!=null&&version.equals(old.optString("source"))&&
            (!old.has("image")||old.optString("image").matches("[a-f0-9]{64}")&&files.hasCovers(old.optString("pack")))){
            data.put("image",old.opt("image")).put("pack",old.opt("pack")).put("source",version);
            return;
        }
        if(failed)return;
        byte[] image;
        try{image=encode(BookCovers.load(app,book,rules));}
        catch(RuntimeException ignored){return;}
        if(image==null){
            data.put("source",version);
            return;
        }
        String id=hash(image);
        pending.put(id,image);
        entries.put(data,version);
        data.put("image",id);
        if(pending.size()==COUNT)flush();
    }

    void flush()throws Exception{
        if(pending.isEmpty())return;
        files.checkActive();
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        DataOutputStream pack=new DataOutputStream(out);
        for(byte[] image:pending.values()){
            pack.writeInt(image.length);
            pack.write(image);
        }
        try{
            String id=files.putCovers(out.toByteArray());
            for(Map.Entry<JSONObject,String> entry:entries.entrySet())
                entry.getKey().put("pack",id).put("source",entry.getValue());
        }catch(Exception unavailable){
            files.checkActive();
            failed=true;
            for(JSONObject data:entries.keySet())data.remove("image");
        }
        pending.clear();
        entries.clear();
    }

    private static File directory(Context context){return new File(context.getCacheDir(),"cloud-previews");}
    static void clear(Context context){
        File[] files=directory(context).listFiles();
        if(files!=null)for(File file:files)file.delete();
    }
    private static boolean valid(byte[] bytes){
        BitmapFactory.Options opts=new BitmapFactory.Options();
        opts.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(bytes,0,bytes.length,opts);
        return "image/webp".equals(opts.outMimeType)&&opts.outWidth>0&&opts.outWidth<=128&&
            opts.outHeight>0&&opts.outHeight<=180;
    }
    static Bitmap load(Context app,String id){
        if(id.isEmpty()||!id.matches("[0-9a-f]{64}"))return null;
        try(FileInputStream in=new FileInputStream(new File(directory(app),id))){
            byte[] bytes=BookMetadata.readBytes(in,LIMIT+1);
            if(bytes.length<=LIMIT&&valid(bytes)&&id.equals(hash(bytes)))return BitmapFactory.decodeByteArray(bytes,0,bytes.length);
        }catch(IOException ignored){}
        return null;
    }

    static Map<String,byte[]> unpack(byte[] bytes)throws IOException{
        DataInputStream input=new DataInputStream(new ByteArrayInputStream(bytes));
        Map<String,byte[]> images=new HashMap<>();
        int count=0;
        while(input.available()>0){
            int length=input.readInt();
            if(++count>COUNT||length<=0||length>LIMIT||length>input.available())throw new IOException();
            byte[] data=new byte[length];
            input.readFully(data);
            images.put(hash(data),data);
        }
        return images;
    }

    // Only keep images referenced by the current remote shelf. A failed preview
    // must not prevent a book from being listed, downloaded or opened.
    void preload(JSONObject remote)throws Exception{
        File dir=directory(app);
        Map<String,List<JSONObject>> missing=new LinkedHashMap<>();
        Map<String,File> cached=new HashMap<>();
        File[] existing=dir.listFiles();
        if(existing!=null)for(File f:existing)cached.put(f.getName(),f);
        Set<String> ready=new HashSet<>();
        long remaining=CACHE_LIMIT;
        for(Iterator<String> it=remote.keys();it.hasNext();){
            JSONObject data=remote.getJSONObject(it.next());
            data.remove("preview");
            String id=data.optString("image"),pack=data.optString("pack");
            if(!id.matches("[a-f0-9]{64}"))continue;
            File file=cached.remove(id);
            if(file!=null){
                long size=file.length();
                if(size>0&&size<=LIMIT&&size<=remaining){ready.add(id);remaining-=size;}
                else file.delete();
            }
            if(ready.contains(id))data.put("preview",id);
            else if(files.hasCovers(pack))missing.computeIfAbsent(pack,k->new ArrayList<>()).add(data);
        }
        for(File stale:cached.values())stale.delete();
        if(missing.isEmpty()||!dir.isDirectory()&&!dir.mkdirs())return;
        long budget=CACHE_LIMIT;
        int failures=0;
        for(Map.Entry<String,List<JSONObject>> entry:missing.entrySet()){
            files.checkActive();
            if(remaining<LIMIT||budget<=0||failures>=3)break;
            try{
                byte[] pack=files.getCovers(entry.getKey());
                budget-=pack.length;
                Map<String,byte[]> images=unpack(pack);
                for(JSONObject record:entry.getValue()){
                    String id=record.getString("image");
                    byte[] image=images.get(id);
                    if(image==null||image.length>remaining||!valid(image))continue;
                    if(!ready.contains(id)){
                        File temp=File.createTempFile("preview-",".part",dir);
                        try{
                            try(FileOutputStream out=new FileOutputStream(temp)){out.write(image);}
                            if(!temp.renameTo(new File(dir,id)))continue;
                        }finally{temp.delete();}
                        remaining-=image.length;
                        ready.add(id);
                    }
                    record.put("preview",id);
                }
            }catch(Exception ignored){files.checkActive();failures++;}
        }
    }
}
