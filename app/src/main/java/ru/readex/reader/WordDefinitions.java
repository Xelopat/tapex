package ru.readex.reader;

import android.net.Uri;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;

/** Plain text only. Never send the book, the example, or a personal annotation. */
final class WordDefinitions {
    private static final String SITE="https://ru.wiktionary.org";
    private static final Pattern WORD=Pattern.compile("[а-яё]+(?:-[а-яё]+)*");
    private static final Pattern FORM=Pattern.compile(
        "(?iu)^форма .+? (?:существительного|прилагательного|глагола|причастия|числительного|местоимения) ([а-яё-]+)[.]?$");
    private static final Pattern HEADER=Pattern.compile("^(=+)\\s*(.*?)\\s*\\1$");
    private static final int LIMIT=1024*1024;
    final String title,definition;
    final boolean suggested;

    WordDefinitions(String title,String definition,boolean suggested){
        this.title=title;
        this.definition=definition;
        this.suggested=suggested;
    }

    static String term(String text){
        String value=Normalizer.normalize(text,Normalizer.Form.NFC).toLowerCase(Locale.ROOT)
            .replace("\u0301","").replace('‑','-').trim();
        return value.length()<=80&&WORD.matcher(value).matches()?value:"";
    }

    static String article(String title){return SITE+"/wiki/"+Uri.encode(title);}

    // Limit snippets to three meanings. In homonyms, take one from each section first.
    static String definitions(String extract){
        boolean russian=false;
        List<List<String>> groups=new ArrayList<>();
        List<String> group=null;
        for(String raw:extract.split("\n")){
            String line=raw.trim();
            Matcher header=HEADER.matcher(line);
            if(header.matches()){
                String name=header.group(2).trim();
                if(header.group(1).length()==1)russian=name.equalsIgnoreCase("Русский");
                group=null;
                if(russian&&(name.equalsIgnoreCase("Значение")||name.equalsIgnoreCase("Значения"))){
                    group=new ArrayList<>();
                    groups.add(group);
                }
                continue;
            }
            if(group==null||group.size()>=3)continue;
            int example=line.indexOf('◆');
            if(example>=0)line=line.substring(0,example);
            line=line.replaceAll("\\[\\d+\\]","").replaceAll("\\s+"," ").trim();
            if(line.length()<2||line.startsWith("Отсутствует")||line.startsWith("Значение неизвестно")||
                    !line.codePoints().anyMatch(Character::isLetter))continue;
            if(line.length()>270){
                int space=line.lastIndexOf(' ',270);
                line=line.substring(0,space>180?space:270)+"…";
            }
            group.add(line);
        }
        LinkedHashSet<String> result=new LinkedHashSet<>();
        for(int i=0;i<3;i++)for(List<String> meanings:groups){
            if(i<meanings.size())result.add(meanings.get(i));
            if(result.size()==3)return String.join("\n\n",result);
        }
        return String.join("\n\n",result);
    }

    // Only follow an explicit, unambiguous lemma in a Russian inflection entry.
    static String lemma(String extract){
        boolean russian=false;
        String found="";
        for(String raw:extract.split("\n")){
            String line=raw.trim().replace("\u0301","");
            Matcher header=HEADER.matcher(line);
            if(header.matches()&&header.group(1).length()==1)russian=header.group(2).trim().equals("Русский");
            if(!russian)continue;
            Matcher match=FORM.matcher(line);
            if(!match.matches())continue;
            String next=term(match.group(1));
            if(!found.isEmpty()&&!next.equals(found))return "";
            found=next;
        }
        return found;
    }

    static List<String> variants(String word){
        if(word.length()<5)return Collections.emptyList();
        String stem=word.replaceFirst("(ами|ями|ому|ему|ого|его|ах|ях|ов|ей|ом|ем|ой|ам|ям|а|у|е|ы|и|я|ю)$","");
        if(stem.equals(word)||stem.length()<3)return Collections.emptyList();
        List<String> forms=new ArrayList<>();
        for(String suffix:new String[]{"","а","я","о","ь"}){
            String candidate=stem+suffix;
            if(!candidate.equals(word))forms.add(candidate);
        }
        return forms;
    }

    private static JSONArray query(List<String> terms) throws IOException,JSONException{
        String path="/w/api.php?action=query&prop=extracts&explaintext=1&exlimit=5&redirects=1&formatversion=2&format=json&titles=";
        return request(new URL(SITE+path+Uri.encode(String.join("|",terms))))
            .getJSONObject("query").getJSONArray("pages");
    }

