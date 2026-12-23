package ru.readex.reader;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.format.Formatter;
import android.widget.Toast;
import org.json.*;
import java.util.*;
import java.io.*;
import java.util.zip.*;
import java.nio.charset.StandardCharsets;

/** Cached inventory is only for presentation. Each mutation is verified again during sync. */
final class CloudStorage {
    static String size(Context c,long bytes){return Formatter.formatShortFileSize(c,bytes);}
    static String hash(SharedPreferences p,Book book){
        return book instanceof CloudLibrary.Remote?((CloudLibrary.Remote)book).digest:
            CatalogState.read(p,CatalogState.KNOWN).optString(book.readerId());
    }
    static String syncedDigest(SharedPreferences p,List<Book> files,JSONObject labels){
        if(!p.contains(CloudSync.TYPE)||!CloudLibrary.listed(p))return "";
        Set<String> synced=p.getStringSet(CloudLibrary.SYNCED,Collections.emptySet());
        JSONObject known=CatalogState.read(p,CatalogState.KNOWN);
        for(Book file:files){
            String stamp=CloudLibrary.stamp(file);
            JSONObject edited=labels.optJSONObject(stamp);
            if(edited==null&&!synced.contains(stamp))continue;
            String digest=edited==null?known.optString(file.readerId()):edited.optString("digest");
            if(hasFile(p,digest))return digest;
        }
        return "";
    }
    static boolean hasFile(SharedPreferences p,String digest){
        if(digest.isEmpty()||!p.contains(CloudSync.TYPE)||!CloudLibrary.listed(p))return false;
        JSONObject data=CatalogState.read(p,CloudLibrary.INVENTORY).optJSONObject(digest);
        return data!=null&&data.optBoolean("downloadable");
    }
    static void removeDriveCopy(Surface host,String digest,String title,Runnable refresh){
        SharedPreferences p=CloudSync.prefs(host);
        if(!hasFile(p,digest))return;
        confirm(host,p.getString("device",""),digest,title,CatalogState.DRIVE,null,R.string.catalog_drive_hint,refresh);
    }
    static void menu(Surface host,String h,String title,Runnable local,Runnable refresh){
        SharedPreferences p=CloudSync.prefs(host);
        JSONObject data=CatalogState.read(p,CloudLibrary.INVENTORY).optJSONObject(h);
        if(data==null){if(local!=null)local.run();return;}
        List<String> options=new ArrayList<>();
        List<Runnable> actions=new ArrayList<>();
        String device=p.getString("device","");
        if(local!=null){options.add(host.getString(R.string.delete_from_device));actions.add(local);}
        String mode=CatalogState.mode(CatalogState.read(p,CatalogState.SEEN),h);
        if(data.optBoolean("downloadable")){
            options.add(host.getString(R.string.catalog_drive));
            actions.add(()->confirm(host,device,h,title,CatalogState.DRIVE,null,R.string.catalog_drive_hint,refresh));
        }else if(CatalogState.DRIVE.equals(mode)){
            options.add(host.getString(R.string.catalog_restore));
            actions.add(()->confirm(host,device,h,title,CatalogState.RESTORE,null,R.string.catalog_restore_hint,refresh));
        }
        if(CatalogState.JOIN.equals(mode)){
            options.add(host.getString(R.string.catalog_separate));
            actions.add(()->confirm(host,device,h,title,CatalogState.RESTORE,null,R.string.catalog_separate_hint,refresh));
        }
        options.add(host.getString(R.string.catalog_all));
        actions.add(()->confirm(host,device,h,title,CatalogState.ALL,null,R.string.catalog_all_hint,refresh));
        host.dialog().setTitle(title).setItems(options.toArray(new String[0]),(d,i)->actions.get(i).run())
            .setNegativeButton(android.R.string.cancel,null).show();
    }
    static void confirm(Surface host,String device,String h,String title,String mode,String to,int hint,Runnable refresh){
        host.dialog().setTitle(title).setMessage(hint).setNegativeButton(android.R.string.cancel,null)
            .setPositiveButton(CatalogState.ALL.equals(mode)?R.string.catalog_all:CatalogState.DRIVE.equals(mode)?R.string.drive_remove_confirm:R.string.apply,(d,w)->{
                if(CloudSync.active()||!device.equals(CloudSync.prefs(host).getString("device",""))){
                    Toast.makeText(host,R.string.sync_paused,Toast.LENGTH_SHORT).show();return;
                }
                try{
                    CatalogState.queue(host,h,mode,to);
                    Toast.makeText(host,R.string.catalog_queued,Toast.LENGTH_SHORT).show();
                    refresh.run();
                }catch(JSONException bad){Toast.makeText(host,R.string.sync_invalid,Toast.LENGTH_LONG).show();}
            }).show();
    }
    static final class Summary {
        int count,existing;
        long bytes,total;
        Summary(Context context,Set<String> selected)throws Exception{
            CloudLibrary books=new CloudLibrary(context);
            books.index(null);
            SharedPreferences p=CloudSync.prefs(context);
            JSONObject files=CatalogState.read(p,CloudLibrary.INVENTORY),ops=CatalogState.read(p,CatalogState.SEEN);
            Set<String> excluded=CloudPrivacy.excluded(context);
            for(String h:books.local.keySet()){
                if(excluded.contains(h)||selected!=null&&!selected.contains(h)||
                    Arrays.asList(CatalogState.ALL,CatalogState.DRIVE,CatalogState.EDIT).contains(CatalogState.mode(ops,h)))continue;
                long length=books.local.get(h).get(0).size;
                if(length<=0)continue;
                count++;total+=length;
                if(files.has(h)&&files.getJSONObject(h).optBoolean("downloadable"))existing++;
                else bytes+=length;
            }
        }
    }

