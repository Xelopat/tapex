package ru.readex.reader;

import android.app.SearchManager;
import android.content.*;
import android.content.pm.*;
import android.graphics.drawable.Drawable;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.function.Consumer;

/** Device-local bindings. Never deserialize or launch arbitrary components from a book or a backup. */
final class TextActions {
    static final String DICTIONARY="dictionary",NOTE="note";
    static final String BOOKMARK="bookmark", COPY="copy", TRANSLATE="translate", SHARE="share", WEB="web", CARD="quote-card";
    private static final String PREFS="selection-toolbar", SLOTS="slots", HIDDEN="hidden", TRANSLATOR="translator";
    private final SharedPreferences prefs;
    private final Set<String> hidden;
    private final ArrayList<Item> order=new ArrayList<>();
    private final ArrayList<Item> translators=new ArrayList<>(),searchApps=new ArrayList<>();
    private static final String SEARCH_APP="web-search-app";
    private final Surface host;
    private final LinkedHashMap<String,Item> items=new LinkedHashMap<>();
    final ArrayList<Item> pinned=new ArrayList<>();
    final Item more;
    enum Place {
        PANEL(R.string.text_selection_toolbar), MORE(R.string.text_selection_more), HIDDEN(R.string.text_selection_hidden);
        final int label;
        Place(int label){this.label=label;}
    }
    static final class Item {
        final String id,label;
        final int drawable;
        final ResolveInfo app;
        Item(String id,String label,int drawable,ResolveInfo app){
            this.id=id;this.label=label;this.drawable=drawable;this.app=app;
        }
        Drawable icon(Context c,int tint){
            if(app!=null)return app.loadIcon(c.getPackageManager());
            Drawable d=c.getDrawable(drawable).mutate();
            d.setTint(tint);
            return d;
        }
    }

    private Item builtin(String id,int label,int drawable){
        Item item=new Item(id,host.getString(label),drawable,null);
        items.put(id,item);
        return item;
    }
    private static Intent processText(){
        return new Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain");
    }
    TextActions(Surface host){
        this.host=host;
        prefs=host.getSharedPreferences(PREFS,0);
        hidden=new HashSet<>(prefs.getStringSet(HIDDEN,Collections.emptySet()));
        builtin(BOOKMARK,R.string.add_bookmark,R.drawable.selection_bookmark);
        builtin(COPY,R.string.text_selection_copy,R.drawable.selection_copy);
        builtin(TRANSLATE,R.string.text_selection_translate,R.drawable.selection_translate);
        builtin(NOTE,R.string.selection_add_note,R.drawable.selection_note);
        builtin(WEB,R.string.text_selection_web,R.drawable.selection_search);
        builtin(DICTIONARY,R.string.dictionary_add,R.drawable.selection_dictionary);
        builtin(CARD,R.string.quote_card,R.drawable.selection_card);
        builtin(SHARE,R.string.text_selection_share,R.drawable.library_share);
        more=new Item("more",host.getString(R.string.text_selection_more),R.drawable.library_more,null);
        PackageManager pm=host.getPackageManager();
        List<ResolveInfo> apps=pm.queryIntentActivities(processText(),PackageManager.MATCH_DEFAULT_ONLY);
        for(ResolveInfo info:apps){
            ActivityInfo a=info.activityInfo;
            // PackageManager already resolves enabled components, including per-user
            // overrides for activities disabled in the original manifest (e.g. Gemini).
            if(!a.exported||a.permission!=null&&host.checkSelfPermission(a.permission)!=PackageManager.PERMISSION_GRANTED)continue;
            String key=new ComponentName(a.packageName,a.name).flattenToString();
            String label=info.loadLabel(pm).toString().replaceAll("[\\r\\n]+"," ").trim();
            Item item=new Item(key,label,0,info);
            items.put(key,item);
            if(a.packageName.equals("com.samsung.android.app.interpreter")||a.packageName.contains("translat")||
                label.toLowerCase(Locale.ROOT).matches(".*(перевести|перевод|translate).*"))translators.add(item);
        }
        for(String id:prefs.getString(SLOTS,"copy|bookmark|translate").split("\\|")){
            Item item=items.get(id);
            if(item!=null&&!hidden.contains(id)&&!pinned.contains(item))pinned.add(item);
        }
        for(String id:prefs.getString("order","").split("\\|")){
            Item item=items.get(id);
            if(item!=null&&!order.contains(item))order.add(item);
        }
        for(Item item:items.values())if(!order.contains(item))order.add(item);
        if(pinned.isEmpty()&&!hasOverflow())hidden.remove(COPY);
        Set<String> seen=new HashSet<>();
        for(ResolveInfo info:pm.queryIntentActivities(new Intent(Intent.ACTION_WEB_SEARCH),PackageManager.MATCH_DEFAULT_ONLY)){
            ActivityInfo a=info.activityInfo;
            if(!a.exported||a.permission!=null&&host.checkSelfPermission(a.permission)!=PackageManager.PERMISSION_GRANTED||
                !seen.add(a.packageName))continue;
            searchApps.add(new Item(a.packageName,a.applicationInfo.loadLabel(pm).toString(),0,info));
        }
    }
    static void reset(Context c){c.getSharedPreferences(PREFS,0).edit().clear().apply();}
    List<Item> overflowItems(){
        ArrayList<Item> other=new ArrayList<>(order);
        other.removeAll(pinned);
        other.removeIf(item->hidden.contains(item.id));
        return other;
    }
    List<Item> hiddenItems(){
        ArrayList<Item> result=new ArrayList<>();
        for(Item item:order)if(hidden.contains(item.id))result.add(item);
        return result;
    }
    boolean hasOverflow(){return !overflowItems().isEmpty();}

