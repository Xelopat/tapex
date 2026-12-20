package ru.readex.reader;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Portable cards only. Device preferences and translator consent never leave the device. */
final class VocabularyTransfer {
    static final int LIMIT=16*1024*1024;
    private static final int MAX_WORDS=30000, MAX_EXAMPLES=100000;

    static byte[] encode(Map<String,?> snapshot) throws JSONException,IOException {
        if(snapshot.size()>MAX_WORDS)throw new IOException("Too many words");
        JSONArray cards=new JSONArray();
        int examples=0;
        for(Map.Entry<String,?> entry:snapshot.entrySet()){
            String key=entry.getKey();
            Vocabulary.Word word=new Vocabulary.Word(key,new JSONObject((String)entry.getValue()));
            JSONObject card=portable(word);
            examples+=card.getJSONArray("examples").length();
            if(examples>MAX_EXAMPLES)throw new IOException("Too many examples");
            card.put("language",key.substring(0,key.indexOf('|')));
            cards.put(card);
        }
        byte[] bytes=cards.toString().getBytes(StandardCharsets.UTF_8);
        if(bytes.length>LIMIT)throw new IOException("Dictionary too large");
        return bytes;
    }

    static JSONObject portable(Vocabulary.Word word) throws JSONException {
        JSONObject data=new JSONObject().put("word",word.text).put("time",word.time)
            .put("id",word.data.getString("id")).put("meaning",word.meaning).put("unified",true);
        copySource(data,word);
        if(word.data.has("translationLemma"))data.put("translationLemma",word.data.getString("translationLemma"));
        JSONArray examples=new JSONArray();
        Set<String> seen=new HashSet<>();
        appendExamples(examples,seen,word);
        return data.put("examples",examples);
    }

    private static void copySource(JSONObject data,Vocabulary.Word word) throws JSONException {
        if(!word.definition.isEmpty())data.put("definition",word.definition)
            .put("lemma",word.data.optString("lemma",word.text)).put("suggested",word.data.optBoolean("suggested"));
    }

    private static void appendExamples(JSONArray examples,Set<String> seen,Vocabulary.Word word) throws JSONException {
        for(int i=0;i<word.examples.length();i++){
            JSONObject example=new JSONObject().put("book",word.book(i)).put("example",word.example(i));
            if(seen.add(example.toString()))examples.put(example);
        }
    }

    private static String string(JSONObject card,String name) throws JSONException {
        Object value=card.get(name);
        if(!(value instanceof String))throw new JSONException("Invalid dictionary text");
        return (String)value;
    }

    static Vocabulary.Word read(JSONObject card) throws JSONException,IOException {
        String title=string(card,"word"),language=string(card,"language"),id=string(card,"id");
        if(!Vocabulary.valid(title)||!title.equals(Vocabulary.clean(title))||!language.matches("(?:[a-z]{2,8})?")||
                !id.matches("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")||card.getLong("time")<0||
                !Boolean.TRUE.equals(card.get("unified")))throw new IOException("Invalid dictionary card");
        string(card,"meaning");
        if(card.has("translationLemma"))string(card,"translationLemma");
        if(card.has("definition")){
            string(card,"definition");
            string(card,"lemma");
            card.getBoolean("suggested");
        }
        JSONArray examples=card.getJSONArray("examples");
        for(int i=0;i<examples.length();i++){
            JSONObject example=examples.getJSONObject(i);
            string(example,"book");
            string(example,"example");
        }
        return new Vocabulary.Word(Vocabulary.key(title,language),card);
    }

    static final class Conflict {
        final Vocabulary.Word local,incoming;
        Conflict(Vocabulary.Word local,Vocabulary.Word incoming){this.local=local;this.incoming=incoming;}
    }

    final List<Conflict> conflicts=new ArrayList<>();
    final int count;
    int added,updated;
    private final Map<String,?> original;
    private final Map<String,String> changes=new LinkedHashMap<>();

    VocabularyTransfer(Context context,byte[] content) throws IOException,JSONException {
        original=Vocabulary.storage(context).getAll();
        Map<String,String> byId=new HashMap<>();
        for(Map.Entry<String,?> entry:original.entrySet()){
            JSONObject local=new JSONObject((String)entry.getValue());
            byId.put(local.getString("id"),entry.getKey());
        }
        JSONArray cards=new JSONArray(new String(content,StandardCharsets.UTF_8));
        count=cards.length();
        if(count>MAX_WORDS)throw new IOException("Too many words");
        Set<String> ids=new HashSet<>(),keys=new HashSet<>(),used=new HashSet<>();
        int examples=0;
        for(int i=0;i<count;i++){
            JSONObject card=cards.getJSONObject(i);
            examples+=card.getJSONArray("examples").length();
            if(examples>MAX_EXAMPLES)throw new IOException("Too many examples");
            Vocabulary.Word incoming=read(card);
            String id=card.getString("id");
            if(!ids.add(id)||!keys.add(incoming.key))throw new IOException("Duplicate dictionary card");
            // A rename keeps its ID. Independently added words match by language and spelling.
            String key=byId.getOrDefault(id,incoming.key);
            if(!used.add(key)||!key.startsWith(card.getString("language")+"|"))
                throw new IOException("Ambiguous dictionary card");
            String saved=(String)original.get(key);
            if(saved==null){
                added++;
                changes.put(key,portable(incoming).toString());
                continue;
            }
            Vocabulary.Word local=new Vocabulary.Word(key,new JSONObject(saved));
            String combined=Vocabulary.withResult(local.meaning,incoming.meaning);
            boolean conflict=!local.meaning.isEmpty()&&!combined.equals(local.meaning);
            if(conflict||!local.key.equals(incoming.key))conflicts.add(new Conflict(local,incoming));
            JSONObject merged=portable(local);
            JSONArray all=new JSONArray();
            Set<String> seen=new HashSet<>();
            appendExamples(all,seen,local);
            appendExamples(all,seen,incoming);
            boolean newSource=local.definition.isEmpty()&&!incoming.definition.isEmpty();
            boolean newTranslation=!merged.has("translationLemma")&&incoming.data.has("translationLemma");
            if(newTranslation)merged.put("translationLemma",incoming.data.getString("translationLemma"));
            if(newSource)copySource(merged,incoming);
            if(newTranslation||newSource||all.length()!=local.examples.length()||!combined.equals(local.meaning)){
                merged.put("meaning",combined).put("examples",all).put("time",Math.max(local.time,incoming.time));
                changes.put(key,merged.toString());
                updated++;
            }
        }
    }

    void commit(Context context) throws JSONException {
        SharedPreferences prefs=Vocabulary.storage(context);
        if(!prefs.getAll().equals(original))throw new JSONException("Dictionary changed during preview");
        if(changes.isEmpty())return;
        SharedPreferences.Editor edit=prefs.edit();
        for(Map.Entry<String,String> entry:changes.entrySet())edit.putString(entry.getKey(),entry.getValue());
        edit.apply();
    }
}
