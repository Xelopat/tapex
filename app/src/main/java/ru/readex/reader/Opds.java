package ru.readex.reader;

import android.net.Uri;
import android.util.Xml;
import org.json.*;
import org.xmlpull.v1.XmlPullParser;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

final class Opds {
    static final String MOSHKOV="https://lib.ru/opds/", GUTENBERG="https://www.gutenberg.org/ebooks.opds/";

    static URL url(String address,boolean calibre) throws MalformedURLException {
        String raw=address.trim();
        if(raw.regionMatches(true,0,"opds://",0,7))raw="https://"+raw.substring(7);
        if(!raw.contains("://"))raw=(calibre?"http://":"https://")+raw;
        URL url=new URL(raw);
        if(!valid(url)||url.getRef()!=null||raw.matches("(?s).*[\\s\\\\].*"))throw new MalformedURLException();
        try{url.toURI();}catch(URISyntaxException invalid){throw new MalformedURLException();}
        if(!calibre)return url;
        String path=url.getPath().replaceFirst("/+$","");
        if(!path.endsWith("/opds"))path+="/opds";
        int port=url.getPort();
        if(port<0&&"http".equals(url.getProtocol()))port=8080;
        return new URL(url.getProtocol(),url.getHost(),port,path+(url.getQuery()==null?"":"?"+url.getQuery()));
    }

    static boolean valid(URL url){
        return url!=null&&("https".equals(url.getProtocol())||"http".equals(url.getProtocol()))
            &&url.getUserInfo()==null&&!url.getHost().isEmpty()&&url.getPort()!=0&&url.getPort()<=65535
            &&url.getHost().matches("[A-Za-z0-9._:\\[\\]-]+")&&!url.toString().matches("(?s).*[\\p{Cntrl}\\\\].*");
    }

    static URL resolve(URL base,String value){
        if(value==null||value.trim().isEmpty())return null;
        try{
            String href=value.trim().replace(" ","%20");
            if(href.startsWith("?"))href=base.getPath()+href;
            URL result=new URL(base,href);
            if(!valid(result))return null;
            // Some HTTPS feeds (including Lib.ru) still publish absolute HTTP links.
            if("https".equals(base.getProtocol())&&"http".equals(result.getProtocol())&&
                    base.getHost().equalsIgnoreCase(result.getHost())&&result.getPort()<0)
                return new URL("https:"+result.toString().substring(5));
            return result;
        }catch(MalformedURLException bad){return null;}
    }

    static final class Page {
        String title="";
        URL next,search;
        final List<Entry> rows=new ArrayList<>();
        final List<Entry> covers=new ArrayList<>();
    }
    static final class Entry {
        String title="",author="",summary="",byline="";
        int searchRank;
        URL section;
        boolean detail;
        URL cover;
        String series="",volume="";
        boolean isWork(){return !books.isEmpty()||detail&&section!=null;}
        final List<Edition> books=new ArrayList<>();
        void author(String value){
            if(!value.isEmpty()&&author.length()<240)author+=author.isEmpty()?value:", "+value;
        }
        void prepareByline(){
            if(books.isEmpty()){
                byline=author.isEmpty()&&summary.length()<100?summary:author;
                return;
            }
            Set<String> types=new LinkedHashSet<>();
            for(Edition edition:books)types.add(edition.type());
            byline=author+(author.isEmpty()?"":"  —  ")+String.join(", ",types);
        }
    }
    static final class Edition {
        final URL url;
        final String format,label;
        Edition(URL url,String format,String label){this.url=url;this.format=format;this.label=label;}
        String type(){return "fbz".equals(format)?"FB2.ZIP":format.toUpperCase(Locale.ROOT);}
        int description(){
            String name=label.toLowerCase(Locale.ROOT).trim();
            if(name.contains("no images")||name.contains("without images")||name.contains("без иллюстраций"))return R.string.net_plain;
            if(name.contains("send-to-kindle")||name.contains("send to kindle"))return R.string.net_kindle;
            if(name.contains("older e-reader")||name.contains("older device"))return R.string.net_legacy;
            if(name.contains("with images")||name.contains("illustrated")||name.contains("с иллюстрациями"))return R.string.net_illustrated;
            if(name.contains("e-readers"))return R.string.net_compatible;
            if(name.contains("newer device"))return R.string.net_modern;
            return 0;
        }
        int priority(){
            if(!"epub".equals(format))return 4;
            int hint=description();
            if(hint==R.string.net_illustrated)return 0;
            if(hint==R.string.net_kindle||hint==R.string.net_legacy)return 3;
            return hint==R.string.net_plain?2:1;
        }
    }

