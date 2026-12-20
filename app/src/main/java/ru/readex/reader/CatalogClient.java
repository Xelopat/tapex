package ru.readex.reader;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.regex.*;
import java.util.zip.GZIPInputStream;

import static java.nio.charset.StandardCharsets.UTF_8;

final class CatalogClient {
    static final class Problem extends IOException {
        final int message,status;
        final boolean waitRequested;
        Problem(int message){this(message,0);}
        Problem(int message,int status){this(message,status,false);}
        Problem(int message,int status,boolean waitRequested){
            this.message=message;this.status=status;this.waitRequested=waitRequested;
        }
    }
    static int reason(Exception failure){
        if(failure instanceof Problem)return ((Problem)failure).message;
        if(failure instanceof javax.net.ssl.SSLException)return R.string.net_tls;
        if(failure instanceof SocketTimeoutException)return R.string.net_timeout;
        if(failure instanceof MalformedURLException)return R.string.net_address_error;
        if(failure instanceof org.json.JSONException)return R.string.net_bad_feed;
        return R.string.net_offline;
    }

    private static boolean transientFailure(IOException failure){
        if(failure instanceof Problem){
            Problem p=(Problem)failure;
            if(p.waitRequested)return false;
            return p.message==R.string.net_overloaded||p.status==408||p.status==500||
                    p.status==502||p.status==503||p.status==504;
        }
        return failure instanceof SocketTimeoutException||failure instanceof SocketException||
                failure instanceof UnknownHostException||failure instanceof EOFException;
    }
    private static final String AGENT="TapexReader/0.18 (https://tapex-reader.ru/)";
    private static final int TIMEOUT=16000;
    private final URL root;
    private final boolean restrictOrigin;
    String username="",password="";
    private volatile Closeable active;
    private volatile boolean cancelled;

    CatalogClient(URL root){this(root,false);}
    CatalogClient(URL root,boolean restrictOrigin){this.root=root;this.restrictOrigin=restrictOrigin;}

    void cancel(){
        cancelled=true;
        Closeable open=active;
        if(open!=null)new Thread(()->{try{open.close();}catch(IOException ignored){}},"catalog-cancel").start();
    }

    private boolean sameOrigin(URL url){
        return url.getHost().equalsIgnoreCase(root.getHost())&&url.getProtocol().equals(root.getProtocol())
            &&port(url)==port(root);
    }
    private static int port(URL url){return url.getPort()<0?url.getDefaultPort():url.getPort();}

