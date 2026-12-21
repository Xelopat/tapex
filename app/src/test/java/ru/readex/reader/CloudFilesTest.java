package ru.readex.reader;

import java.util.ArrayDeque;
import java.util.Arrays;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/** Synthetic server replies. No traffic, personal credentials or book files. */
public class CloudFilesTest {
    private static final String ID="0123456789abcdef0123456789abcdef";
    private static final String NAME="tapex-v1-"+ID+".json";
    private static final String DATA;
    static {
        try{DATA=new JSONObject().put("id",ID).put("version",1).put("books",new JSONObject()).toString();}
        catch(org.json.JSONException e){throw new AssertionError(e);}
    }
    private static final String USER="{\"user\":{\"permissionId\":\"123\"}}";
    private final ArrayDeque<String> script=new ArrayDeque<>();

    private CloudFiles client(String... replies){
        script.addAll(Arrays.asList(replies));
        String auth="Bearer demo";
        OkHttpClient http=new OkHttpClient.Builder().addInterceptor(chain->{
            Request r=chain.request();
            assertTrue(r.isHttps());
            assertEquals("www.googleapis.com",r.url().host());
            assertEquals(auth,r.header("Authorization"));
            String[] step=script.remove().split(" ",4);
            assertEquals(step[0],r.method());
            assertEquals(step[1],r.url().encodedPath());
            if(step[1].equals("/drive/v3/files"))assertEquals("appDataFolder",r.url().queryParameter("spaces"));
            if(step[0].equals("POST")||step[0].equals("PATCH")){
                assertEquals("id,sha256Checksum",r.url().queryParameter("fields"));
                Buffer body=new Buffer();
                r.body().writeTo(body);
                String payload=body.readUtf8();
                if(payload.contains("payload")){
                    assertTrue(payload.contains("appDataFolder")&&(payload.contains("tapex-file-")||payload.contains("tapex-covers-v1-")));
                }else assertTrue(payload.contains(DATA));
                if("POST".equals(step[0])){
                    assertTrue(payload.contains("appDataFolder")&&(payload.contains(NAME)||payload.contains("tapex-file-")||payload.contains("tapex-covers-v1-")));
                    assertEquals("multipart",r.url().queryParameter("uploadType"));
                }
            }
            return new Response.Builder().request(r).protocol(Protocol.HTTP_1_1).code(Integer.parseInt(step[2]))
                .message("test").body(ResponseBody.create(step.length>3?step[3]:"",null)).build();
        }).build();
        return new CloudFiles(auth,ID,http);
    }

    @Test public void objectsAreImmutableAndVerified()throws Exception{
        java.io.File file=java.io.File.createTempFile("tapex-data",".tmp");
        try{
            java.nio.file.Files.write(file.toPath(),"payload".getBytes());
            String digest;
            try(java.io.InputStream in=new java.io.FileInputStream(file)){
                digest=BookContent.read(in,null,7).hash;
            }
            CloudFiles g=client("POST /upload/drive/v3/files 200 {\"id\":\"object\"}",
                "GET /drive/v3/files/object 200 payload","GET /drive/v3/files/object 200 corrupt");
            g.putBook(digest,file);
            g.putBook(digest,file);
            g.getBook(null,digest,7,file);
            assertEquals(R.string.sync_verify,assertThrows(CloudFiles.Problem.class,()->g.getBook(null,digest,7,file)).label);
            assertTrue(script.isEmpty());
            assertThrows(CloudFiles.Problem.class,()->g.getBook(null,"../secret",7,file));
        }finally{file.delete();}
    }

    @Test public void previewsAreBoundedVerifiedAndSeparateFromBooks()throws Exception{
        byte[] bytes="payload".getBytes();
        String hash=CloudPreviews.hash(bytes);
        CloudFiles google=client("POST /upload/drive/v3/files 200 {\"id\":\"thumbs\"}",
            "GET /drive/v3/files/thumbs 200 payload","GET /drive/v3/files/thumbs 200 bad");
        assertEquals(hash,google.putCovers(bytes));
        assertEquals(hash,google.putCovers(bytes));
        assertFalse(google.containsBook(hash));
        assertArrayEquals(bytes,google.getCovers(hash));
        assertEquals(R.string.sync_verify,assertThrows(CloudFiles.Problem.class,()->google.getCovers(hash)).label);
        assertThrows(CloudFiles.Problem.class,()->google.putCovers(new byte[CloudPreviews.PACK_LIMIT+1]));
        assertTrue(script.isEmpty());
        assertThrows(java.io.IOException.class,()->CloudPreviews.unpack(new byte[]{0,0,0,4,1}));
        assertThrows(java.io.IOException.class,()->CloudPreviews.unpack(new byte[]{127,-1,-1,-1}));
        assertEquals(2,CloudPreviews.unpack(new byte[]{0,0,0,1,1,0,0,0,2,2,2}).size());
    }