    private static String format(URL url,String mime){
        String ext=Book.extension(url.getPath());
        if(ext.equals("fbz")||mime.equals("application/fb2+zip")||mime.equals("application/x-fb2+zip"))return "fbz";
        if(ext.equals("azw3")||ext.equals("cbz"))return ext;
        if(mime.equals("application/fb2+xml")||mime.equals("application/fictionbook+xml"))return "fb2";
        String typed=Book.extensionForMime(mime);
        if(typed!=null&&Book.FORMATS.contains(typed)&&!"zip".equals(typed)&&
                !("txt".equals(typed)&&Book.FORMATS.contains(ext)))ext=typed;
        return Book.FORMATS.contains(ext)&&!Arrays.asList("html","htm","xhtml").contains(ext)?ext:null;
    }

    private static void link(Page page,Entry row,URL base,String href,String type,String rel,String label){
        URL url=resolve(base,href);
        if(url==null)return;
        String mime=type.split(";",2)[0].trim().toLowerCase(Locale.ROOT);
        boolean feed=mime.equals("application/atom+xml")||mime.equals("application/opds+json")
                ||mime.equals("application/opds-publication+json");
        if(row==null){
            if(rel.equals("next"))page.next=url;
            if(rel.equals("search")&&(page.search==null||template(url)))page.search=url;
        }else if(rel.equals("http://opds-spec.org/image")||rel.equals("https://opds-spec.org/image")){
            row.cover=url;
        }else if(rel.matches("https?://opds-spec\\.org/acquisition(/open-access)?")||rel.equals("acquisition")){
            String ext=format(url,mime);
            if(ext!=null)row.books.add(new Edition(url,ext,label));
        }else if((feed||mime.isEmpty()&&rel.equals("subsection"))&&!rel.equals("self")&&
                !rel.equals("related")&&!rel.equals("collection")&&!rel.equals("up")&&
                (row.section==null||rel.equals("subsection"))){
            row.section=url;
            row.detail=mime.equals("application/opds-publication+json")||
                    mime.equals("application/atom+xml")&&type.replace(" ","").contains("type=entry")||
                    url.getHost().equalsIgnoreCase("www.gutenberg.org")&&url.getPath().matches("/ebooks/\\d+\\.opds/?");
        }
    }

