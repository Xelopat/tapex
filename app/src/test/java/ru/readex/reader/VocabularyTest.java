package ru.readex.reader;

import android.content.SharedPreferences;
import org.json.JSONObject;
import org.junit.Test;
import java.lang.reflect.Proxy;
import java.util.*;

import static org.junit.Assert.*;

public class VocabularyTest {
    private final Map<String,String> values=new HashMap<>();
    // Stage preferences writes until apply(), just like a real Editor.
    private final Vocabulary store=new Vocabulary((SharedPreferences) Proxy.newProxyInstance(
        getClass().getClassLoader(),new Class[]{SharedPreferences.class},(p,m,a)->{
            switch(m.getName()){
                case "getAll":return new HashMap<>(values);
                case "contains":return values.containsKey(a[0]);
                case "getString":return values.getOrDefault(a[0],(String)a[1]);
                case "edit":
                    Map<String,String> changes=new HashMap<>();
                    return Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{SharedPreferences.Editor.class},(o,method,args)->{
                        switch(method.getName()){
                            case "remove":changes.put((String)args[0],null);return o;
                            case "putString":changes.put((String)args[0],(String)args[1]);return o;
                            case "apply":
                                changes.forEach((k,v)->{if(v==null)values.remove(k);else values.put(k,v);});
                                return null;
                            default:throw new AssertionError(method);
                        }
                    });
                default:throw new AssertionError(m);
            }
        }));

    private void seed()throws Exception{
        store.save("Beta","en","First example","A");
        store.save("Beta","en","Last example","C");
        store.save("Alpha","en","<quoted>","D");
        store.save("Gamma","en","Third example","B");
        int time=1;
        for(String word:new String[]{"Gamma","Alpha","Beta"}){
            String key=Vocabulary.key(word,"en");
            JSONObject data=new JSONObject(values.get(key)).put("time",time++);
            data.getJSONArray("examples").getJSONObject(0).put("sourceHash","private")
                .put("source",new JSONObject().put("reader","private"));
            values.put(key,data.toString());
        }
    }

    @Test public void stableOrderUsesLatestExampleAndExportsOnlySelection()throws Exception{
        seed();
        List<Vocabulary.Word> words=store.all();
        Vocabulary.sort(words,2,Locale.ENGLISH);
        assertEquals("Gamma",words.get(0).text);
        assertEquals("Beta",words.get(1).text);
        Vocabulary.sort(words,1,Locale.ENGLISH);
        assertEquals("Alpha",words.get(0).text);
        String md=Vocabulary.exportText(words.subList(0,2),"Words",true);
        assertTrue(md.contains("## Alpha")&&md.contains("&lt;quoted&gt;")&&md.contains("First example")&&md.contains("Last example"));
        assertFalse(md.contains("Gamma")||md.contains("private"));
        Vocabulary.sort(words,0,Locale.ENGLISH);
        assertEquals("Beta",words.get(0).text);
        assertTrue(Vocabulary.exportText(words,"Words",false).contains("<quoted>"));
    }

    @Test public void tagBatchIsAtomicAndPortableWithoutLocalPaths()throws Exception{
        seed();
        List<Vocabulary.Word> old=store.all();
        assertTrue(store.setTags(old.subList(1,2),"#Ёж, еж; #Мир книги",false));
        Map<String,String> before=new HashMap<>(values);
        assertFalse(store.setTags(old,"stale",false));
        assertEquals(before,values);
        assertTrue(store.setTags(store.all(),"Еж, Город",false));
        Vocabulary.Word alpha=store.all().get(1);
        assertEquals("#Ёж  #Мир книги  #Город",alpha.labels);
        assertTrue(alpha.search().contains("#город"));
        assertTrue(alpha.examples.getJSONObject(0).has("source"));
        JSONObject portable=VocabularyTransfer.portable(alpha);
        assertFalse(portable.toString().contains("private"));
        assertEquals(3,portable.getJSONArray("tags").length());
        assertTrue(store.setTags(Collections.singletonList(alpha),"",true));
        assertEquals("",store.all().get(1).labels);
    }

    @Test public void localSourceIsRetainedOnlyForMatchingExamples()throws Exception{
        seed();
        Vocabulary.Word beta=store.all().get(0);
        JSONObject incoming=VocabularyTransfer.portable(beta).put("meaning","updated");
        JSONObject row=incoming.getJSONArray("examples").getJSONObject(0);
        assertFalse(row.has("source"));
        VocabularyTransfer.keepLocalLinks(incoming,beta.original);
        assertEquals("private",row.getJSONObject("source").getString("reader"));
        assertEquals("private",row.getString("sourceHash"));
        incoming=VocabularyTransfer.portable(beta);
        row=incoming.getJSONArray("examples").getJSONObject(0).put("example","A new example");
        VocabularyTransfer.keepLocalLinks(incoming,beta.original);
        assertFalse(row.has("source"));
        assertFalse(row.has("sourceHash"));
    }

    @Test public void undoRefusesToClobberARecreatedWord()throws Exception{
        seed();
        List<Vocabulary.Word> selected=store.all().subList(0,2);
        Map<String,String> before=new HashMap<>(values);
        assertTrue(store.deleteSelected(selected));
        assertEquals(1,values.size());
        assertTrue(store.restore(selected));
        assertEquals(before,values);
        assertTrue(store.deleteSelected(selected));
        store.save("Alpha","en","Replacement","New book");
        assertFalse(store.restore(selected));
        assertEquals(2,values.size());
        assertTrue(values.get("en|alpha").contains("Replacement"));
        assertFalse(store.deleteSelected(selected));
    }
}
