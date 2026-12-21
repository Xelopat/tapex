package ru.readex.reader;

import android.content.res.AssetManager;
import android.net.Uri;
import org.json.*;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Convert navigation feeds and publisher indexes into searchable works. */
final class CatalogBooks {
    static final String WIKI="https://ru.wikisource.org/";
    static final String TOLSTOY="https://tolstoy.ru/creativity/90-volume-collection-of-the-works/";

    static String key(String s){
        return s.toLowerCase(Locale.ROOT).replace('ё','е').replaceAll("[^\\p{L}\\p{N}]+"," ").trim();
    }
    private static boolean containsWords(String text,String query){
        if(query.isEmpty())return false;
        String words=" "+text+" ";
        for(String word:query.split(" "))if(!words.contains(" "+word+" "))return false;
        return true;
    }

    // One hop at most. A Lib.ru author can occur both as a heading and as
    // a matching link. Never walk category trees or fetch arbitrary origins.
    static Opds.Page books(CatalogClient client,Opds.Page page,String query,boolean moshkov) throws Exception {
        String term=key(query);
        Set<String> seen=new HashSet<>();
        List<Opds.Entry> works=new ArrayList<>();
        Opds.Entry author=null;
        for(Opds.Entry row:page.rows){
            if(row.isWork())add(works,seen,row);
            else if(moshkov&&author==null&&row.section!=null&&
                    row.section.toString().startsWith(Opds.MOSHKOV)&&row.section.getQuery()==null&&
                    containsWords(key(row.title),term)&&row.title.split(" ").length<=5)
                author=row;
        }
        if(author!=null){
            try{
                Opds.Page shelf=client.page(author.section,null);
                for(Opds.Entry row:shelf.rows){
                    if(row.books.isEmpty())continue;
                    if(row.author.isEmpty()){
                        row.author(author.title);row.prepareByline();
                    }
                    add(works,seen,row);
                }
            }catch(InterruptedIOException interrupted){
                if(Thread.currentThread().isInterrupted()||works.isEmpty())throw interrupted;
            }catch(Exception unavailable){
                if(works.isEmpty())throw unavailable;
            }
        }
        page.rows.clear();page.rows.addAll(works);
        new CatalogQuery(query).order(page,false);
        return page;
    }
    private static void add(List<Opds.Entry> works,Set<String> seen,Opds.Entry row){
        String url=(row.books.isEmpty()?row.section:row.books.get(0).url).toString();
        if(seen.add(url))works.add(row);
    }

    // Query only titles in the main namespace. The export service gets the
    // unmodified page name only after the user explicitly selects EPUB.
    static Opds.Page wiki(CatalogClient client,String query) throws Exception {
        String term=query.replace('"',' ').trim();
        if(key(term).isEmpty())return new Opds.Page();
        URL url=new URL(WIKI+"w/api.php?action=query&format=json&generator=search&gsrlimit=50"+
                "&gsrnamespace=0&prop=pageprops&ppprop=disambiguation&gsrsearch="+Uri.encode("intitle:\""+term+"\""));
        return client.get(url,(at,data,size)->wikiPage(new JSONObject(
                new String(CatalogClient.document(data),StandardCharsets.UTF_8)),term));
    }
    static Opds.Page wikiPage(JSONObject data,String term) throws Exception {
        if(data.has("error"))throw new CatalogClient.Problem(R.string.net_bad_feed);
        Opds.Page page=new Opds.Page();
        JSONObject q=data.optJSONObject("query");
        JSONObject pages=q==null?null:q.optJSONObject("pages");
        if(pages==null)return page;
        List<JSONObject> ordered=new ArrayList<>();
        for(Iterator<String> it=pages.keys();it.hasNext();)ordered.add(pages.getJSONObject(it.next()));
        ordered.sort(Comparator.comparingInt(v->v.optInt("index",Integer.MAX_VALUE)));
        for(JSONObject item:ordered){
            String name=item.optString("title").trim();
            JSONObject props=item.optJSONObject("pageprops");
            if(item.optInt("ns",-1)!=0||name.isEmpty()||name.contains("/")||item.has("missing")||
                    props!=null&&props.has("disambiguation"))continue;
            Opds.Entry row=new Opds.Entry();
            int suffix=name.lastIndexOf(" (");
            if(suffix>0&&name.endsWith(")")){
                row.title=name.substring(0,suffix);
                row.author(name.substring(suffix+2,name.length()-1));
            }else row.title=name;
            URL file=new URL("https://ws-export.wmcloud.org/?lang=ru&format=epub&page="+Uri.encode(name));
            row.books.add(new Opds.Edition(file,"epub","Викитека"));
            row.prepareByline();page.rows.add(row);
        }
        return books(null,page,term,false);
    }

    // Compact publisher index from tolstoy.ru. Search stays on device.
    static Opds.Page tolstoy(AssetManager assets,String query) throws IOException {
        Opds.Page page=new Opds.Page();
        CatalogQuery search=new CatalogQuery(query);
        String term=search.key;
        if(!query.isEmpty()&&term.isEmpty())return page;
        try(BufferedReader in=new BufferedReader(new InputStreamReader(assets.open("tolstoy.tsv"),StandardCharsets.UTF_8))){
            for(String line;(line=in.readLine())!=null;){
                String[] fields=line.split("\t");
                Opds.Entry row=new Opds.Entry();
                row.title=fields[1]+" (том "+fields[0]+")";
                row.author("Лев Николаевич Толстой");
                String haystack=key(row.title+" "+row.author+" Leo Tolstoy");
                row.searchRank=search.rank(row);
                boolean matches=true;
                for(String word:term.split(" "))if(!haystack.contains(word)){matches=false;break;}
                if(row.searchRank==CatalogQuery.UNRELATED&&(!matches||!search.volumes.isEmpty()))continue;
                for(int i=2;i<fields.length;i++){
                    URL file=new URL("https://tolstoy.ru"+fields[i]);
                    row.books.add(new Opds.Edition(file,Book.extension(file.getPath()),"Tolstoy.ru"));
                }
                row.prepareByline();page.rows.add(row);
            }
        }
        if(!term.isEmpty())page.rows.sort(Comparator.comparingInt(row->row.searchRank));
        return page;
    }
}
