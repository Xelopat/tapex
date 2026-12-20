package ru.readex.reader;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.*;
import java.util.*;

final class LibraryShelves {
    private final SharedPreferences preferences;
    final Set<String> archive=new LinkedHashSet<>();
    final Map<String,Set<String>> groups=new LinkedHashMap<>();

    static final String FAVORITES="favorites", QUEUE="queue";
    // Special shelves store membership and rank together. Regular groups keep membership separately.
    private final Map<String,Map<String,Integer>> orders=new HashMap<>();

    LibraryShelves(Context context){
        preferences=context.getSharedPreferences("library-shelves",Context.MODE_PRIVATE);
        try{
            loadSet(new JSONArray(preferences.getString("archive","[]")),archive);
            JSONObject stored=new JSONObject(preferences.getString("groups","{}"));
            for(Iterator<String> keys=stored.keys();keys.hasNext();){
                String key=keys.next();
                Set<String> members=new LinkedHashSet<>();
                loadSet(stored.getJSONArray(key),members);
                groups.put(key,members);
            }
            JSONObject ranks=new JSONObject(preferences.getString("orders","{}"));
            for(Iterator<String> keys=ranks.keys();keys.hasNext();){
                String shelf=keys.next();
                JSONObject values=ranks.getJSONObject(shelf);
                Map<String,Integer> order=new HashMap<>();
                for(Iterator<String> ids=values.keys();ids.hasNext();){
                    String id=ids.next();
                    order.put(id,values.getInt(id));
                }
                orders.put(shelf,order);
            }
        }catch(JSONException ignored){}
    }
    private static void loadSet(JSONArray data,Set<String> set) throws JSONException{
        for(int i=0;i<data.length();i++)set.add(data.getString(i));
    }
    String groupFor(String name){
        for(String key:groups.keySet())
            if(CatalogRules.normalize(key).equals(CatalogRules.normalize(name)))return key;
        return name;
    }
    void addTo(String group,Collection<String> keys){
        groups.computeIfAbsent(groupFor(group),key->new LinkedHashSet<>()).addAll(keys);
        save();
    }
    static boolean special(String key){return FAVORITES.equals(key)||QUEUE.equals(key);}
    Map<String,Integer> order(String key){return orders.getOrDefault(key,Collections.emptyMap());}
    void syncMember(String key,String id,boolean present,int rank){
        if(key.startsWith("group:")){
            String name=groupFor(key.substring(6));
            if(present)groups.computeIfAbsent(name,k->new LinkedHashSet<>()).add(id);
            else if(groups.containsKey(name)){
                Set<String> members=groups.get(name);
                members.remove(id);
                if(members.isEmpty())groups.remove(name);
            }
            key="group:"+name;
        }else if(!special(key))throw new IllegalArgumentException();
        if(present&&rank>=0)orders.computeIfAbsent(key,k->new HashMap<>()).put(id,rank);
        else if(orders.containsKey(key))orders.get(key).remove(id);
    }
    void toggle(String key,Collection<String> ids,boolean remove){
        Map<String,Integer> ranks=orders.computeIfAbsent(key,k->new HashMap<>());
        if(remove)ranks.keySet().removeAll(ids);
        else{
            int next=ranks.isEmpty()?0:Collections.max(ranks.values())+1;
            for(String id:ids)if(!ranks.containsKey(id))ranks.put(id,next++);
        }
        save();
    }
    void reorder(String key,List<String> visible){
        Map<String,Integer> ranks=orders.computeIfAbsent(key,k->new HashMap<>());
        // Reuse visible slots so that archiving a book does not destroy its position.
        Set<String> changed=new HashSet<>(visible);
        List<String> all=new ArrayList<>(ranks.keySet());
        all.sort(Comparator.comparingInt(ranks::get));
        Iterator<String> replacements=visible.iterator();
        int i=0;
        for(String id:all)ranks.put(changed.contains(id)?replacements.next():id,i++);
        while(replacements.hasNext())ranks.put(replacements.next(),i++);
        save();
    }
    void automatic(String key){
        if(!special(key))orders.remove(key);
        save();
    }
    JSONObject exportRanks(String id) throws JSONException{
        JSONObject result=new JSONObject();
        for(String key:orders.keySet()){
            Integer rank=orders.get(key).get(id);
            if(rank!=null)result.put(key,rank);
        }
        return result;
    }
    void importRanks(String id,JSONObject values){
        if(values==null)return;
        for(Iterator<String> keys=values.keys();keys.hasNext();){
            String key=keys.next();
            int rank=values.optInt(key,-1);
            if(rank<0||rank>10000000)continue;
            if(key.startsWith("group:")){
                String group=groupFor(key.substring(6));
                if(!groups.getOrDefault(group,Collections.emptySet()).contains(id))continue;
                key="group:"+group;
            }else if(!special(key)&&!key.startsWith("series:"))continue;
            orders.computeIfAbsent(key,k->new HashMap<>()).putIfAbsent(id,rank);
        }
    }
    void consolidate(Collection<String> previous,String replacement){
        for(String id:previous){
            if(id.equals(replacement))continue;
            for(Set<String> group:groups.values())if(group.remove(id))group.add(replacement);
            for(Map<String,Integer> ranks:orders.values()){
                Integer rank=ranks.remove(id);
                if(rank!=null)ranks.merge(replacement,rank,Math::min);
            }
            archive.add(id);
        }
        archive.remove(replacement);
        save();
    }
    void relink(String previous,String replacement){
        if(previous.equals(replacement))return;
        if(archive.remove(previous))archive.add(replacement);
        for(Set<String> group:groups.values())if(group.remove(previous))group.add(replacement);
        for(Map<String,Integer> ranks:orders.values()){
            Integer rank=ranks.remove(previous);
            if(rank!=null)ranks.putIfAbsent(replacement,rank);
        }
        save();
    }
    void forget(Collection<String> keys){
        for(Map<String,Integer> order:orders.values())order.keySet().removeAll(keys);
        archive.removeAll(keys);
        for(Set<String> group:groups.values())group.removeAll(keys);
        groups.values().removeIf(Set::isEmpty);
        save();
    }
    void save(){
        JSONObject stored=new JSONObject();
        try{
            for(Map.Entry<String,Set<String>> entry:groups.entrySet())
                stored.put(entry.getKey(),new JSONArray(entry.getValue()));
        }catch(JSONException impossible){
            throw new IllegalStateException(impossible);
        }
        orders.forEach((key,ranks)->{
            if(key.startsWith("group:"))ranks.keySet().retainAll(groups.getOrDefault(key.substring(6),Collections.emptySet()));
        });
        orders.values().removeIf(Map::isEmpty);
        preferences.edit().putString("orders",new JSONObject(orders).toString())
            .putString("archive",new JSONArray(archive).toString())
            .putString("groups",stored.toString()).apply();
    }
}
