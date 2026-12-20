package ru.readex.reader;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.Collections;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/** One file per installation, never a shared last-writer-wins archive. */
final class CloudFiles implements CloudPreviews.Store,CloudLibrary.BookSource {
    private static final String API="https://www.googleapis.com/drive/v3/";
    private static final String UPLOAD="https://www.googleapis.com/upload/drive/v3/files";
    private static final Pattern NAME=Pattern.compile("tapex-v1-([a-f0-9]{32})\\.json");
    private static final MediaType JSON=MediaType.get("application/json; charset=utf-8");
    private static final int LIMIT=4*1024*1024;
    private static final OkHttpClient HTTP=new OkHttpClient.Builder()
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(10,TimeUnit.SECONDS).callTimeout(35,TimeUnit.SECONDS).build();

    static final class Problem extends IOException {
        final int label;
        Problem(int label){this.label=label;}
    }
    private OkHttpClient client;
    private android.net.ConnectivityManager connectivity;
    private android.net.Network wifi;

    static android.net.Network wifi(android.net.ConnectivityManager manager){
        android.net.Network active=manager.getActiveNetwork();
        if(active==null)return null;
        android.net.NetworkCapabilities caps=manager.getNetworkCapabilities(active);
        return caps!=null&&caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
            &&!caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)
            &&caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)?active:null;
    }

    static boolean waitingForWifi(android.content.Context context,android.content.SharedPreferences prefs){
        return prefs.getBoolean(CloudLibrary.WIFI,false)&&wifi(context.getSystemService(android.net.ConnectivityManager.class))==null;
    }

    // Only the file phase uses a network-bound client. Never fall back to a
    // pooled mobile connection when the default route changes mid-transfer.
    void fileNetwork(android.content.Context context,android.content.SharedPreferences prefs)throws Problem{
        if(!prefs.getBoolean(CloudLibrary.WIFI,false))return;
        connectivity=context.getSystemService(android.net.ConnectivityManager.class);
        wifi=wifi(connectivity);
        if(wifi==null)throw new Problem(R.string.sync_wifi_wait);
        client=client.newBuilder().connectionPool(new okhttp3.ConnectionPool())
            .socketFactory(wifi.getSocketFactory()).dns(host->java.util.Arrays.asList(wifi.getAllByName(host))).build();
    }
    private final String auth;
    private String device;
    private DriveCache cache;
    final DriveQuota quota=new DriveQuota();
    void useCache(File dir){cache=new DriveCache(dir,LIMIT);}
    private final Map<String,String> files=new LinkedHashMap<>();
    private final Map<String,String> objects=new LinkedHashMap<>();
    private final Map<String,String> covers=new LinkedHashMap<>();
    private final Map<String,Map<String,String>> sections=new LinkedHashMap<>();
    private static final Pattern EXTRA=Pattern.compile("tapex-(catalog|words|shelves|stats)-v1-([a-f0-9]{32})\\.json");
    private static final Pattern BOOK=Pattern.compile("tapex-file-([a-f0-9]{64})");
    private static final Pattern COVERS=Pattern.compile("tapex-covers-v1-([a-f0-9]{64})");
    void enable(Set<String> names){
        for(String name:names)sections.put(name,new LinkedHashMap<>());
    }
    // Bound the unique merge input separately from the transfer budget.
    // Old installations often contain identical snapshots under different IDs.
    private int remaining=LIMIT*3,transferBudget=LIMIT*16;
    private final Map<String,String> checksums=new LinkedHashMap<>();
    private final Map<String,String> redundant=new LinkedHashMap<>();
    private final Map<String,Set<String>> extraDocuments=new LinkedHashMap<>();
    private String account;
    private volatile okhttp3.Call call;
    private volatile boolean cancelled;
    void cancel(){
        cancelled=true;
        okhttp3.Call active=call;
        if(active!=null)active.cancel();
    }
    @Override public void checkActive()throws Problem{
        if(cancelled)throw new Problem(R.string.sync_paused);
    }
    private void checkNetwork()throws Problem{
        checkActive();
        if(wifi!=null&&!wifi.equals(wifi(connectivity)))throw new Problem(R.string.sync_wifi_wait);
    }

    static CloudFiles google(String token,String device){
        return new CloudFiles("Bearer "+token,device,HTTP);
    }
    CloudFiles(String auth,String device,OkHttpClient client){
        this.client=client;
        if(!device.matches("[a-f0-9]{32}"))throw new IllegalArgumentException();
        this.auth=auth;
        this.device=device;
    }
    String account(){return account;}
    void bindDevice(String id){
        if(!id.matches("[a-f0-9]{32}"))throw new IllegalArgumentException();
        device=id;
    }

    private Request.Builder request(String url){
        return new Request.Builder().url(url).header("Authorization",auth).header("Cache-Control","no-cache");
    }
    private Response execute(Request.Builder b,int... accepted) throws IOException {
        return execute(client,b,accepted);
    }
    private Response execute(OkHttpClient http,Request.Builder b,int... accepted) throws IOException {
        call=http.newCall(b.build());
        checkNetwork();
        Response response;
        quota.count(call.request());
        try{response=call.execute();}
        catch(IOException failure){checkNetwork();throw failure;}
        int code=response.code();
        for(int status:accepted)if(code==status)return response;
        if(code==403){
            // Drive also uses 403 for throttling. Retry with JobScheduler backoff
            // instead of asking the reader to sign in again.
            try(response){
                String reason=response.peekBody(16384).string();
                if(reason.contains("userRateLimitExceeded")||reason.contains("rateLimitExceeded")||
                    reason.contains("RESOURCE_EXHAUSTED"))throw new Problem(R.string.sync_busy);
                if(reason.contains("storageQuotaExceeded"))throw new Problem(R.string.sync_full);
            }
        }else response.close();
        if(code==401||code==403)throw new Problem(R.string.sync_google_denied);
        if(code==507)throw new Problem(R.string.sync_full);
        if(code==429||code>=500)throw new Problem(R.string.sync_busy);
        throw new Problem(R.string.sync_response);
    }
    private byte[] read(Response response,int limit) throws IOException {
        try(Response r=response; InputStream stream=r.body().byteStream()){
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            byte[] buf=new byte[16384];
            for(int n;(n=stream.read(buf))!=-1;){
                if(n>limit-out.size())throw new Problem(R.string.sync_large);
                out.write(buf,0,n);
            }
            return out.toByteArray();
        }
    }
    private JSONObject json(Response response) throws Exception {
        return new JSONObject(new String(read(response,512*1024),StandardCharsets.UTF_8));
    }
    private void add(String name,String value) throws IOException {
        Matcher pack=COVERS.matcher(name);
        if(pack.matches()&&sections.containsKey("catalog")){
            addObject(covers,pack.group(1),value);
            return;
        }
        Matcher book=BOOK.matcher(name);
        if(book.matches()&&sections.containsKey("catalog")){
            objectNames.put(value,name);
            addObject(objects,book.group(1),value);
            return;
        }
        Matcher extra=EXTRA.matcher(name);
        if(extra.matches()){
            Map<String,String> group=sections.get(extra.group(1));
            if(group!=null)addDocument(group,extra.group(2),value);
            return;
        }
        Matcher match=NAME.matcher(name);
        if(!match.matches())return;
        addDocument(files,match.group(1),value);
    }
    private void addDocument(Map<String,String> group,String owner,String file)throws Problem{
        String existing=group.putIfAbsent(owner,file);
        if(existing!=null){
            if(existing.equals(file))return;
            // A lost POST response followed by a retry can leave two versions.
            // Read both as peers, but always update the same file.
            String first=existing.compareTo(file)<0?existing:file;
            String second=first.equals(existing)?file:existing;
            group.put(owner,first);
            Set<String> more=extraDocuments.computeIfAbsent(first,k->new java.util.TreeSet<>());
            if(!first.equals(existing)){
                Set<String> prior=extraDocuments.remove(existing);
                if(prior!=null)more.addAll(prior);
            }
            more.add(second);
        }
        if(group.size()>512)throw new Problem(R.string.sync_large);
    }
    private void addObject(Map<String,String> index,String hash,String file){
        String checksum=checksums.get(file);
        if(checksum!=null&&!hash.equals(checksum))return;
        String old=index.putIfAbsent(hash,file);
        if(old==null||old.equals(file))return;
        boolean verified=hash.equals(checksum),prior=hash.equals(checksums.get(old));
        if(verified&&!prior||verified==prior&&file.compareTo(old)<0)index.put(hash,file);
        if(verified&&prior)redundant.put(file.equals(index.get(hash))?old:file,hash);
    }
    // Never delete a mutable replica or an object known only by name. Both
    // immutable blobs must have the same server SHA-256, with a stable winner.
    void compactObjects()throws Exception{
        for(Map.Entry<String,String> duplicate:redundant.entrySet()){
            String id=duplicate.getKey(),hash=duplicate.getValue();
            String winner=objects.get(hash),name="tapex-file-"+hash;
            if(winner==null||id.compareTo(winner)<=0){
                winner=covers.get(hash);name="tapex-covers-v1-"+hash;
            }
            if(winner==null||id.compareTo(winner)<=0)continue;
            if(!verifiedObject(id,name,hash)||!verifiedObject(winner,name,hash))continue;
            execute(request(API+"files/"+id).delete(),204,404).close();
        }
    }
    private boolean verifiedObject(String id,String name,String hash)throws Exception{
        JSONObject meta=json(execute(request(API+"files/"+id+"?fields=name,trashed,sha256Checksum"),200));
        return !meta.optBoolean("trashed",true)&&name.equals(meta.optString("name"))&&hash.equals(meta.optString("sha256Checksum"));
    }
    private String listQuery(){
        if(sections.containsKey("catalog"))return "trashed = false and name contains 'tapex-'";
        StringBuilder names=new StringBuilder("name contains 'tapex-v1-'");
        for(String kind:sections.keySet()){
            if(!kind.matches("stats|words|shelves"))throw new IllegalArgumentException();
            names.append(" or name contains 'tapex-").append(kind).append("-v1-'");
        }
        return "trashed = false and ("+names+")";
    }
    private void listGoogle(String expected) throws Exception {
        JSONObject user=json(execute(request(API+"about?fields=user(permissionId)"),200)).getJSONObject("user");
        account=user.getString("permissionId");
        if(account.isEmpty()||expected!=null&&!account.equals(expected))throw new Problem(R.string.sync_account);
        String next="";
        for(int page=0;page<100;page++){
            HttpUrl.Builder url=HttpUrl.get(API+"files").newBuilder()
                .addQueryParameter("spaces","appDataFolder")
                .addQueryParameter("q",listQuery())
                .addQueryParameter("pageSize","500")
                .addQueryParameter("fields","nextPageToken,incompleteSearch,files(id,name,sha256Checksum)");
            if(!next.isEmpty())url.addQueryParameter("pageToken",next);
            JSONObject result=json(execute(request(url.build().toString()),200));
            if(result.optBoolean("incompleteSearch"))throw new Problem(R.string.sync_response);
            JSONArray entries=result.getJSONArray("files");
            for(int i=0;i<entries.length();i++){
                JSONObject file=entries.getJSONObject(i);
                String fileKey=fileId(file);
                if(file.has("sha256Checksum"))checksums.put(fileKey,file.getString("sha256Checksum"));
                add(file.getString("name"),fileKey);
            }
            next=result.optString("nextPageToken");
            if(next.isEmpty())return;
        }
        throw new Problem(R.string.sync_large);
    }
    private static String fileId(JSONObject file) throws Exception {
        String id=file.getString("id");
        if(!id.matches("[A-Za-z0-9_-]+"))throw new Problem(R.string.sync_invalid);
        return id;
    }
    // A cached document is usable only if the current account and listing agree.
    private static final Map<String,byte[]> snapshots=new LinkedHashMap<>(16,.75f,true);
    private static int snapshotBytes;
    static synchronized void clearSnapshots(){
        snapshots.clear();
        snapshotBytes=0;
    }
    private static synchronized void remember(String key,byte[] data){
        if(snapshots.containsKey(key))return;
        snapshots.put(key,data);
        snapshotBytes+=data.length;
        while(snapshotBytes>LIMIT||snapshots.size()>512){
            snapshotBytes-=snapshots.remove(snapshots.keySet().iterator().next()).length;
        }
    }
    private byte[] snapshot(String file)throws Exception{
        checkNetwork();
        String hash=checksums.get(file);
        if(account!=null&&hash!=null&&hash.matches("[a-f0-9]{64}")){
            synchronized(CloudFiles.class){
                byte[] cached=snapshots.get(account+"/"+hash);
                if(cached!=null)return cached;
            }
            if(cache!=null){
                byte[] saved=cache.get(account,hash);
                if(saved!=null){
                    remember(account+"/"+hash,saved);
                    return saved;
                }
            }
        }
        byte[] data=download(file);
        transferBudget-=data.length;
        if(transferBudget<0)throw new Problem(R.string.sync_large);
        if(account!=null&&hash!=null&&hash.equals(CloudPreviews.hash(data)))retain(hash,data);
        return data;
    }
    private void retain(String hash,byte[] data){
        if(account==null)return;
        remember(account+"/"+hash,data);
        if(cache!=null)cache.put(account,hash,data);
    }
    private byte[] download(String file) throws Exception {
        String url=API+"files/"+file+"?alt=media";
        return read(execute(request(url),200),LIMIT);
    }
    JSONArray fetch(String expected) throws Exception {
        listGoogle(expected);
        return readGroup(files);
    }
    JSONArray section(String key) throws Exception {
        return readGroup(sections.get(key));
    }
    private JSONArray readGroup(Map<String,String> group) throws Exception {
        JSONArray docs=new JSONArray();
        Set<String> seen=new java.util.HashSet<>();
        java.util.List<String> owners=new java.util.ArrayList<>(group.keySet());
        Collections.sort(owners);
        if(owners.remove(device))owners.add(0,device);
        for(String owner:owners){
            String primary=group.get(owner);
            java.util.List<String> versions=new java.util.ArrayList<>();
            versions.add(primary);
            versions.addAll(extraDocuments.getOrDefault(primary,Collections.emptySet()));
            for(String file:versions){
                byte[] data=snapshot(file);
                JSONObject doc=new JSONObject(new String(data,StandardCharsets.UTF_8));
                if(!owner.equals(doc.getString("id")))throw new Problem(R.string.sync_invalid);
                doc.remove("id");
                String fingerprint=CloudPreviews.hash(doc.toString().getBytes(StandardCharsets.UTF_8));
                if(!seen.add(fingerprint))continue;
                doc.put("id",owner);
                remaining-=data.length;
                if(remaining<0)throw new Problem(R.string.sync_large);
                docs.put(doc);
            }
        }
        return docs;
    }
    void upload(JSONObject doc) throws Exception {
        upload(null,doc);
    }
    void upload(String section,JSONObject doc) throws Exception {
        if(!device.equals(doc.getString("id")))throw new Problem(R.string.sync_invalid);
        byte[] bytes=doc.toString().getBytes(StandardCharsets.UTF_8);
        if(bytes.length>LIMIT)throw new Problem(R.string.sync_large);
        String name="tapex-"+(section==null?"":section+"-")+"v1-"+device+".json";
        String file=(section==null?files:sections.get(section)).get(device);
        RequestBody content=RequestBody.create(bytes,JSON);
        String digest=CloudPreviews.hash(bytes);
        if(file!=null&&digest.equals(checksums.get(file)))return;
        JSONObject reply;
        if(file!=null){
            reply=json(execute(request(UPLOAD+"/"+file+"?uploadType=media&fields=id,sha256Checksum").patch(content),200));
            if(reply.has("id")&&!file.equals(fileId(reply)))throw new Problem(R.string.sync_verify);
        }else{
            JSONObject meta=new JSONObject().put("name",name).put("parents",new JSONArray().put("appDataFolder"));
            RequestBody body=new MultipartBody.Builder().setType(MediaType.get("multipart/related"))
                .addPart(RequestBody.create(meta.toString(),JSON)).addPart(content).build();
            reply=json(execute(request(UPLOAD+"?uploadType=multipart&fields=id,sha256Checksum").post(body),200,201));
            file=fileId(reply);
        }
        // Never use the cache to confirm a write. Older responses can omit the checksum.
        String remote=reply.optString("sha256Checksum","");
        if(remote.isEmpty()||reply.isNull("sha256Checksum"))remote=CloudPreviews.hash(download(file));
        if(!digest.equals(remote))throw new Problem(R.string.sync_verify);
        checksums.put(file,digest);
        (section==null?files:sections.get(section)).put(device,file);
        retain(digest,bytes);
    }

    boolean containsBook(String digest){return objects.containsKey(digest);}
    // A name alone is not evidence that the object belongs to this book.
    boolean verifiedBook(String hash)throws Exception{
        String id=objects.get(hash);
        return id!=null&&verifiedObject(id,"tapex-file-"+hash,hash);
    }
    void removeBook(String hash)throws Exception{
        String id=objects.get(hash);
        if(id==null)return;
        String name="tapex-file-"+hash;
        java.util.List<String> ids=new java.util.ArrayList<>();
        ids.add(id);
        for(Map.Entry<String,String> other:redundant.entrySet())
            if(hash.equals(other.getValue())&&name.equals(objectNames.get(other.getKey())))ids.add(other.getKey());
        for(String file:ids){
            Response response=execute(request(API+"files/"+file+"?fields=name,trashed,sha256Checksum"),200,404);
            if(response.code()==404){response.close();continue;}
            JSONObject meta=json(response);
            if(meta.optBoolean("trashed",true)||!name.equals(meta.optString("name"))||
                    !hash.equals(meta.optString("sha256Checksum")))throw new Problem(R.string.sync_verify);
            execute(request(API+"files/"+file).delete(),204,404).close();
            redundant.remove(file);
        }
        objects.remove(hash);
    }
    private final Map<String,String> objectNames=new LinkedHashMap<>();
    private OkHttpClient transfer(){
        return client.newBuilder().callTimeout(30,TimeUnit.MINUTES)
            .readTimeout(60,TimeUnit.SECONDS).writeTimeout(60,TimeUnit.SECONDS).build();
    }
    void putBook(String digest,File source) throws Exception {
        String name="tapex-file-"+digest;
        if(!BOOK.matcher(name).matches())throw new Problem(R.string.sync_invalid);
        putObject(objects,name,digest,RequestBody.create(source,MediaType.get("application/octet-stream")));
    }
    @Override public boolean hasCovers(String hash){return covers.containsKey(hash);}
    @Override public String putCovers(byte[] bytes)throws Exception{
        if(bytes.length==0||bytes.length>CloudPreviews.PACK_LIMIT)throw new Problem(R.string.sync_large);
        String hash=CloudPreviews.hash(bytes);
        putObject(covers,"tapex-covers-v1-"+hash,hash,RequestBody.create(bytes,MediaType.get("application/octet-stream")));
        return hash;
    }
    @Override public byte[] getCovers(String hash)throws Exception{
        String file=covers.get(hash);
        if(file==null)throw new Problem(R.string.sync_response);
        byte[] bytes=read(execute(request(API+"files/"+file+"?alt=media"),200),CloudPreviews.PACK_LIMIT);
        if(!hash.equals(CloudPreviews.hash(bytes)))throw new Problem(R.string.sync_verify);
        return bytes;
    }
    private void putObject(Map<String,String> index,String name,String digest,RequestBody content)throws Exception{
        if(index.containsKey(digest))return;
        JSONObject meta=new JSONObject().put("name",name).put("parents",new JSONArray().put("appDataFolder"));
        RequestBody body=new MultipartBody.Builder().setType(MediaType.get("multipart/related"))
            .addPart(RequestBody.create(meta.toString(),JSON)).addPart(content).build();
        JSONObject reply=json(execute(transfer(),request(UPLOAD+"?uploadType=multipart&fields=id,sha256Checksum").post(body),200,201));
        String file=fileId(reply);
        if(reply.has("sha256Checksum")&&!digest.equals(reply.getString("sha256Checksum")))throw new Problem(R.string.sync_verify);
        index.put(digest,file);
    }
    @Override public void getBook(String expected,String digest,long size,File target) throws Exception {
        String name="tapex-file-"+digest;
        if(!BOOK.matcher(name).matches()||size<=0||size>BookContent.MAX_BYTES)throw new Problem(R.string.sync_invalid);
        if(!containsBook(digest)){
            enable(Collections.singleton("catalog"));
            listGoogle(expected);
        }
        if(!containsBook(digest))throw new Problem(R.string.sync_response);
        String url=API+"files/"+objects.get(digest)+"?alt=media";
        try(Response r=execute(transfer(),request(url),200);
            InputStream in=r.body().byteStream();FileOutputStream out=new FileOutputStream(target)){
            BookContent.Fingerprint actual=BookContent.read(in,out,size);
            if(actual.length!=size||!actual.hash.equals(digest))throw new Problem(R.string.sync_verify);
        }
    }
}