    Opds.Page page(URL url,String query) throws Exception {
        if(query!=null){
            if(!Opds.template(url))url=get(url,(at,data,size)->Opds.openSearch(at,document(data)));
            url=Opds.query(url,query);
        }
        return get(url,(at,data,size)->{
            byte[] bytes=document(data);
            try{return Opds.parse(at,bytes);}
            catch(Problem known){throw known;}
            catch(Exception invalid){throw new Problem(R.string.net_bad_feed);}
        });
    }
    static byte[] document(InputStream in) throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        BookContent.read(in,out,6*1024*1024);
        return out.toByteArray();
    }

    interface Read<T> {T read(URL at,InputStream data,long size) throws Exception;}

    <T> T get(URL address,Read<T> read) throws Exception {
        // Only idempotent catalog reads. Never replay a book import or ignore Retry-After.
        try{return get(address,read,TIMEOUT);}
        catch(IOException failure){
            if(cancelled||Thread.currentThread().isInterrupted()||!transientFailure(failure))throw failure;
            Thread.sleep(reason(failure)==R.string.net_overloaded?2000:900);
            if(cancelled||Thread.currentThread().isInterrupted())throw new InterruptedIOException();
        }
        return get(address,read,TIMEOUT);
    }

    <T> T download(URL address,Read<T> read) throws Exception {
        // A provider may have to package a large CBZ before sending the first byte.
        return get(address,read,60000);
    }

    private <T> T get(URL address,Read<T> read,int readTimeout) throws Exception {
        URL url=address;
        String auth=null;
        for(int hop=0;hop<10;hop++){
            if(!Opds.valid(url))throw new Problem(R.string.net_address_error);
            if(cancelled||Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            if(restrictOrigin&&!sameOrigin(url))throw new Problem(R.string.net_address_error);
            boolean local="http".equals(url.getProtocol());
            if(local&&!sameOrigin(url))throw new Problem(R.string.net_local_only);
            String path=url.toURI().toASCIIString().substring(url.getProtocol().length()+3+url.getAuthority().length());
            path=path.split("#",2)[0];
            if(!path.startsWith("/"))path="/"+path;
            try(Response response=local?local(url,path,auth):secure(url,auth,readTimeout)){
                int code=response.code;
                if(code==401&&sameOrigin(url)){
                    if(auth!=null||username.isEmpty())throw new Problem(R.string.net_auth);
                    auth=authorization(response.header("www-authenticate"),path,!local);
                    continue;
                }
                if(code>=300&&code<=399){
                    url=Opds.resolve(url,response.header("location"));
                    auth=null;continue;
                }
                if(code!=200){
                    int reason=code==408||code==504?R.string.net_timeout:
                        code==503?R.string.net_overloaded:code==429?R.string.net_rate_limit:
                        code==403?R.string.net_denied:code==404||code==410?R.string.net_not_found:R.string.net_status;
                    throw new Problem(reason,code,!response.header("retry-after").isEmpty());
                }
                String mime=response.header("content-type").toLowerCase(Locale.ROOT);
                if(mime.startsWith("text/html")||mime.startsWith("application/xhtml"))throw new Problem(R.string.net_html);
                long length=-1;
                try{length=Long.parseLong(response.header("content-length"));}catch(NumberFormatException ignored){}
                boolean gzip="gzip".equalsIgnoreCase(response.header("content-encoding"));
                try(InputStream in=gzip?new GZIPInputStream(response.body()):response.body()){
                    return read.read(url,in,gzip?-1:length);
                }
            }finally{active=null;}
        }
        throw new Problem(R.string.net_address_error);
    }

    private static abstract class Response implements Closeable {
        int code;
        abstract String header(String name);
        abstract InputStream body() throws IOException;
    }
    private Response secure(URL url,String auth,int readTimeout) throws IOException {
        HttpURLConnection conn=(HttpURLConnection)url.openConnection();
        active=conn::disconnect;
        conn.setConnectTimeout(TIMEOUT);conn.setReadTimeout(readTimeout);
        conn.setInstanceFollowRedirects(false);
        conn.setRequestProperty("User-Agent",AGENT);
        conn.setRequestProperty("Accept-Encoding","gzip");
        if(auth!=null)conn.setRequestProperty("Authorization",auth);
        Response response=new Response(){
            String header(String name){String value=conn.getHeaderField(name);return value==null?"":value;}
            InputStream body() throws IOException{return conn.getInputStream();}
            public void close(){conn.disconnect();}
        };
        try{response.code=conn.getResponseCode();return response;}
        catch(IOException failure){conn.disconnect();throw failure;}
    }

    // Keep global Android cleartext protection. Only the exact server entered by
    // the reader can use HTTP, and the checked LAN address is pinned to this socket.
    private Response local(URL url,String path,String auth) throws IOException {
        InetAddress ip=InetAddress.getByName(url.getHost());
        if(!ip.isSiteLocalAddress()&&!ip.isLoopbackAddress()&&
                !(ip instanceof Inet6Address&&(ip.getAddress()[0]&0xfe)==0xfc))
            throw new Problem(R.string.net_local_only);
        Socket socket=new Socket();
        active=socket;
        try{
            if(cancelled)throw new InterruptedIOException();
            socket.connect(new InetSocketAddress(ip,port(url)),TIMEOUT);
            socket.setSoTimeout(TIMEOUT);
            String request="GET "+path+" HTTP/1.0\r\nHost: "+url.getAuthority()+"\r\nUser-Agent: "+AGENT+
                    "\r\nConnection: close\r\n"+(auth==null?"":"Authorization: "+auth+"\r\n")+"\r\n";
            socket.getOutputStream().write(request.getBytes(UTF_8));
            BufferedInputStream input=new BufferedInputStream(socket.getInputStream());
            String[] status=line(input).split(" ",3);
            if(status.length<2||!status[0].startsWith("HTTP/"))throw new IOException();
            Map<String,String> headers=new HashMap<>();
            for(int i=0;;i++){
                if(i>100)throw new IOException();
                String line=line(input);
                if(line.isEmpty())break;
                int colon=line.indexOf(':');
                if(colon>0)headers.put(line.substring(0,colon).trim().toLowerCase(Locale.ROOT),line.substring(colon+1).trim());
            }
            Response response=new Response(){
                String header(String name){return headers.getOrDefault(name,"");}
                InputStream body() throws IOException{
                    if("chunked".equalsIgnoreCase(header("transfer-encoding")))return new Chunks(input);
                    if(!header("content-length").isEmpty())return new Limited(input,Long.parseLong(header("content-length")));
                    return input;
                }
                public void close() throws IOException{socket.close();}
            };
            response.code=Integer.parseInt(status[1]);
            return response;
        }catch(IOException|RuntimeException failure){socket.close();throw failure;}
    }
    private static String line(InputStream input) throws IOException {
        StringBuilder text=new StringBuilder();
        while(text.length()<8192){
            int c=input.read();
            if(c<0)throw new EOFException();
            if(c=='\n')return text.toString().trim();
            text.append((char)c);
        }
        throw new IOException();
    }
    private static class Limited extends InputStream {
        final InputStream in;
        long left;
        Limited(InputStream in,long length){this.in=in;left=length;}
        @Override public int read() throws IOException {
            byte[] b=new byte[1];return read(b,0,1)<0?-1:b[0]&255;
        }
        @Override public int read(byte[] b,int off,int len) throws IOException {
            if(left==0)return -1;
            int n=in.read(b,off,(int)Math.min(left,len));
            if(n<0)throw new EOFException();
            left-=n;return n;
        }
    }
    private static final class Chunks extends Limited {
        boolean first=true;
        Chunks(InputStream in){super(in,0);}
        @Override public int read(byte[] b,int off,int len) throws IOException {
            if(left==0){
                if(!first&&!line(in).isEmpty())throw new IOException();
                first=false;
                left=Long.parseLong(line(in).split(";",2)[0],16);
                if(left==0){left=-1;return -1;}
            }
            return left<0?-1:super.read(b,off,len);
        }
    }

    private String authorization(String challenge,String path,boolean tls) throws Exception {
        if(challenge.regionMatches(true,0,"Basic ",0,6)){
            if(!tls)throw new Problem(R.string.net_https_auth);
            return "Basic "+Base64.getEncoder().encodeToString((username+":"+password).getBytes(UTF_8));
        }
        if(!challenge.regionMatches(true,0,"Digest ",0,7))throw new Problem(R.string.net_auth_unsupported);
        Matcher parts=Pattern.compile("(\\w+)\\s*=\\s*(?:\"([^\"]*)\"|([^, ]+))").matcher(challenge);
        Map<String,String> fields=new HashMap<>();
        while(parts.find())fields.put(parts.group(1).toLowerCase(Locale.ROOT),parts.group(2)==null?parts.group(3):parts.group(2));
        String nonce=fields.get("nonce"),realm=fields.get("realm"),algo=fields.getOrDefault("algorithm","MD5").toUpperCase(Locale.ROOT);
        if(nonce==null||realm==null||!("MD5".equals(algo)||"SHA-256".equals(algo))||
                !Arrays.asList(fields.getOrDefault("qop","").split(",\\s*")).contains("auth"))
            throw new Problem(R.string.net_auth_unsupported);
        String cnonce=UUID.randomUUID().toString().replace("-","");
        String a1=digest(algo,username+":"+realm+":"+password),a2=digest(algo,"GET:"+path);
        String hash=digest(algo,a1+":"+nonce+":00000001:"+cnonce+":auth:"+a2);
        return "Digest username="+quote(username)+", realm="+quote(realm)+", nonce="+quote(nonce)+", uri="+quote(path)+
                ", algorithm="+algo+", response="+quote(hash)+", qop=auth, nc=00000001, cnonce="+quote(cnonce)+
                (fields.containsKey("opaque")?", opaque="+quote(fields.get("opaque")):"");
    }
    private static String digest(String algorithm,String value) throws NoSuchAlgorithmException{
        return BookContent.hex(MessageDigest.getInstance(algorithm).digest(value.getBytes(UTF_8)));
    }
    private static String quote(String value) throws IOException{
        if(value.matches("(?s).*[\\p{Cntrl}].*"))throw new IOException();
        return "\""+value.replace("\\","\\\\").replace("\"","\\\"")+"\"";
    }
}
