package ru.readex.reader;

import android.graphics.Bitmap;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Standalone Android app_process test. Does not read the user's library. */
public final class CatalogRecoveryTest {
    private static void check(boolean ok,String message){
        if(!ok)throw new AssertionError(message);
    }

    private static void exercise(int status,boolean recover,String header,int calls,int expected,boolean download) throws Exception {
        try(ServerSocket server=new ServerSocket(0,4,InetAddress.getByName("127.0.0.1"))){
            AtomicInteger count=new AtomicInteger();
            URL root=new URL("http://127.0.0.1:"+server.getLocalPort()+"/opds");
            CatalogClient client=new CatalogClient(root);
            Thread listener=new Thread(()->{
                while(!server.isClosed())try(Socket socket=server.accept()){
                    socket.setSoTimeout(2000);
                    BufferedReader request=new BufferedReader(new InputStreamReader(socket.getInputStream(),UTF_8));
                    String line;
                    while((line=request.readLine())!=null&&!line.isEmpty()){}
                    int n=count.incrementAndGet();
                    int code=recover&&n>1?200:status;
                    String body="<feed xmlns='http://www.w3.org/2005/Atom'><title>test</title></feed>";
                    String reply="HTTP/1.0 "+code+" Test\r\n"+header+"Content-Type: application/atom+xml\r\nContent-Length: "+
                            body.getBytes(UTF_8).length+"\r\n\r\n"+body;
                    socket.getOutputStream().write(reply.getBytes(UTF_8));
                }catch(IOException closed){if(!server.isClosed())throw new AssertionError(closed);}
            });
            listener.setDaemon(true);
            listener.start();
            int reason=0;
            try{
                if(download)client.download(root,(url,in,size)->null);
                else check(client.page(root,null).title.equals("test"),"parse after retry");
            }catch(CatalogClient.Problem error){reason=error.message;}
            check(reason==expected&&count.get()==calls,"status "+status+" calls="+count+" error="+reason);
        }
    }

    public static void main(String[] args) throws Exception {
        try{run(args);}
        catch(Throwable failure){failure.printStackTrace(System.out);System.exit(1);}
    }

    static void run(String[] args) throws Exception {
        exercise(502,true,"",2,0,false);
        exercise(503,false,"",2,R.string.net_overloaded,false);
        exercise(504,false,"",2,R.string.net_timeout,false);
        exercise(503,false,"Retry-After: 60\r\n",1,R.string.net_overloaded,false);
        exercise(429,false,"",1,R.string.net_rate_limit,false);
        exercise(401,false,"",1,R.string.net_auth,false);
        exercise(403,false,"",1,R.string.net_denied,false);
        exercise(404,false,"",1,R.string.net_not_found,false);
        exercise(502,true,"",1,R.string.net_status,true);
        check(CatalogClient.reason(new SocketTimeoutException())==R.string.net_timeout,"socket timeout");
        check(CatalogClient.reason(new javax.net.ssl.SSLException("test"))==R.string.net_tls,"TLS");
        String overloaded="<feed>\nStatus: 404 Not Found\nContent-type: text/html\n<BODY></pre>Sorry server is too overloaded for searching";
        try{
            Opds.parse(new URL(Opds.MOSHKOV+"GrepSearch"),overloaded.getBytes(UTF_8));
            throw new AssertionError("lib.ru overload not detected");
        }catch(CatalogClient.Problem error){check(error.message==R.string.net_overloaded,"lib.ru error");}
        System.out.println("PASS transient, permanent, retry limits, download, timeout, TLS and Lib.ru");

        String feed="<feed xmlns='http://www.w3.org/2005/Atom'><entry><title>Дюна</title><author><name>Фрэнк Герберт</name></author>"+
            "<link href='/img/cover.jpg' rel='http://opds-spec.org/image' type='image/jpeg'/>"+
            "<link href='/book.fb2' rel='http://opds-spec.org/acquisition' type='application/fb2+xml'/></entry></feed>";
        URL root=new URL("https://library.example.org/opds");
        Opds.Page artOnly=Opds.parse(root,feed.replace("<link href='/book.fb2' rel='http://opds-spec.org/acquisition' type='application/fb2+xml'/>","").getBytes(UTF_8));
        check(artOnly.rows.isEmpty()&&artOnly.covers.size()==1,"cover without book download");
        Opds.Entry row=Opds.parse(root,feed.getBytes(UTF_8)).rows.get(0);
        check(CoverSearch.score(row,"дюна","Герберт, Фрэнк","","")>=0,"reversed name");
        check(CoverSearch.score(row,"Дюна","Другой автор","","")<0&&CoverSearch.score(row,"Дети Дюны","Фрэнк Герберт","","")<0,"mismatch");
        row.title="Я - Легенда";row.author="Матесон Ричард";
        for(String title:Arrays.asList("Я-легенда","Я легенда","Я — легенда")){
            check(CoverSearch.query(title).equals("Я - легенда"),"spaced dash");
            check(CoverSearch.score(row,title,"Ричард Метсон","","")>=0,"author spelling");
        }
        check(CoverSearch.score(row,"Я-легенда","Бор Жорж","","")<0,"same title different author");
        row.title="Легенда [Я-легенда. Путь вниз]";
        check(CoverSearch.score(row,"Я-легенда","Ричард Метсон","","")<0,"different edition");
        row.title="Я — легенда [litres]";
        check(CoverSearch.score(row,"Я легенда (СИ)","Ричард Метсон","","")>0,"strip edition tags on both sides");
        check(CoverSearch.clean("Корабль [СИ + иллюстрации] (OCR)").equals("Корабль"),"combined flags");
        check(CoverSearch.clean("(На)следственные мероприятия [часть 1]").equals("(На)следственные мероприятия [часть 1]"),"meaningful brackets");
        row.title="Я — легенда";row.volume="2";
        check(CoverSearch.score(row,"Я легенда","Ричард Метсон","","1")<0,"different volume");
        try{
            new CatalogClient(root,true).page(new URL("https://example.invalid/"),null);
            throw new AssertionError("foreign host");
        }catch(CatalogClient.Problem error){check(error.message==R.string.net_address_error,"cover origin");}
        System.out.println("PASS cover link, author match, title variants and host restriction");
        if(args.length>0&&args[0].equals("live")){
            liveCover();
        }
    }

    private static void liveCover() throws Exception {
        CatalogSearch.Source catalog=new CatalogSearch.Source("Project Gutenberg",Opds.GUTENBERG,false);
        List<CoverSearch.Choice> choices=new ArrayList<>();
        CoverSearch.find(catalog,"Pride and Prejudice","Jane Austen","","",choices::add);
        Bitmap bitmap=choices.get(0).image;
        check(bitmap!=null,"live cover");
        System.out.println("PASS Gutenberg "+bitmap.getWidth()+"x"+bitmap.getHeight());
    }
}