    private void store(Runnable refresh){
        ArrayList<String> ids=new ArrayList<>();
        for(Item selected:pinned)ids.add(selected.id);
        ArrayList<String> sorted=new ArrayList<>();
        for(Item item:order)sorted.add(item.id);
        prefs.edit().putString(SLOTS,String.join("|",ids)).putString("order",String.join("|",sorted))
            .putStringSet(HIDDEN,new HashSet<>(hidden)).apply();
        refresh.run();
    }
    void move(Item item,Place place,int index,Runnable refresh){
        List<Item> other=overflowItems(),invisible=hiddenItems();
        if(place==Place.HIDDEN&&!hidden.contains(item.id)&&pinned.size()+other.size()==1){
            toast(R.string.text_selection_last);
            return;
        }
        pinned.remove(item);
        other.remove(item);
        invisible.remove(item);
        List<Item> destination=place==Place.PANEL?pinned:place==Place.MORE?other:invisible;
        destination.add(Math.min(index,destination.size()),item);
        if(place==Place.HIDDEN)hidden.add(item.id);else hidden.remove(item.id);
        order.clear();
        order.addAll(other);
        order.addAll(invisible);
        order.addAll(pinned);
        store(refresh);
    }
    void configure(Item item,Runnable refresh){
        boolean onBar=pinned.contains(item);
        String[] places={host.getString(onBar&&pinned.size()>1?R.string.text_selection_swap:R.string.text_selection_toolbar),
            host.getString(R.string.text_selection_more),host.getString(R.string.text_selection_hide)};
        int current=onBar?0:hidden.contains(item.id)?2:1;
        host.dialog().setTitle(item.label).setSingleChoiceItems(places,current,(dialog,index)->{
            dialog.dismiss();
            if(index==0&&onBar){
                if(pinned.size()==1)return;
                choose(R.string.text_selection_swap,pinned,null,old->{
                    Collections.swap(pinned,pinned.indexOf(item),pinned.indexOf(old));
                    store(refresh);
                });
                return;
            }
            if(index==current)return;
            move(item,Place.values()[index],Integer.MAX_VALUE,refresh);
        }).setNegativeButton(android.R.string.cancel,null).show();
    }

    private List<Item> handlers(String action){
        return WEB.equals(action)?searchApps:translators;
    }
    private String preference(List<Item> apps){
        return apps==searchApps?SEARCH_APP:TRANSLATOR;
    }
    static int handlerTitle(String action){
        return WEB.equals(action)?R.string.text_selection_web:R.string.text_selection_translator;
    }