    @Test public void disabledSectionsDoNotFetchDataOrDownloadFiles()throws Exception{
        String list="GET /drive/v3/files 200 {\"files\":[{\"id\":\"word\",\"name\":\"tapex-words-v1-"+ID+".json\"}]}";
        CloudFiles off=client("GET /drive/v3/about 200 "+USER,list);
        assertEquals(0,off.fetch(null).length());
        CloudFiles on=client("GET /drive/v3/about 200 "+USER,list,"GET /drive/v3/files/word 200 "+DATA);
        on.enable(java.util.Collections.singleton("words"));
        on.fetch(null);
        assertEquals(1,on.section("words").length());
        assertTrue(script.isEmpty());
    }

    @Test public void googleCreatesPrivateFile()throws Exception{
        CloudFiles store=client("GET /drive/v3/about 200 "+USER,"GET /drive/v3/files 200 {\"files\":[]}",
            "POST /upload/drive/v3/files 200 {\"id\":\"item\"}","GET /drive/v3/files/item 200 "+DATA);
        store.fetch(null);
        assertEquals("123",store.account());
        store.upload(new JSONObject(DATA));
        assertTrue(script.isEmpty());
    }
    @Test public void googlePaginationAndUpdate()throws Exception{
        CloudFiles store=client("GET /drive/v3/about 200 "+USER,
            "GET /drive/v3/files 200 {\"files\":[],\"nextPageToken\":\"more\"}",
            "GET /drive/v3/files 200 {\"files\":[{\"id\":\"orig\",\"name\":\""+NAME+"\"}]}",
            "GET /drive/v3/files/orig 200 "+DATA,"PATCH /upload/drive/v3/files/orig 200 {}",
            "GET /drive/v3/files/orig 200 "+DATA);
        assertEquals(1,store.fetch("123").length());
        store.upload(new JSONObject(DATA));
        assertTrue(script.isEmpty());
    }
    @Test public void neverUploadsToDifferentAccount()throws Exception{
        CloudFiles store=client("GET /drive/v3/about 200 "+USER);
        assertEquals(R.string.sync_account,assertThrows(CloudFiles.Problem.class,()->store.fetch("other")).label);
        assertTrue(script.isEmpty());
    }
    @Test public void identicalOldReplicasDoNotExhaustTheMergeLimit()throws Exception{
        org.json.JSONArray items=new org.json.JSONArray();
        java.util.List<String> replies=new java.util.ArrayList<>();
        replies.add("GET /drive/v3/about 200 "+USER);
        for(int i=0;i<36;i++){
            String owner=String.format("%032x",i+1);
            items.put(new JSONObject().put("id","file"+owner).put("name","tapex-v1-"+owner+".json"));
            replies.add("GET /drive/v3/files/file"+owner+" 200 "+DATA.replace(ID,owner));
        }
        replies.add(1,"GET /drive/v3/files 200 "+new JSONObject().put("files",items));
        CloudFiles g=client(replies.toArray(new String[0]));
        assertEquals(1,g.fetch(null).length());
        assertTrue(script.isEmpty());
    }

    @Test public void duplicateGoogleDocumentAfterLostReplyPreservesBothRevisions()throws Exception{
        String list="{\"files\":[{\"id\":\"b\",\"name\":\""+NAME+"\"},{\"id\":\"a\",\"name\":\""+NAME+"\"}]}";
        CloudFiles g=client("GET /drive/v3/about 200 "+USER,"GET /drive/v3/files 200 "+list,
            "GET /drive/v3/files/a 200 "+DATA,"GET /drive/v3/files/b 200 "+new JSONObject(DATA).put("extra",1));
        assertEquals(2,g.fetch(null).length());
        assertTrue(script.isEmpty());
    }

    @Test public void onlyIdenticalImmutableGoogleObjectsAreCompacted()throws Exception{
        String hash=CloudPreviews.hash("payload".getBytes()),name="tapex-file-"+hash;
        JSONObject meta=new JSONObject().put("name",name).put("sha256Checksum",hash).put("trashed",false);
        org.json.JSONArray entries=new org.json.JSONArray();
        for(String id:new String[]{"z","a","other"})
            entries.put(new JSONObject(meta.toString()).put("id",id));
        entries.put(new JSONObject().put("name",name).put("id","unknown"));
        entries.put(new JSONObject().put("name",name).put("id","bad").put("sha256Checksum","wrong"));
        CloudFiles g=client("GET /drive/v3/about 200 "+USER,
            "GET /drive/v3/files 200 "+new JSONObject().put("files",entries),
            "GET /drive/v3/files/z 200 "+meta,"GET /drive/v3/files/a 200 "+meta,
            "DELETE /drive/v3/files/z 204",
            "GET /drive/v3/files/other 200 "+new JSONObject(meta.toString()).put("sha256Checksum","changed"),
            "GET /drive/v3/files/a 200 payload");
        g.enable(java.util.Collections.singleton("catalog"));
        g.fetch(null);
        g.compactObjects();
        java.io.File file=java.io.File.createTempFile("verified-object",".epub");
        try{
            g.getBook("123",hash,7,file);
            assertEquals("payload",new String(java.nio.file.Files.readAllBytes(file.toPath())));
        }finally{file.delete();}
        assertTrue(script.isEmpty());
    }

