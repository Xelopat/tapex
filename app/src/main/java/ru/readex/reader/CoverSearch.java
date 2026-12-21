package ru.readex.reader;

import android.content.Context;
import android.graphics.Bitmap;
import java.io.*;
import java.net.URL;
import java.util.*;

/** Covers from the enabled, supported OPDS feeds. Only the title leaves the device. */
final class CoverSearch {
    private static final int LIMIT=2*1024*1024;
    private CoverSearch(){}

    static List<CatalogSearch.Source> sources(Context context){
        android.content.SharedPreferences saved=context.getSharedPreferences("network-libraries",0);
        Set<String> disabled=saved.getStringSet("disabled",Collections.emptySet());
        List<CatalogSearch.Source> sources=NetworkLibrary.customSources(saved);
        sources.removeIf(s->!s.covers||s.calibre||!s.url.startsWith("https://"));
        sources.add(new CatalogSearch.Source("Project Gutenberg",Opds.GUTENBERG,false));
        sources.removeIf(s->disabled.contains(s.url)||disabled.contains(s.url+"/"));
        return sources;
    }

    static boolean sameAuthor(String author,String candidate){
        String writer=CatalogBooks.key(author);
        if(writer.isEmpty())return false;
        String[] wanted=writer.split(" "),actual=CatalogBooks.key(candidate).split(" ");
        Arrays.sort(wanted);Arrays.sort(actual);
        if(Arrays.equals(wanted,actual))return true;
        // Different transliterations may omit an unstressed vowel. Require
        // one full matching name and the same consonants in the other.
        if(wanted.length!=2||actual.length!=2)return false;
        for(int i=0;i<2;i++)for(int k=0;k<2;k++){
            if(wanted[i].length()<3||!wanted[i].equals(actual[k]))continue;
            String a=wanted[1-i],b=actual[1-k];
            if(!a.matches("[а-я]{5,}")||!b.matches("[а-я]{5,}")||Math.abs(a.length()-b.length())>2)continue;
            String consonants=a.replaceAll("[аеиоуыэюя]","");
            if(consonants.length()>=4&&consonants.equals(b.replaceAll("[аеиоуыэюя]","")))return true;
        }
        return false;
    }

    private static final java.util.regex.Pattern TAG=java.util.regex.Pattern.compile(
        "(?iu)\\s*(?:\\[|\\()\\s*(?:litres|литрес|ocr|си|лп|самиздат|фрагмент|отрывок|полный вариант|с иллюстрациями|иллюстрации|си\\s*\\+\\s*иллюстрации|\\d+\\s*[kк])\\s*(?:\\]|\\))\\s*");
    static final java.util.regex.Pattern VOLUME=java.util.regex.Pattern.compile(
        "(?iu)\\b(том|книга|часть|vol\\.?|volume|book|глава)\\s*№?\\s*(\\d+|[ivxl]+)\\b");
    static String clean(String title){
        String cleaned=TAG.matcher(title.replace('_',' ')).replaceAll(" ").replaceAll("\\s+"," ").trim();
        return cleaned.isEmpty()?title.trim():cleaned;
    }
    static String query(String title){
        String spaced=clean(title).replaceAll("\\s*[‐‑‒–—−-]\\s*"," - ").trim();
        if(spaced.matches("^\\p{L}\\s+\\p{L}+$"))spaced=spaced.replaceFirst("\\s+"," - ");
        return spaced;
    }

    static String number(String title,String explicit){
        java.util.regex.Matcher m=VOLUME.matcher(title);
        return normalizeNumber(m.find()?m.group(2):explicit);
    }