    // Only a hint for explicit review. Never transmit text or use samples as proof of equality.
    static String sample(Context context,Book book){
        String ext=Book.extension(book.name);
        if(!Arrays.asList("fb2","fbz","epub","txt","html","htm","xhtml").contains(ext))return "";
        try(InputStream in=BookContent.open(context,book,"")){
            if(ext.equals("fbz")||ext.equals("epub")){
                try(ZipInputStream zip=new ZipInputStream(in)){
                    long budget=2048*1024;
                    for(int i=0;i<80&&budget>0;i++){
                        ZipEntry e=zip.getNextEntry();
                        if(e==null)break;
                        boolean text=e.getName().toLowerCase(Locale.ROOT).matches(".*\\.(fb2|x?html?)");
                        ByteArrayOutputStream data=new ByteArrayOutputStream();
                        byte[] bytes=new byte[8192];
                        for(int n;(n=zip.read(bytes))>0;){
                            budget-=n;
                            if(text)data.write(bytes,0,n);
                            if(text&&data.size()>=65536||budget<=0)break;
                        }
                        if(text){String value=normalized(data.toByteArray());if(!value.isEmpty())return value;}
                        if(data.size()>=65536)break;
                    }
                }
                return "";
            }
            byte[] data=new byte[65536];int at=0;
            while(at<data.length){int n=in.read(data,at,data.length-at);if(n<=0)break;at+=n;}
            return normalized(Arrays.copyOf(data,at));
        }catch(Exception ignored){return "";}
    }
    static String normalized(byte[] sample){
        String value=new String(sample,StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
        int start=value.indexOf("<body");
        if(start>=0)value=value.substring(start);
        StringBuilder text=new StringBuilder();
        boolean tag=false;
        for(int i=0;i<value.length()&&text.length()<1600;i++){
            char ch=value.charAt(i);
            if(ch=='<')tag=true;
            if(!tag&&Character.isLetterOrDigit(ch))text.append(ch);
            if(ch=='>')tag=false;
        }
        return text.length()<256?"":CloudPreviews.hash(text.toString().getBytes(StandardCharsets.UTF_8));
    }
    private static boolean canGroup(JSONObject actions,String hash){
        String mode=CatalogState.mode(actions,hash);
        return mode.isEmpty()||CatalogState.RESTORE.equals(mode);
    }
    static List<String[]> similar(Context context,JSONObject items)throws Exception{
        Map<String,String> titles=new HashMap<>(),samples=new HashMap<>();
        Map<String,String> pairs=new LinkedHashMap<>();
        JSONObject actions=CatalogState.read(CloudSync.prefs(context),CatalogState.SEEN);
        for(String h:CatalogState.keys(items)){
            if(!canGroup(actions,h))continue;
            JSONObject data=items.getJSONObject(h);
            String author=CatalogRules.normalize(data.optString("author")),title=CatalogRules.normalize(data.optString("title"));
            if(title.isEmpty())continue;
            String other=titles.putIfAbsent(author+"\n"+title,h);
            if(other!=null)pairs.put(h,other);
        }
        CloudLibrary index=new CloudLibrary(context);
        index.index(null);
        for(String h:new TreeSet<>(index.local.keySet())){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            if(!items.has(h)||!canGroup(actions,h))continue;
            String text=sample(context,index.local.get(h).get(0));
            if(text.isEmpty())continue;
            String other=samples.putIfAbsent(text,h);
            if(other!=null)pairs.put(h,other);
        }
        List<String[]> result=new ArrayList<>();
        pairs.forEach((a,b)->result.add(new String[]{a,b}));
        return result;
    }
}
