package ru.readex.reader;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.*;
import java.util.*;
import java.io.*;
import java.nio.file.*;

/** Per-content commands. Normal scans never issue a restore or a delete. */
final class CatalogState {
    static final String PENDING="catalog-commands", SEEN="catalog-actions", KNOWN="catalog-local",
        REMOVED="catalog-removed", GROUPS="catalog-groups", ROOTS="catalog-roots", TITLES="catalog-labels";
    static final String DRIVE="drive", ALL="all", RESTORE="restore", EDIT="edit", JOIN="join";
    private static final String HASH="[0-9a-f]{64}";
    final JSONObject actions=new JSONObject(), own=new JSONObject(), pending, revisions;
    final Map<String,JSONObject> records=new TreeMap<>();
    private final Set<String> hidden;
    private final Map<String,JSONObject> peers=new TreeMap<>();
    private final SharedPreferences prefs;
    private final String device;
    private final Context app;
    private JSONObject prior;
    private final Map<String,List<Book>> local;

    static JSONObject read(SharedPreferences p,String key){
        try{return new JSONObject(p.getString(key,"{}"));}catch(JSONException bad){return new JSONObject();}
    }
    static List<String> keys(JSONObject o){
        List<String> list=new ArrayList<>();
        if(o!=null)for(Iterator<String> it=o.keys();it.hasNext();)list.add(it.next());
        Collections.sort(list);
        return list;
    }
    static String mode(JSONObject map,String hash){
        JSONObject a=map.optJSONObject(hash);
        return a==null?"":a.optString("mode");
    }
    String mode(String hash){return mode(actions,hash);}
    static void queue(Context app,String hash,String mode,String target)throws JSONException{
        SharedPreferences p=CloudSync.prefs(app);
        if(!hash.matches(HASH)||!p.contains(CloudSync.TYPE)||!CloudLibrary.listed(p))throw new JSONException("Disconnected");
        JSONObject pending=read(p,PENDING);
        JSONObject seen=read(p,SEEN).optJSONObject(hash);
        long version=seen==null?1:seen.getLong("v")+1;
        pending.put(hash,new JSONObject().put("v",version).put("mode",mode).put("to",target));
        p.edit().putString(PENDING,pending.toString()).apply();
        CloudSync.optionsChanged();
        CloudSyncJob.enqueue(app);
    }
    private void merge(String hash,JSONObject op)throws Exception{
        String m=op.getString("mode");
        JSONObject member=op.optJSONObject("member");
        if(member!=null&&(!EDIT.equals(m)||!member.getString("from").matches(HASH)||!member.getString("to").matches(HASH)))
            throw new CloudFiles.Problem(R.string.sync_invalid);
        if(!hash.matches(HASH)||op.getLong("v")<1||op.getLong("v")>1000000000||
            !Arrays.asList(DRIVE,ALL,RESTORE,EDIT,JOIN).contains(m)||
            ((EDIT.equals(m)||JOIN.equals(m))&&(!op.getString("to").matches(HASH)||hash.equals(op.getString("to")))))
            throw new CloudFiles.Problem(R.string.sync_invalid);
        JSONObject old=actions.optJSONObject(hash);
        if(old==null||compare(op,old)>0)actions.put(hash,op);
    }
    // Logical time, then delete wins a tie. Last tie-break independent of device clocks.
    private static int compare(JSONObject a,JSONObject b)throws Exception{
        int d=Long.compare(a.getLong("v"),b.getLong("v"));
        if(d!=0)return d;
        List<String> modes=Arrays.asList(RESTORE,JOIN,EDIT,DRIVE,ALL);
        d=Integer.compare(modes.indexOf(a.getString("mode")),modes.indexOf(b.getString("mode")));
        return d!=0?d:a.optString("to").compareTo(b.optString("to"));
    }
    CatalogState(Context c,SharedPreferences p,String id,JSONArray docs,Map<String,List<Book>> local)throws Exception{
        app=c;prefs=p;device=id;this.local=local;
        hidden=CloudPrivacy.excluded(c);
        pending=new JSONObject(p.getString(PENDING,"{}"));
        revisions=new JSONObject(p.getString(CloudLibrary.REVISIONS,"{}"));
        JSONObject known=new JSONObject(p.getString(SEEN,"{}"));
        for(String h:keys(known))merge(h,known.getJSONObject(h));
        for(int i=0;i<docs.length();i++){
            JSONObject doc=docs.getJSONObject(i);
            if(doc.getInt("version")!=1)throw new CloudFiles.Problem(R.string.sync_invalid);
            boolean mine=id.equals(doc.getString("id"))&&prior==null;
            if(mine)prior=doc;
            JSONObject ops=doc.optJSONObject("actions");
            for(String h:keys(ops))merge(h,ops.getJSONObject(h));
            JSONObject books=doc.getJSONObject("books");
            for(String h:keys(books)){
                JSONObject entry=books.getJSONObject(h);
                new CloudLibrary.Remote(h,entry);
                if(mine)own.put(h,entry);
                if(!mine)prefer(peers,h,entry);
                prefer(records,h,entry);
            }
        }
        for(String h:keys(pending))merge(h,pending.getJSONObject(h));
    }
    private static void prefer(Map<String,JSONObject> records,String h,JSONObject entry){
                JSONObject other=records.get(h);
                if(other==null||entry.optLong("version")>other.optLong("version")||
                    entry.optLong("version")==other.optLong("version")&&entry.toString().compareTo(other.toString())>0)
                    records.put(h,entry);
    }
    boolean deviceChanged(String id){return !device.equals(id);}
    boolean blocked(String h){
        // Keep a locally edited version if another device deleted the original while offline.
        // Do not silently publish the edit as an unrelated new book.
        return ALL.equals(mode(h))||EDIT.equals(mode(h))||
            revisions.has(h)&&ALL.equals(mode(destination(revisions.optString(h),false)));
    }
    boolean noFile(String h){return blocked(h)||DRIVE.equals(mode(h))||
        revisions.has(h)&&DRIVE.equals(mode(revisions.optString(h)));}
    String destination(String h,boolean groups){
        Set<String> visited=new HashSet<>();
        while(EDIT.equals(mode(h))||groups&&JOIN.equals(mode(h))){
            if(!visited.add(h))return Collections.min(visited);
            h=actions.optJSONObject(h).optString("to");
        }
        return h;
    }
    void revisions(CloudFiles files)throws Exception{
        for(String newer:keys(revisions)){
            String old=revisions.getString(newer);
            if(hidden.contains(old)||hidden.contains(newer)||!own.has(newer)
                ||ALL.equals(mode(old))||files.containsBook(old)&&!files.containsBook(newer))continue;
            if(DRIVE.equals(mode(old))&&!actions.has(newer))
                merge(newer,new JSONObject().put("v",1).put("mode",DRIVE));
            if(EDIT.equals(mode(old))&&destination(old,false).equals(newer))continue;
            if(destination(newer,false).equals(old))continue;
            JSONObject previous=actions.optJSONObject(old);
            merge(old,new JSONObject().put("v",previous==null?1:previous.getLong("v")+1).put("mode",EDIT).put("to",newer)
                .put("member",read(prefs,CloudLibrary.LINKS).optJSONObject(newer)));
        }
    }
    JSONObject roots()throws Exception{
        JSONObject roots=new JSONObject();
        for(String h:keys(actions))if(EDIT.equals(mode(h))){
            JSONObject op=actions.getJSONObject(h);
            roots.put(op.getString("to"),h);
            JSONObject member=op.optJSONObject("member");
            if(member!=null)roots.put(member.getString("to"),member.getString("from"));
        }
        JSONObject links=read(prefs,CloudLibrary.LINKS);
        for(String h:keys(revisions))if(!hidden.contains(h)&&!hidden.contains(revisions.getString(h))){
            roots.put(h,revisions.getString(h));
            JSONObject member=links.optJSONObject(h);
            if(member!=null)roots.put(member.getString("to"),member.getString("from"));
        }
        for(String h:keys(roots)){
            String a=h;
            Set<String> seen=new HashSet<>();
            while(roots.has(a)&&seen.add(a))a=roots.getString(a);
            if(!a.equals(h))roots.put(h,a);else roots.remove(h);
        }
        return roots;
    }
    // Retire old blobs only after the replacement and the updated catalog have been verified.
    void commit(CloudFiles files)throws Exception{
        revisions(files);
        for(String h:keys(own)){
            if(blocked(h)||hidden.contains(h)||!local.containsKey(h)&&(!files.containsBook(h)||noFile(h)))own.remove(h);
        }
        records.clear();
        records.putAll(peers);
        for(String h:keys(own))prefer(records,h,own.getJSONObject(h));
        JSONObject wire=new JSONObject();
        for(String h:keys(actions))if(!hidden.contains(h)&&!hidden.contains(actions.getJSONObject(h).optString("to")))
            wire.put(h,actions.get(h));
        if(prior!=null||own.length()>0||wire.length()>0){
            JSONObject doc=new JSONObject().put("version",1).put("id",device).put("books",own);
            if(wire.length()>0)doc.put("actions",wire);
            files.upload(CloudLibrary.CATALOG,doc);
        }
        if(!prefs.edit().putString(SEEN,actions.toString()).commit())throw new IOException();
        for(String h:keys(actions))if(!hidden.contains(h)&&noFile(h)&&files.containsBook(h)){
            if(!EDIT.equals(mode(h))&&!DRIVE.equals(mode(h))&&!ALL.equals(mode(h)))continue;
            if(EDIT.equals(mode(h))&&!files.verifiedBook(destination(h,false))&&!ALL.equals(mode(destination(h,false))))continue;
            files.removeBook(h);
        }
        JSONObject known=read(prefs,KNOWN);
        for(String h:keys(actions))if(ALL.equals(mode(destination(h,false)))&&!hidden.contains(h)){
            for(Book b:local.getOrDefault(h,Collections.emptyList())){
                if(!h.equals(known.optString(b.readerId()))&&!ALL.equals(mode(pending,h)))continue;
                files.checkActive();
                eraseVerified(b,h);
            }
        }
    }
    private void eraseVerified(Book b,String h)throws Exception{
        // Never accept paths from the network. A subsequent replacement at the same path survives.
        if(!new File(b.location).exists()&&!b.isDocument())return;
        if(!CatalogRules.load(app).allows(b)||CloudPrivacy.excluded(app).contains(h))return;
        String stamp=b.isDocument()?null:BookContent.fileStamp(b.location);
        if(!BookContent.hash(app,b,"").equals(h))return;
        if(b.isDocument()){
            if(!android.provider.DocumentsContract.deleteDocument(app.getContentResolver(),android.net.Uri.parse(b.location)))
                throw new IOException("Document unavailable");
        }else{
            Path path=new File(b.location).toPath();
            if(!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)||Files.size(path)!=b.size||
                stamp==null||!stamp.equals(BookContent.fileStamp(b.location)))throw new IOException("Book changed");
            Files.delete(path);
        }
        LibraryTransfer.changed(app);
        Set<String> removed=new HashSet<>(prefs.getStringSet(REMOVED,Collections.emptySet()));
        removed.add(CloudLibrary.stamp(b));
        prefs.edit().putStringSet(REMOVED,removed).apply();
    }
    void finish(CloudFiles files,CloudPreviews previews,boolean transfer)throws Exception{
        JSONObject inventory=new JSONObject(),remote=new JSONObject(),known=new JSONObject(),labels=new JSONObject(),groups=new JSONObject();
        Set<String> copies=new HashSet<>(),present=new HashSet<>(),targets=new HashSet<>();
        for(String h:keys(actions))if(EDIT.equals(mode(h))||JOIN.equals(mode(h)))targets.add(destination(h,true));
        for(String h:local.keySet())if(!hidden.contains(h)&&!ALL.equals(mode(destination(h,false)))){
            String target=destination(h,false),group=destination(h,true);
            present.add(group);
            for(Book b:local.get(h)){
                known.put(b.readerId(),h);
                if(targets.contains(group))groups.put(CloudLibrary.stamp(b),group.equals(h)?"*"+group:group);
                if(!target.equals(h)&&records.containsKey(target))labels.put(CloudLibrary.stamp(b),new JSONObject(records.get(target).toString()).put("digest",target));
                if(files.containsBook(h)&&!noFile(h))copies.add(CloudLibrary.stamp(b));
            }
        }
        for(String h:keys(own))prefer(records,h,own.getJSONObject(h));
        for(Map.Entry<String,JSONObject> row:records.entrySet()){
            String h=row.getKey();
            if(hidden.contains(h)||blocked(h))continue;
            JSONObject data=new JSONObject(row.getValue().toString()).put("downloadable",files.containsBook(h)&&!noFile(h));
            inventory.put(h,data);
            String group=destination(h,true);
            // Keep the command in storage management so the user can resume uploads.
            // A deliberately removed Drive file must not return as a list-only row.
            if(!DRIVE.equals(mode(h))&&!present.contains(group)&&
                (!records.containsKey(group)||h.equals(group)||blocked(group)))remote.put(h,data);
        }
        if(transfer)previews.preload(remote);
        JSONObject commands=read(prefs,PENDING),edits=read(prefs,CloudLibrary.REVISIONS),links=read(prefs,CloudLibrary.LINKS);
        for(String h:keys(pending))if(pending.optString(h).equals(commands.optString(h)))commands.remove(h);
        for(String h:keys(revisions))if(revisions.optString(h).equals(edits.optString(h))&&
            destination(edits.getString(h),false).equals(h)){edits.remove(h);links.remove(h);}
        prefs.edit().putString(CloudLibrary.LINKS,links.toString()).putString(PENDING,commands.toString()).putString(CloudLibrary.REVISIONS,edits.toString())
            .putString(KNOWN,known.toString()).putString(ROOTS,roots().toString())
            .putString(GROUPS,groups.toString()).putString(TITLES,labels.toString())
            .putString(CloudLibrary.INVENTORY,inventory.toString()).putString(CloudLibrary.REMOTE,remote.toString())
            .putStringSet(CloudLibrary.SYNCED,copies).apply();
    }
}