    static String translationPair(String text,String language,String nativeLanguage,String secondLanguage){
        String source=sourceLanguage(text,Locale.forLanguageTag(language).getLanguage());
        if(source.isEmpty())return "";
        String target=nativeLanguage;
        if(source.equals(nativeLanguage))target=source.equals("en")?secondLanguage:"en";
        return source.equals(target)||target.isEmpty()?"":source+"|"+target;
    }

    private static String sourceLanguage(String text,String language){
        // Metadata helps distinguish languages that share a script. Do not
        // trust a Spanish book tag for a Russian word entered by hand.
        if(text.codePoints().anyMatch(c->Character.UnicodeScript.of(c)==Character.UnicodeScript.CYRILLIC))
            return Arrays.asList("uk","be","bg","mk","sr").contains(language)?language:"ru";
        if(text.codePoints().anyMatch(c->Character.UnicodeScript.of(c)==Character.UnicodeScript.LATIN))
            return Arrays.asList("de","fr","es","it","pl","pt","tr","nl","sv","cs","fi","ro","da","vi","id","hu").contains(language)?language:"en";
        if(text.codePoints().anyMatch(c->Character.UnicodeScript.of(c)==Character.UnicodeScript.HIRAGANA||
            Character.UnicodeScript.of(c)==Character.UnicodeScript.KATAKANA))return "ja";
        if(text.codePoints().anyMatch(c->Character.UnicodeScript.of(c)==Character.UnicodeScript.HAN))return language.equals("ja")?"ja":"zh";
        if(Arrays.asList("ja","zh","ko","ar","he","hi","el").contains(language))return language;
        return "";
    }

    static String translate(String text,String pair) throws IOException,JSONException{
        URL url=new URL("https://api.mymemory.translated.net/get?q="+Uri.encode(text)+"&langpair="+Uri.encode(pair));
        JSONObject data=request(url);
        if(data.optInt("responseStatus")!=200||data.optBoolean("quotaFinished"))throw new IOException("Translation unavailable");
        String value=data.getJSONObject("responseData").optString("translatedText","").trim();
        if(value.isEmpty()||value.length()>2000||value.equalsIgnoreCase(text))throw new IOException("No translation");
        return value;
    }

    private static JSONObject request(URL url) throws IOException,JSONException{
        HttpsURLConnection http=(HttpsURLConnection)url.openConnection();
        http.setInstanceFollowRedirects(false);
        http.setConnectTimeout(5000);
        http.setReadTimeout(6500);
        http.setUseCaches(false);
        http.setRequestProperty("User-Agent","TapexReader/0.18 (https://tapex-reader.ru/)");
        try{
            if(http.getResponseCode()!=200)throw new IOException("Dictionary unavailable");
            try(InputStream input=http.getInputStream();ByteArrayOutputStream out=new ByteArrayOutputStream()){
                byte[] buffer=new byte[8192];
                for(int n;(n=input.read(buffer))!=-1;){
                    if(out.size()+n>LIMIT)throw new IOException("Dictionary response too large");
                    out.write(buffer,0,n);
                }
                return new JSONObject(new String(out.toByteArray(),StandardCharsets.UTF_8));
            }
        }finally{http.disconnect();}
    }

    static WordDefinitions lookup(String text) throws IOException,JSONException{
        String word=term(text);
        if(word.isEmpty())return null;
        JSONObject page=query(Collections.singletonList(word)).getJSONObject(0);
        String extract=page.optString("extract");
        String meanings=definitions(extract);
        if(!meanings.isEmpty())return new WordDefinitions(page.getString("title"),meanings,false);
        String base=lemma(extract);
        boolean guess=base.isEmpty();
        List<String> alternatives=guess?variants(word):Collections.singletonList(base);
        if(alternatives.isEmpty()||alternatives.contains(word))return null;
        JSONArray pages=query(alternatives);
        WordDefinitions candidate=null;
        for(int i=0;i<pages.length();i++){
            JSONObject entry=pages.getJSONObject(i);
            String details=definitions(entry.optString("extract"));
            if(details.isEmpty())continue;
            if(candidate!=null)return null;
            candidate=new WordDefinitions(entry.getString("title"),details,guess);
        }
        return candidate;
    }
}