    static String normalizeNumber(String value){
        String n=value.toLowerCase(Locale.ROOT).replaceFirst("[.,]0+$","");
        if(n.matches("[ivxl]+")){
            int sum=0,last=0;
            for(int i=n.length()-1;i>=0;i--){
                int next=new int[]{1,5,10,50}["ivxl".indexOf(n.charAt(i))];
                sum+=next<last?-next:next;last=next;
            }
            return String.valueOf(sum);
        }
        return n.replaceFirst("^0+(?=\\d)","");
    }
    static int score(Opds.Entry row,String title,String author,String series,String volume){
        if(row.cover==null)return -1;
        String wanted=CatalogBooks.key(clean(title)),actual=CatalogBooks.key(clean(row.title));
        if(wanted.isEmpty()||actual.isEmpty())return -1;
        String a=number(title,volume),b=number(row.title,row.volume);
        if(!a.isEmpty()&&!b.isEmpty()&&!a.equals(b))return -1;
        boolean writer=!author.trim().isEmpty()&&sameAuthor(author,row.author);
        int score;
        if(wanted.equals(actual))score=80;
        else{
            Set<String> words=new HashSet<>(Arrays.asList(wanted.split(" ")));
            Set<String> other=new HashSet<>(Arrays.asList(actual.split(" ")));
            int count=Math.max(words.size(),other.size());
            words.retainAll(other);
            if(!writer||words.size()<2||words.size()*3<count*2)return -1;
            score=30+20*words.size()/count;
        }
        if(!author.trim().isEmpty()&&!row.author.isEmpty()&&!writer)return -1;
        if(writer)score+=25;
        if(!a.isEmpty()&&a.equals(b))score+=15;
        if(!series.isEmpty()&&CatalogBooks.key(series).equals(CatalogBooks.key(row.series)))score+=12;
        if(CatalogBooks.key(title).equals(CatalogBooks.key(row.title)))score+=5;
        return score;
    }
    static final class Choice {
        final String source,title,author,digest;
        final Bitmap image;
        final int score;
        Choice(String source,Opds.Entry row,Bitmap image,String digest,int score){
            this.source=source;this.title=row.title;this.author=row.author;this.image=image;this.digest=digest;this.score=score;
        }
    }

    // Search results link to a detail feed. Derive the standard cover URL locally
    // so ranking does not require fetching a detail page for every match.
    static void addGutenbergCovers(Opds.Page page) throws java.net.MalformedURLException {
        for(Opds.Entry row:page.rows){
            if(row.cover!=null||row.section==null||!"www.gutenberg.org".equalsIgnoreCase(row.section.getHost()))continue;
            java.util.regex.Matcher match=java.util.regex.Pattern.compile("/ebooks/([0-9]+)\\.opds/?").matcher(row.section.getPath());
            if(!match.matches())continue;
            String id=match.group(1);
            row.cover=new URL("https://www.gutenberg.org/cache/epub/"+id+"/pg"+id+".cover.medium.jpg");
            page.covers.add(row);
        }
    }

    static void find(CatalogSearch.Source source,String title,String author,String series,String volume,
                     java.util.function.Consumer<Choice> receive) throws Exception {
        URL root=new URL(source.url);
        CatalogClient client=new CatalogClient(root,true);
        Opds.Page page;
        if(source.url.equals(Opds.GUTENBERG)){
            page=client.page(Opds.resolve(root,"/ebooks/search.opds/?query={searchTerms}"),query(title));
            addGutenbergCovers(page);
        }else{
            URL search=client.page(root,null).search;
            if(search==null)return;
            page=client.page(search,query(title));
        }
        Map<Opds.Entry,Integer> scores=new HashMap<>();
        for(Opds.Entry row:page.covers){
            if(!root.getAuthority().equalsIgnoreCase(row.cover.getAuthority())||!"https".equals(row.cover.getProtocol()))continue;
            int value=score(row,title,author,series,volume);
            if(value>=0)scores.put(row,value);
        }
        page.covers.removeIf(row->!scores.containsKey(row));
        page.covers.sort(Comparator.comparingInt(scores::get).reversed());
        Set<String> requested=new HashSet<>();
        Exception failure=null;
        for(Opds.Entry row:page.covers){
            if(Thread.currentThread().isInterrupted())throw new InterruptedException();
            if(requested.size()>=3)break;
            if(!requested.add(row.cover.toString()))continue;
            try{
                Choice choice=client.get(row.cover,(at,in,size)->{
                    if(size>LIMIT)throw new IOException();
                    byte[] bytes=BookMetadata.readBytes(in,LIMIT+1);
                    Bitmap image=bytes.length>LIMIT?null:BookCovers.decodeForEdit(bytes);
                    if(image==null||image.getWidth()<48||image.getHeight()<64)return null;
                    String digest=BookContent.hex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
                    return new Choice(source.name,row,image,digest,scores.get(row));
                });
                if(choice!=null)receive.accept(choice);
            }catch(IOException unavailable){failure=unavailable;}
        }
        if(failure!=null)throw failure;
    }
}