    @Test public void snapshotRequiresCurrentAccountAndMatchingServerDigest()throws Exception{
        CloudFiles.clearSnapshots();
        String updated=new JSONObject(DATA).put("change",1).toString();
        String listing="GET /drive/v3/files 200 {\"files\":[{\"id\":\"file1\",\"name\":\""+NAME+"\",\"sha256Checksum\":\"";
        String v1=listing+CloudPreviews.hash(DATA.getBytes(java.nio.charset.StandardCharsets.UTF_8))+"\"}]}";
        String v2=listing+CloudPreviews.hash(updated.getBytes(java.nio.charset.StandardCharsets.UTF_8))+"\"}]}";
        String auth="GET /drive/v3/about 200 "+USER;
        String get="GET /drive/v3/files/file1 200 ";
        client(auth,v1,get+DATA).fetch(null);
        assertEquals(1,client(auth,v1).fetch(null).length());
        client(auth.replace("123","456"),v1,get+DATA).fetch(null);
        assertEquals(1,client(auth,v2,get+updated).fetch(null).getJSONObject(0).getInt("change"));
        CloudFiles.clearSnapshots();
        client(auth,v2,get+updated).fetch(null);
        assertTrue(script.isEmpty());
    }

    @Test public void googleThrottleIsRetryableAndNotAnAuthFailure()throws Exception{
        for(String reason:new String[]{"userRateLimitExceeded","rateLimitExceeded","storageQuotaExceeded","insufficientPermissions"}){
            CloudFiles store=client("GET /drive/v3/about 403 {\"error\":{\"errors\":[{\"reason\":\""+reason+"\"}]}}");
            int expected=reason.equals("storageQuotaExceeded")?R.string.sync_full:
                reason.equals("insufficientPermissions")?R.string.sync_google_denied:R.string.sync_busy;
            assertEquals(expected,assertThrows(CloudFiles.Problem.class,()->store.fetch(null)).label);
        }
        assertTrue(script.isEmpty());
    }

    @Test public void checksumAvoidsReadbackAndIdenticalWrites()throws Exception{
        String hash=CloudPreviews.hash(DATA.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        CloudFiles store=client("POST /upload/drive/v3/files 200 {\"id\":\"a\",\"sha256Checksum\":\""+hash+"\"}");
        store.upload(new JSONObject(DATA));
        store.upload(new JSONObject(DATA));
        assertEquals(50,store.quota.units());
        assertEquals(1,store.quota.calls());
        CloudFiles corrupt=client("POST /upload/drive/v3/files 200 {\"id\":\"a\",\"sha256Checksum\":\"bad\"}");
        assertEquals(R.string.sync_verify,assertThrows(CloudFiles.Problem.class,()->corrupt.upload(new JSONObject(DATA))).label);
        CloudFiles fallback=client("POST /upload/drive/v3/files 200 {\"id\":\"a\"}","GET /drive/v3/files/a 200 corrupt");
        assertEquals(R.string.sync_verify,assertThrows(CloudFiles.Problem.class,()->fallback.upload(new JSONObject(DATA))).label);
        assertEquals(250,fallback.quota.units());
        assertTrue(script.isEmpty());
    }

    @Test public void cacheSurvivesProcessButNeverCorruptionOrAnotherAccount()throws Exception{
        java.io.File root=java.nio.file.Files.createTempDirectory("drive-cache").toFile();
        try{
            byte[] data=DATA.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            String hash=CloudPreviews.hash(data);
            DriveCache cache=new DriveCache(root,1024);
            cache.put("alice",hash,data);
            assertArrayEquals(data,new DriveCache(root,1024).get("alice",hash));
            assertNull(cache.get("bob",hash));
            java.io.File[] snapshots=new java.io.File(root,"drive-snapshots").listFiles();
            assertNotNull(snapshots);
            assertEquals(1,snapshots.length);
            java.nio.file.Files.write(snapshots[0].toPath(),new byte[]{1});
            assertNull(cache.get("alice",hash));
            cache.put("alice",hash,data);
            DriveCache.clear(root);
            assertNull(cache.get("alice",hash));
        }finally{
            DriveCache.clear(root);
            new java.io.File(root,"drive-snapshots").delete();
            root.delete();
        }
    }
}
