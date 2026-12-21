package ru.readex.reader;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.*;
import java.util.*;
import static ru.readex.reader.LibraryActivity.StatusFilter;

/** Local saved searches. Membership is derived from the current library, never written to books. */
final class SmartShelves {
    private static final String PREFIX="smart:";
    private static final long DAY=86_400_000L;
    static boolean isSmart(String key){return key!=null&&key.startsWith(PREFIX);}
    final Map<String,Rule> rules=new LinkedHashMap<>();
    private final SharedPreferences preferences;

    SmartShelves(SharedPreferences preferences){
        this.preferences=preferences;
        try{
            JSONArray list=new JSONArray(preferences.getString("smart-shelves","[]"));
            for(int i=0;i<list.length();i++){
                try{
                    Rule rule=new Rule(list.getJSONObject(i));
                    if(isSmart(rule.key)&&!rule.name.isEmpty()&&rule.hasConditions())rules.put(rule.key,rule);
                }catch(JSONException|IllegalArgumentException ignored){}
            }
        }catch(JSONException ignored){}
    }

    boolean duplicate(String key,String name){
        for(Rule other:rules.values())if(!other.key.equals(key)&&
            CatalogRules.normalize(other.name).equals(CatalogRules.normalize(name)))return true;
        return false;
    }

    void save(Rule rule){
        if(!rule.hasConditions()||rule.name.isEmpty()||duplicate(rule.key,rule.name))throw new IllegalArgumentException();
        rules.put(rule.key,rule);
        persist();
    }
    void remove(String key){
        rules.remove(key);
        preferences.edit().remove("expanded:"+key).apply();
        persist();
    }
    private void persist(){
        JSONArray list=new JSONArray();
        try{
            for(Rule rule:rules.values())list.put(rule.json());
        }catch(JSONException impossible){throw new IllegalStateException(impossible);}
        preferences.edit().putString("smart-shelves",list.toString()).apply();
    }

    static final class Rule {
        final String key,name,query,author,series,format,folder;
        final StatusFilter status;
        final int days;
        final boolean pinned;
        private final LibraryQuery terms;
        private final String[] authors,seriesWords;

        Rule(String key,String name,String query,StatusFilter status,String author,String series,
             String format,String folder,int days,boolean pinned){
            this.key=key==null?PREFIX+UUID.randomUUID():key;
            this.name=name.trim();
            this.status=status;
            this.query=query.trim();
            this.author=author.trim();
            this.series=series.trim();
            this.format=format;
            this.folder=folder;
            this.days=days;
            this.pinned=pinned;
            terms=new LibraryQuery(this.query);
            authors=words(this.author);
            seriesWords=words(this.series);
        }
        Rule(JSONObject data)throws JSONException{
            this(data.getString("key"),data.getString("name"),data.getString("query"),
                StatusFilter.valueOf(data.getString("status")),data.getString("author"),data.getString("series"),
                data.getString("format"),data.getString("folder"),data.getInt("days"),data.getBoolean("pinned"));
        }
        JSONObject json()throws JSONException{
            return new JSONObject().put("key",key).put("name",name).put("query",query).put("status",status.name())
                .put("author",author).put("series",series).put("format",format).put("folder",folder)
                .put("days",days).put("pinned",pinned);
        }
        boolean hasConditions(){
            return status!=StatusFilter.ALL||!query.isEmpty()||hasExtras();
        }
        boolean hasExtras(){
            return !author.isEmpty()||!series.isEmpty()||!format.isEmpty()||!folder.isEmpty()||days>0;
        }
        private static String[] words(String field){
            return field.isEmpty()?new String[0]:CatalogRules.normalize(field).split("\\s+");
        }
        private static boolean contains(String haystack,String[] words){
            for(String term:words)if(!haystack.contains(term))return false;
            return true;
        }
        boolean matches(String author,String series,String format,String route,String search){
            return (this.format.isEmpty()||this.format.equals(format))&&route.startsWith(folder)
                &&(authors.length==0||contains(CatalogRules.normalize(author),authors))
                &&(seriesWords.length==0||contains(CatalogRules.normalize(series),seriesWords))
                &&terms.rank(search)!=LibraryQuery.NONE;
        }
        // Progress and first discovery refer to the displayed row of copies. All
        // physical criteria must hold on the same file, including its folder.
        boolean accepts(int progress,long firstAdded,long now){
            return status.accepts(progress)&&(days==0||firstAdded>0&&firstAdded>now-days*DAY);
        }
        boolean includes(Context host,List<Book> files,LibraryFolders folders,Map<String,List<String>> groups){
            for(Book file:files){
                String search="";
                if(!query.isEmpty()){
                    search=file.searchText(host);
                    List<String> names=groups.get(file.identity);
                    if(names!=null)search+=" "+CatalogRules.normalize(String.join(" ",names));
                }
                if(matches(file.author,file.series,format.isEmpty()?"":file.type(),
                        folder.isEmpty()?"":folders.route(file),search))return true;
            }
            return false;
        }
    }
}