    private Item preferred(List<Item> apps){
        String id=prefs.getString(preference(apps),"");
        for(Item item:apps)if(item.id.equals(id))return item;
        return null;
    }
    String handlerLabel(String action){
        List<Item> apps=handlers(action);
        Item item=preferred(apps);
        if(apps.size()<2&&item==null)return null;
        return item==null?host.getString(R.string.text_selection_ask):item.label;
    }
    void chooseHandler(String action,Runnable refresh){
        List<Item> apps=handlers(action);
        ArrayList<Item> choices=new ArrayList<>(apps);
        choices.add(0,new Item("",host.getString(R.string.text_selection_ask),
            items.get(action).drawable,null));
        Item selected=preferred(apps);
        choose(handlerTitle(action),choices,selected==null?choices.get(0):selected,item->{
            prefs.edit().putString(preference(apps),item.id).apply();
            refresh.run();
        });
    }
    private void choose(int title,List<Item> options,Item selected,Consumer<Item> run){
        ArrayAdapter<Item> adapter=new ArrayAdapter<Item>(host,0,options){
            @Override public View getView(int i,View recycled,ViewGroup parent){
                Item item=options.get(i);
                TextView name=new TextView(host);
                name.setText(item.label);
                name.setTypeface(host.appearance.typeface);
                name.setTextSize(16);
                name.setTextColor(host.appearance.ink);
                name.setGravity(Gravity.CENTER_VERTICAL);
                name.setMinHeight(host.dp(52));
                name.setPaddingRelative(host.dp(22),host.dp(8),host.dp(16),host.dp(8));
                name.setCompoundDrawablePadding(host.dp(14));
                Drawable icon=item.icon(host,host.appearance.accent);
                icon.setBounds(0,0,host.dp(24),host.dp(24));
                name.setCompoundDrawablesRelative(icon,null,null,null);
                if(item==selected)name.setBackgroundColor(host.appearance.pressed);
                return name;
            }
        };
        android.app.AlertDialog.Builder picker=host.dialog().setTitle(title);
        CheckBox remember=new CheckBox(host);
        if(options==translators||options==searchApps){
            remember.setText(R.string.text_selection_remember);
            remember.setTextColor(host.appearance.ink);
            LinearLayout footer=new LinearLayout(host);
            footer.setPadding(host.dp(18),0,host.dp(18),0);
            footer.addView(remember,new LinearLayout.LayoutParams(-1,host.dp(50)));
            picker.setView(footer);
        }
        picker.setAdapter(adapter,(d,i)->{
            Item choice=options.get(i);
            if(remember.isChecked())prefs.edit().putString(preference(options),choice.id).apply();
            run.accept(choice);
        })
            .setNegativeButton(android.R.string.cancel,null).show();
    }
    static void share(Surface host,String text){
        if(text.length()>100000){Toast.makeText(host,R.string.text_selection_long,Toast.LENGTH_SHORT).show();return;}
        Intent send=new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,text);
        try{host.startActivity(Intent.createChooser(send,null));}
        catch(ActivityNotFoundException|SecurityException e){Toast.makeText(host,R.string.text_selection_unavailable,Toast.LENGTH_SHORT).show();}
    }
    private void withTranslator(Consumer<Item> action){
        Item preferred=preferred(translators);
        if(preferred!=null)action.accept(preferred);
        else if(translators.isEmpty())toast(R.string.text_selection_no_translation);
        else if(translators.size()==1)action.accept(translators.get(0));
        else choose(R.string.text_selection_translate,translators,null,action);
    }

    private static Intent processText(Item item,String text,boolean readOnly){
        ActivityInfo a=item.app.activityInfo;
        return processText().setClassName(a.packageName,a.name)
            .putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY,readOnly).putExtra(Intent.EXTRA_PROCESS_TEXT,text);
    }

    void translateWord(String word,Consumer<String> result){
        withTranslator(item->host.translateWord(processText(item,word,false),result));
    }

    void searchWord(String word){send(items.get(WEB),word,()->{});}

    void send(Item item,String text,Runnable done){
        if(text==null||text.isEmpty())return;
        if(text.length()>100000){toast(R.string.text_selection_long);return;}
        if(TRANSLATE.equals(item.id)){
            withTranslator(t->send(t,text,done));
            return;
        }
        try{
            if(COPY.equals(item.id)){
                host.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("",text));
                if(android.os.Build.VERSION.SDK_INT<33)toast(R.string.text_selection_copied);
            }else if(WEB.equals(item.id)){
                Item app=preferred(searchApps);
                if(app==null&&searchApps.size()>1){
                    choose(R.string.text_selection_web,searchApps,null,choice->send(choice,text,done));
                    return;
                }
                if(app==null&&!searchApps.isEmpty())app=searchApps.get(0);
                if(app!=null){send(app,text,done);return;}
                host.startActivity(new Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY,text));
            }else if(searchApps.contains(item)){
                ActivityInfo a=item.app.activityInfo;
                host.startActivity(new Intent(Intent.ACTION_WEB_SEARCH).setClassName(a.packageName,a.name)
                    .putExtra(SearchManager.QUERY,text));
            }else if(SHARE.equals(item.id)){
                share(host,text);
            }else if(item.app!=null){
                host.startActivity(processText(item,text,true));
            }else return;
            done.run();
        }catch(ActivityNotFoundException|SecurityException e){toast(R.string.text_selection_unavailable);}
    }
    private void toast(int id){Toast.makeText(host,id,Toast.LENGTH_SHORT).show();}
}