    private static String clean(String value){
        if(value.length()>600)value=value.substring(0,600);
        return value.replaceAll("\\s+"," ").trim();
    }
    private static String attribute(XmlPullParser xml,String key){
        String value=xml.getAttributeValue(null,key);
        return value==null?"":value;
    }
    private static String text(XmlPullParser xml) throws Exception {
        int depth=xml.getDepth();
        StringBuilder out=new StringBuilder();
        while(xml.next()!=XmlPullParser.END_TAG||xml.getDepth()!=depth){
            if(xml.getEventType()==XmlPullParser.END_DOCUMENT)throw new IOException();
            if(xml.getEventType()==XmlPullParser.TEXT&&out.length()<600)out.append(xml.getText());
        }
        return clean(out.toString());
    }
    private static XmlPullParser parser(byte[] bytes) throws Exception {
        XmlPullParser xml=Xml.newPullParser();
        xml.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false);
        xml.setInput(new ByteArrayInputStream(bytes),null);
        xml.nextTag();
        return xml;
    }
    static Page parse(URL base,byte[] bytes) throws Exception {
        Page page=new Page();
        String raw=new String(bytes,StandardCharsets.UTF_8).trim();
        if(raw.startsWith("\ufeff"))raw=raw.substring(1).trim();
        if(raw.startsWith("{")){
            try{json(page,base,new JSONObject(raw));}
            catch(StackOverflowError nested){throw new IOException("Nested OPDS document");}
        }
        else{
            // Lib.ru emits HTML spaces in Atom and omits the closing feed on search pages.
            if("lib.ru".equalsIgnoreCase(base.getHost())){
                // GrepSearch can append an HTML error page inside a 200 Atom response.
                if(raw.contains("Status: 404 Not Found")&&raw.contains("server is too overloaded for searching"))
                    throw new CatalogClient.Problem(R.string.net_overloaded);
                raw=raw.replace("&nbsp;"," ");
                if(raw.endsWith("</entry>"))raw+="</feed>";
                bytes=raw.getBytes(StandardCharsets.UTF_8);
            }
            atom(page,base,parser(bytes));
        }
        if(base.getHost().equalsIgnoreCase("www.gutenberg.org")){
            page.search=resolve(base,"/ebooks/search.opds/?query={searchTerms}");
            // Gutenberg's book links carry the author in <content type="text">.
            for(Entry row:page.rows){
                if(row.detail&&row.author.isEmpty()&&row.summary.length()<100)row.author(row.summary);
            }
            // Gutenberg splits a single work into separate image/no-image entries.
            if(base.getPath().matches("/ebooks/\\d+\\.opds")&&page.rows.size()>1){
                Entry first=page.rows.get(0);
                for(int i=1;i<page.rows.size();){
                    Entry other=page.rows.get(i);
                    if(first.title.equals(other.title)&&first.author.equals(other.author)&&!other.books.isEmpty()){
                        first.books.addAll(other.books);page.rows.remove(i);
                    }else i++;
                }
            }
        }else if(base.getHost().equalsIgnoreCase("lib.ru")){
            page.rows.removeIf(row->row.title.matches("_+")||row.books.isEmpty()&&row.section!=null&&
                    row.section.toString().equals(base.toString()));
            String heading="";
            String folder="";
            for(Entry row:page.rows){
                if(!row.books.isEmpty())row.title=row.title.replaceFirst("\\s+\\(\\s*\\d+[kK]\\s*\\)$","");
                boolean numbered=row.books.isEmpty()&&row.title.matches("\\d+\\.\\s+.+");
                if(numbered)row.title=row.title.replaceFirst("^\\d+\\.\\s+","");
                if(row.title.length()>5&&row.title.equals(row.title.toUpperCase(Locale.ROOT))&&row.title.matches(".*[А-ЯЁ].*")){
                    String lower=row.title.toLowerCase(Locale.ROOT);
                    row.title=numbered?android.icu.lang.UCharacter.toTitleCase(Locale.ROOT,lower,null):
                            row.title.substring(0,1)+lower.substring(1);
                }
                if(numbered&&row.section!=null){
                    heading=row.title;
                    folder=row.section.toString();
                }else if(!folder.isEmpty()&&row.author.isEmpty()&&!row.books.isEmpty()&&
                        row.books.get(0).url.toString().startsWith(folder))row.author(heading);
                if(row.summary.matches("\\(\\s*\\d+\\s*\\)"))row.summary=row.summary.replace(" ","");
            }
        }
        page.rows.removeIf(row->row.books.isEmpty()&&row.section!=null&&(
                row.summary.matches("\\(\\s*0\\s*\\)")||row.section.toString().equals(base.toString())||
                base.getHost().equalsIgnoreCase("lib.ru")&&row.section.toString().equals(MOSHKOV)));
        // Do this on the parser thread, after merging editions.
        for(Entry entry:page.rows)entry.prepareByline();
        return page;
    }
    private static void atom(Page page,URL base,XmlPullParser xml) throws Exception {
        boolean single="entry".equals(xml.getName());
        if(!single&&!"feed".equals(xml.getName()))throw new IOException();
        Entry row=null;
        int author=0;
        URL[] bases=new URL[66];bases[0]=base;
        do{
            int depth=xml.getDepth();
            String tag=xml.getName();
            if(depth>64)throw new IOException();
            if(xml.getEventType()==XmlPullParser.START_TAG){
                URL current=resolve(bases[depth-1],xml.getAttributeValue("http://www.w3.org/XML/1998/namespace","base"));
                bases[depth]=current==null?bases[depth-1]:current;
                if(depth==(single?1:2)&&"entry".equals(tag))row=new Entry();
                else if(depth==(row==null||single?2:3)){
                    if("link".equals(tag))link(page,row,bases[depth],attribute(xml,"href"),attribute(xml,"type"),
                            attribute(xml,"rel"),clean(attribute(xml,"title")));
                    else if("title".equals(tag)){
                        if(row==null)page.title=text(xml);else row.title=text(xml);
                    }else if(row!=null&&"author".equals(tag))author=depth;
                    else if(row!=null&&"series".equals(tag))row.series=text(xml);
                    else if(row!=null&&"series_index".equals(tag))row.volume=text(xml);
                    else if(row!=null&&("content".equals(tag)||"summary".equals(tag))&&"text".equals(attribute(xml,"type")))
                        row.summary=text(xml);
                }else if(row!=null&&author!=0&&depth==author+1&&"name".equals(tag))row.author(text(xml));
            }else if(xml.getEventType()==XmlPullParser.END_TAG){
                if(depth==author)author=0;
                if(row!=null&&depth==(single?1:2)&&"entry".equals(tag)){
                    add(page,row);row=null;
                }
            }
        }while(xml.next()!=XmlPullParser.END_DOCUMENT);
    }
    private static void add(Page page,Entry row){
        if(row.title.isEmpty())return;
        // A public cover may exist even when the catalog offers no downloadable edition.
        if(row.cover!=null)page.covers.add(row);
        if(row.section!=null||!row.books.isEmpty())page.rows.add(row);
    }
    private static void jsonLinks(Page page,Entry row,URL base,JSONArray links) throws JSONException {
        if(links==null)return;
        for(int i=0;i<links.length();i++){
            JSONObject l=links.getJSONObject(i);
            JSONArray rels=l.optJSONArray("rel");
            if(rels==null)rels=new JSONArray().put(l.optString("rel"));
            for(int j=0;j<rels.length();j++)link(page,row,base,l.optString("href"),l.optString("type"),rels.optString(j),clean(l.optString("title")));
        }
    }
    private static void json(Page page,URL base,JSONObject data) throws Exception {
        JSONObject meta=data.optJSONObject("metadata");
        if(meta!=null)page.title=clean(meta.optString("title"));
        jsonLinks(page,null,base,data.optJSONArray("links"));
        if(meta==null&&!data.has("navigation")&&!data.has("publications")&&!data.has("groups"))throw new IOException();
        for(String kind:new String[]{"navigation","publications","groups"}){
            JSONArray list=data.optJSONArray(kind);
            if(list==null)continue;
            for(int i=0;i<list.length();i++){
                JSONObject item=list.getJSONObject(i);
                if(kind.equals("groups")){
                    Page group=new Page();json(group,base,item);page.rows.addAll(group.rows);
                }else if(kind.equals("navigation")){
                    Entry row=new Entry();row.title=clean(item.optString("title"));
                    JSONObject stats=item.optJSONObject("properties");
                    if(stats!=null&&stats.optInt("numberOfItems",-1)==0)continue;
                    row.section=resolve(base,item.optString("href"));add(page,row);
                }else publication(page,base,item);
            }
        }
        if(page.rows.isEmpty()&&meta!=null)publication(page,base,data);
    }
    private static void publication(Page page,URL base,JSONObject item) throws JSONException {
        JSONObject meta=item.optJSONObject("metadata");
        if(meta==null)return;
        Entry row=new Entry();row.title=clean(meta.optString("title"));
        JSONArray authors=meta.optJSONArray("author");
        if(authors==null)authors=new JSONArray().put(meta.has("author")?meta.opt("author"):"");
        for(int j=0;j<authors.length();j++){
            JSONObject author=authors.optJSONObject(j);
            row.author(clean(author==null?authors.optString(j,""):author.optString("name")));
        }
        jsonLinks(page,row,base,item.optJSONArray("links"));add(page,row);
    }

    static boolean template(URL url){return url.toString().matches(".*\\{(searchTerms\\??|[?&]query(,[^}]*)?)\\}.*");}
    static URL query(URL url,String term) throws IOException {
        String q=Uri.encode(term.trim());
        String value=url.toString().replace("{searchTerms}",q).replace("{searchTerms?}",q)
                .replaceAll("\\{([?&])query(,[^}]*)?\\}","$1query="+q).replaceAll("\\{[^{}]+\\?\\}","");
        if(!template(url)||value.contains("{"))throw new IOException();
        return new URL(value);
    }
    static URL openSearch(URL base,byte[] bytes) throws Exception {
        XmlPullParser xml=parser(bytes);
        do{
            if(xml.getEventType()==XmlPullParser.START_TAG&&"Url".equals(xml.getName())){
                String type=attribute(xml,"type");
                URL url=resolve(base,attribute(xml,"template"));
                if(url!=null&&template(url)&&(type.contains("atom+xml")||type.contains("opds+json")))return url;
            }
        }while(xml.next()!=XmlPullParser.END_DOCUMENT);
        throw new IOException();
    }
}
