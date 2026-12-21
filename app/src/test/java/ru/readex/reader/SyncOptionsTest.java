package ru.readex.reader;

import android.content.SharedPreferences;
import org.junit.Test;
import java.lang.reflect.Proxy;
import java.util.*;

import static org.junit.Assert.*;

public class SyncOptionsTest {
    private final Map<String,Object> values=new HashMap<>();
    private final SharedPreferences p=(SharedPreferences) Proxy.newProxyInstance(
        getClass().getClassLoader(),new Class[]{SharedPreferences.class},(prefs,m,a)->{
            switch(m.getName()){
                case "contains":return values.containsKey(a[0]);
                case "getString":
                case "getStringSet":
                case "getBoolean":return values.getOrDefault(a[0],a[1]);
                case "edit":
                    Map<String,Object> changes=new HashMap<>();
                    boolean[] clear={false};
                    return Proxy.newProxyInstance(getClass().getClassLoader(),new Class[]{SharedPreferences.Editor.class},(editor,method,args)->{
                        switch(method.getName()){
                            case "clear":clear[0]=true;return editor;
                            case "putBoolean":
                            case "putStringSet":changes.put((String)args[0],args[1]);return editor;
                            case "apply":
                                if(clear[0])values.clear();
                                values.putAll(changes);
                                return null;
                            default:throw new AssertionError(method);
                        }
                    });
                default:throw new AssertionError(m);
            }
        });

    @Test public void initialSelectionIsCompleteButCannotSendBeforeAuthorization(){
        SyncOptions.prepare(p);
        for(String key:new String[]{"book-list","catalog","stats","words","shelves","files-wifi-only"})
            assertEquals(key,true,values.get(key));
        assertFalse(p.getBoolean("selected-only",false));
        assertTrue(p.getBoolean("auto",true));
        assertFalse(CloudSyncJob.enabled(p));
        values.put("type","google");
        assertTrue(CloudSyncJob.enabled(p));
    }

    @Test public void cancelledLoginAndPreviousAccountsNeverWidenScope(){
        for(String key:new String[]{"type","last-scope","book-list","catalog","stats","words","shelves","selected-only"}){
            values.clear();
            values.put(key,key.equals("type")?"google":false);
            Map<String,Object> before=new HashMap<>(values);
            SyncOptions.prepare(p);
            assertEquals(key,before,values);
        }
    }

    @Test public void disconnectKeepsManualRestrictionsWithoutConnecting(){
        SyncOptions.prepare(p);
        values.put("type","google");
        values.put("words",false);
        values.put("auto",false);
        values.put("selected-only",true);
        values.put("selected-books",Collections.singleton("chosen"));
        SharedPreferences.Editor reset=p.edit().clear();
        SyncOptions.retain(p,reset);
        reset.apply();
        SyncOptions.prepare(p);
        assertFalse(p.contains("type"));
        assertFalse(CloudSyncJob.enabled(p));
        assertEquals(false,values.get("words"));
        assertEquals(false,values.get("auto"));
        assertEquals(true,values.get("selected-only"));
        assertEquals(Collections.singleton("chosen"),values.get("selected-books"));
    }
}
