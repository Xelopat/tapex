package ru.readex.reader;

import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.*;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.text.Normalizer;
import java.util.*;

/** Personal vocabulary. No dictionary provider or network access is required. */
final class Vocabulary {
    private static final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final SharedPreferences prefs;

    Vocabulary(SharedPreferences prefs){this.prefs=prefs;}
    static SharedPreferences storage(android.content.Context context){return context.getSharedPreferences("vocabulary",0);}
    private static final String LANG_PREFS="dictionary-translation";
    private static String deviceLanguage(int index){
        android.os.LocaleList locales=android.content.res.Resources.getSystem().getConfiguration().getLocales();
        if(index>=locales.size())return "";
        return locales.get(index).getLanguage();
    }
    private static String preferredLanguage(Surface host){
        String lang=host.getSharedPreferences(LANG_PREFS,0).getString("language","");
        return lang.isEmpty()?deviceLanguage(0):lang;
    }
    private static String secondLanguage(){
        for(int i=0;;i++){
            String lang=deviceLanguage(i);
            if(lang.isEmpty())return "ru";
            if(!lang.equals("en"))return lang;
        }
    }
    static void chooseLanguage(Surface host){
        SharedPreferences prefs=host.getSharedPreferences(LANG_PREFS,0);
        String[] codes={"","ru","en","de","es","fr","it","pt","uk","pl","tr","zh","ja","ko","ar"};
        String[] labels=new String[codes.length];
        int current=0;
        for(int i=0;i<codes.length;i++){
            String lang=codes[i];
            if(prefs.getString("language","").equals(lang))current=i;
            labels[i]=i==0?host.getString(R.string.dictionary_auto)+" ("+deviceLanguage(0).toUpperCase(Locale.ROOT)+")":
                Locale.forLanguageTag(lang).getDisplayLanguage(host.getResources().getConfiguration().getLocales().get(0));
        }
        host.dialog().setTitle(R.string.dictionary_language).setSingleChoiceItems(labels,current,(d,i)->{
            prefs.edit().putString("language",codes[i]).apply();
            d.dismiss();
        }).setNegativeButton(R.string.cancel,null).show();
    }
    private Vocabulary(Surface host){this(storage(host));}

    static final class Word {
        final String key,text,meaning,definition,normalizedText,labels;
        final long time;
        final JSONArray examples;
        final JSONObject data;

        final String original;
        final boolean draft;
        private String searchIndex;
        private CharSequence preview;
        Word(String key,JSONObject data) throws JSONException{this(key,data,null,false);}
        Word(String key,JSONObject data,String original,boolean draft) throws JSONException{
            this.draft=draft;
            this.original=original;
            this.key=key;
            this.data=data;
            text=data.getString("word");
            normalizedText=CatalogRules.normalize(text);
            definition=data.optString("definition");
            String note=data.optString("meaning");
            // Older cards stored the editable note and the read-only definition separately.
            meaning=data.optBoolean("unified")?note:withResult(note,definition);
            time=data.getLong("time");
            examples=data.getJSONArray("examples");
            Map<String,String> tags=tags(data);
            labels=tags.isEmpty()?"":"#"+String.join("  #",tags.values());
        }
        String displayTitle(){
            String lemma=data.optString("lemma");
            return !lemma.isEmpty()&&!definition.isEmpty()&&!data.optBoolean("suggested")&&meaning.contains(definition)?lemma:text;
        }
        String book(int i){return examples.optJSONObject(i).optString("book");}
        String example(int i){return examples.optJSONObject(i).optString("example");}
        CharSequence preview(){
            if(preview==null){
                int last=examples.length()-1;
                String body=meaning.trim();
                String context=last<0?"":example(last).trim();
                if(!body.isEmpty()&&!body.equalsIgnoreCase(text))preview=shortText(body,0);
                else preview=context.isEmpty()||context.equalsIgnoreCase(text)?"":marked(excerpt(context,text),text);
            }
            return preview;
        }
        String search(){
            if(searchIndex!=null)return searchIndex;
            StringBuilder result=new StringBuilder(text).append(' ').append(displayTitle()).append(' ').append(meaning).append(' ').append(labels);
            for(int i=0;i<examples.length();i++)result.append(' ').append(book(i)).append(' ').append(example(i));
            return searchIndex=CatalogRules.normalize(result.toString());
        }
    }

    static String key(String word,String language){
        return Locale.forLanguageTag(language).getLanguage()+"|"+word.toLowerCase(Locale.ROOT);
    }

    static String clean(String text){
        return Normalizer.normalize(text,Normalizer.Form.NFC).trim().replaceAll("\\s+"," ");
    }

    static boolean valid(String text){
        return text.length()<=100&&text.codePoints().anyMatch(Character::isLetterOrDigit);
    }

    // A lookup is a private draft until Save, including a new example for an existing word.
    Word draft(String text,String language,String example,String book) throws JSONException{
        String word=clean(text);
        if(!valid(word))return null;
        String key=key(word,language);
        String saved=prefs.getString(key,null);
        JSONObject data=saved==null?new JSONObject().put("word",word).put("id",UUID.randomUUID().toString())
            .put("examples",new JSONArray()):new JSONObject(saved);
        JSONArray examples=data.getJSONArray("examples");
        for(int i=0;i<examples.length();i++){
            JSONObject old=examples.getJSONObject(i);
            if(old.optString("book").equals(book)&&old.optString("example").equals(example)){
                examples.remove(i);
                break;
            }
        }
        examples.put(new JSONObject().put("book",book).put("example",example));
        data.put("time",System.currentTimeMillis());
        return new Word(key,data,saved,true);
    }

    int save(String text,String language,String example,String book) throws JSONException{
        Word word=draft(text,language,example,book);
        if(word==null)return R.string.dictionary_short;
        if(word.original!=null&&new JSONObject(word.original).getJSONArray("examples").length()==word.examples.length())
            return R.string.dictionary_exists;
        prefs.edit().putString(word.key,word.data.toString()).apply();
        return word.original==null?R.string.dictionary_saved:R.string.dictionary_example;
    }

    static void add(Surface host,JSONObject passage,Runnable done){
        try{
            Vocabulary store=new Vocabulary(host);
            Word word=store.draft(passage.getString("text"),passage.optString("language"),
                passage.optString("example"),passage.optString("book"));
            if(word==null){Toast.makeText(host,R.string.dictionary_short,Toast.LENGTH_SHORT).show();return;}
            done.run();
            String hash=passage.optString("sourceHash");
            if(hash.matches("[a-f0-9]{64}")){
                JSONObject last=word.examples.getJSONObject(word.examples.length()-1);
                last.put("sourceHash",hash);
                if(passage.has("source"))last.put("source",passage.getJSONObject("source"));
            }
            store.card(host,word,null,null);
        }catch(JSONException invalid){Toast.makeText(host,R.string.save_file_failed,Toast.LENGTH_SHORT).show();}
    }

    List<Word> all(){
        List<Word> result=new ArrayList<>();
        for(Map.Entry<String,?> entry:prefs.getAll().entrySet()){
            try{result.add(new Word(entry.getKey(),new JSONObject(entry.getValue().toString()),entry.getValue().toString(),false));}
            catch(JSONException ignored){}
        }
        result.sort(Comparator.comparingLong((Word word)->word.time).reversed());
        return result;
    }

    static String withResult(String text,String result){
        result=result.trim();
        if(result.isEmpty()||("\n"+text.trim()+"\n").contains("\n"+result+"\n"))return text;
        return text.trim().isEmpty()?result:text+"\n"+result;
    }

    int saveCard(Word word,String title,String meaning,WordDefinitions result) throws JSONException{
        return saveCard(word,title,meaning,result,word.data.optString("translationLemma"));
    }

    private int saveCard(Word word,String title,String meaning,WordDefinitions result,String translationLemma) throws JSONException{
        title=clean(title);
        if(!valid(title))return R.string.dictionary_short;
        String newKey=key(title,word.key.substring(0,word.key.indexOf('|')));
        String saved=prefs.getString(word.key,null);
        if(word.draft ? !Objects.equals(word.original,saved) : saved==null)return R.string.save_file_failed;
        JSONObject data=new JSONObject(word.draft?word.data.toString():saved);
        if(!word.data.optString("id").equals(data.optString("id")))return R.string.save_file_failed;
        if(!newKey.equals(word.key)&&prefs.contains(newKey))return R.string.dictionary_conflict;
        data.put("word",title).put("meaning",meaning.trim()).put("unified",true);
        if(result!=null)data.put("definition",result.definition).put("lemma",result.title).put("suggested",result.suggested);
        else if(!newKey.equals(word.key)){
            data.remove("definition");
            data.remove("lemma");
            data.remove("suggested");
        }
        if(translationLemma.isEmpty())data.remove("translationLemma");
        else data.put("translationLemma",translationLemma);
        SharedPreferences.Editor edit=prefs.edit();
        if(!newKey.equals(word.key))edit.remove(word.key);
        edit.putString(newKey,data.toString()).apply();
        return 0;
    }

    void delete(Word word){prefs.edit().remove(word.key).apply();}

    boolean deleteSelected(List<Word> words){
        SharedPreferences.Editor editor=prefs.edit();
        for(Word word:words){
            if(!Objects.equals(word.original,prefs.getString(word.key,null)))return false;
            editor.remove(word.key);
        }
        editor.apply();
        return true;
    }

    static Map<String,String> tags(JSONObject data){
        Map<String,String> tags=new LinkedHashMap<>();
        JSONArray labels=data.optJSONArray("tags");
        if(labels!=null)for(int i=0;i<labels.length();i++){
            String label=clean(labels.optString(i));
            if(!label.isEmpty())tags.putIfAbsent(CatalogRules.normalize(label),label);
        }
        return tags;
    }

    boolean setTags(List<Word> words,String text,boolean replace){
        SharedPreferences.Editor edit=prefs.edit();
        try{
            for(Word word:words){
                if(!Objects.equals(word.original,prefs.getString(word.key,null)))return false;
                Map<String,String> labels=replace?new LinkedHashMap<>():tags(word.data);
                for(String label:text.split("[,;#\n]+")){
                    label=clean(label);
                    if(!label.isEmpty())labels.putIfAbsent(CatalogRules.normalize(label),label);
                }
                JSONObject updated=new JSONObject(word.original);
                if(labels.isEmpty())updated.remove("tags");
                else updated.put("tags",new JSONArray(labels.values()));
                edit.putString(word.key,updated.toString());
            }
        }catch(JSONException invalid){return false;}
        edit.apply();
        return true;
    }

    boolean restore(List<Word> words){
        SharedPreferences.Editor editor=prefs.edit();
        for(Word word:words){
            if(word.original==null||prefs.contains(word.key))return false;
            editor.putString(word.key,word.original);
        }
        editor.apply();
        return true;
    }

    private void remove(Surface host,List<Word> words,LibraryNotes.Undo undo){
        if(!deleteSelected(words)){LibraryNotes.failed(host);return;}
        CloudSyncJob.enqueue(host);
        undo.offer(words.size(),()->{
            if(restore(words))CloudSyncJob.enqueue(host);
            else LibraryNotes.failed(host);
        });
    }

    static void sort(List<Word> words,int order,Locale locale){
        if(order==0){words.sort(Comparator.comparingLong((Word w)->w.time).reversed());return;}
        java.text.Collator collator=java.text.Collator.getInstance(locale);
        collator.setStrength(java.text.Collator.SECONDARY);
        Comparator<Word> byWord=Comparator.comparing(w->w.text,collator);
        if(order==2){
            Comparator<Word> byBook=Comparator.comparing(w->{
                int last=w.examples.length()-1;
                return last<0||w.book(last).isEmpty()?null:w.book(last);
            },Comparator.nullsLast(collator));
            words.sort(byBook.thenComparing(byWord));
        }else words.sort(byWord);
    }

    static String exportText(List<Word> words,String title,boolean markdown){
        StringBuilder text=new StringBuilder(markdown?"# ":"").append(title).append("\n\n");
        for(Word word:words){
            text.append(markdown?"## "+LibraryNotes.escape(word.text):word.text).append("\n\n");
            for(String line:new String[]{word.meaning,word.labels})
                if(!line.isEmpty())text.append(markdown?LibraryNotes.escape(line):line).append("\n\n");
            for(int i=word.examples.length()-1;i>=0;i--){
                String example=word.example(i),book=word.book(i);
                if(!example.isEmpty())text.append(markdown?"> "+LibraryNotes.escape(example).replace("\n","\n> "):example).append('\n');
                if(!book.isEmpty())text.append(markdown?LibraryNotes.escape(book):book).append('\n');
                text.append('\n');
            }
        }
        return text.toString();
    }

    private static LinearLayout column(Surface host){
        LinearLayout form=new LinearLayout(host);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setFocusableInTouchMode(true);
        form.setPadding(host.dp(18),0,host.dp(18),0);
        return form;
    }

    private static TextView label(Surface host,String text,boolean important){
        TextView view=new TextView(host);
        host.themedText(view,important?Surface.INK:Surface.MUTED,important?Typeface.BOLD:Typeface.NORMAL);
        view.setTextSize(important?17:14);
        view.setText(text);
        return view;
    }

    // Bound the text shaped for a two-line list cell. Full examples stay in the card.
    private static String shortText(String text,int start){
        int end=Math.min(text.length(),start+160);
        if(end<text.length()&&Character.isLowSurrogate(text.charAt(end)))end--;
        return (start==0?"":"… ")+text.substring(start,end)+(end==text.length()?"":"…");
    }
    private static String excerpt(String context,String word){
        int at=0;
        while(at+word.length()<=context.length()&&!context.regionMatches(true,at,word,0,word.length()))at++;
        int start=at+word.length()<=context.length()?Math.max(0,at-28):0;
        if(start>0){
            while(start<at&&!Character.isWhitespace(context.charAt(start-1)))start++;
            while(start<at&&Character.isWhitespace(context.charAt(start)))start++;
        }
        return shortText(context,start);
    }
    private static CharSequence marked(String text,String word){
        SpannableString result=new SpannableString(text);
        if(word.isEmpty())return result;
        for(int i=0;i<=text.length()-word.length();i++){
            int end=i+word.length();
            if(!text.regionMatches(true,i,word,0,word.length())||
                i>0&&Character.isLetterOrDigit(text.codePointBefore(i))||
                end<text.length()&&Character.isLetterOrDigit(text.codePointAt(end)))continue;
            result.setSpan(new android.text.style.StyleSpan(Typeface.BOLD),i,end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            i=end-1;
        }
        return result;
    }

    private static GradientDrawable background(Surface host,int color,int radius){
        GradientDrawable bg=new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(host.dp(radius));
        return bg;
    }

    static TextView action(Surface host,int text){
        TextView view=label(host,host.getString(text),false);
        host.themedText(view,Surface.GREEN,Typeface.BOLD);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setMinHeight(host.dp(48));
        return view;
    }

    static View searchBar(Surface host,LinearLayout form,EditText search,int hint){
        host.themedText(search,Surface.INK,Typeface.NORMAL);
        String fullHint=host.getString(hint);
        search.setHint(fullHint);
        search.addOnLayoutChangeListener((v,left,top,right,bottom,prevLeft,prevTop,prevRight,prevBottom)->{
            int available=right-left-search.getCompoundPaddingLeft()-search.getCompoundPaddingRight();
            String label=search.getPaint().measureText(fullHint)>available?host.getString(R.string.search_short):fullHint;
            if(!label.contentEquals(search.getHint()))search.setHint(label);
        });
        search.setSingleLine();
        search.setTextSize(16);
        search.setBackground(null);
        search.setPadding(host.dp(12),0,0,0);
        android.graphics.drawable.Drawable lens=host.getDrawable(R.drawable.selection_search).mutate();
        lens.setTint(host.appearance.muted);
        search.setCompoundDrawablesRelativeWithIntrinsicBounds(lens,null,null,null);
        search.setCompoundDrawablePadding(host.dp(9));
        search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        search.setOnEditorActionListener((field,action,event)->{
            if(action!=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH)return false;
            host.getSystemService(android.view.inputmethod.InputMethodManager.class)
                .hideSoftInputFromWindow(field.getWindowToken(),0);
            field.clearFocus();
            return true;
        });
        LinearLayout tools=new LinearLayout(host);
        tools.setGravity(Gravity.CENTER_VERTICAL);
        tools.setBackground(background(host,host.appearance.control,12));
        tools.addView(search,new LinearLayout.LayoutParams(0,host.dp(48),1));
        ImageButton clear=new ImageButton(host,null,android.R.attr.borderlessButtonStyle);
        clear.setImageResource(R.drawable.library_close);
        clear.setColorFilter(host.appearance.muted);
        clear.setContentDescription(host.getString(R.string.clear_search));
        clear.setOnClickListener(v->search.setText(""));
        tools.addView(clear,new LinearLayout.LayoutParams(host.dp(48),host.dp(48)));
        LinearLayout.LayoutParams searchParams=new LinearLayout.LayoutParams(-1,-2);
        searchParams.setMargins(host.dp(18),host.dp(6),host.dp(18),host.dp(4));
        form.addView(tools,searchParams);
        clear.setVisibility(View.GONE);
        search.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence value,int start,int count,int after){}
            public void onTextChanged(CharSequence value,int start,int before,int count){
                clear.setVisibility(value.length()==0?View.GONE:View.VISIBLE);
            }
            public void afterTextChanged(Editable value){}
        });
        return tools;
    }

    static final class Panel {
        final View view;
        final Runnable chooseSort;
        Panel(View view,Runnable chooseSort){this.view=view;this.chooseSort=chooseSort;}
    }

    static Panel list(LibraryActivity host,AlertDialog collection,SwipeList.SelectionBar bar,LibraryNotes.Undo undo){
        SharedPreferences options=host.getSharedPreferences("collection-view",0);
        Vocabulary store=new Vocabulary(host);
        LinearLayout form=column(host);
        form.setPadding(0,0,0,0);
        EditText search=new EditText(host);
        View tools=searchBar(host,form,search,R.string.dictionary_search);
        TextView empty=label(host,"",false);
        empty.setGravity(Gravity.CENTER);
        empty.setLineSpacing(0,1.2f);
        empty.setPadding(host.dp(16),host.dp(24),host.dp(16),host.dp(16));
        FrameLayout results=new FrameLayout(host);
        form.addView(results,new LinearLayout.LayoutParams(-1,0,1));
        SwipeList<Word> list=new SwipeList<>(host,bar);
        results.addView(list,-1,-1);
        results.addView(empty,-1,-2);
        list.setDivider(new android.graphics.drawable.ColorDrawable(host.appearance.line));
        list.setDividerHeight(1);
        list.setEmptyView(empty);
        class Words extends BaseAdapter {
            List<Word> words;
            final List<Word> visible=new ArrayList<>();
            void reload(){
                words=store.all();
                int order=options.getInt("word-order",0);
                if(order!=0)sort(words,order,host.getResources().getConfiguration().getLocales().get(0));
                tools.setVisibility(words.isEmpty()?View.GONE:View.VISIBLE);
                filter();
            }
            void filter(){
                String query=CatalogRules.normalize(search.getText().toString().trim());
                visible.clear();
                for(Word word:words)if(query.isEmpty()||word.search().contains(query))visible.add(word);
                empty.setText(words.isEmpty()?R.string.dictionary_empty:R.string.dictionary_none);
                if(!query.isEmpty())visible.sort(Comparator.comparingInt(w->{
                    String term=w.normalizedText;
                    return term.equals(query)?0:term.startsWith(query)?1:term.contains(query)?2:3;
                }));
                notifyDataSetChanged();
            }
            public int getCount(){return visible.size();}
            public Word getItem(int i){return visible.get(i);}
            public long getItemId(int i){return i;}
            // Android 10 renamed the constant owner. The inlined value equals Layout.BREAK_STRATEGY_SIMPLE (API 23).
            @android.annotation.SuppressLint("InlinedApi")
            public View getView(int i,View recycled,ViewGroup parent){
                Word word=getItem(i);
                LinearLayout row=(LinearLayout)recycled;
                if(row==null){
                    row=new LinearLayout(host);
                    row.setOrientation(LinearLayout.VERTICAL);
                    row.setPadding(host.dp(21),host.dp(12),host.dp(21),host.dp(12));
                    TextView heading=label(host,"",true);
                    heading.setTextSize(18);
                    heading.setMaxLines(2);
                    heading.setEllipsize(TextUtils.TruncateAt.END);
                    heading.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE);
                    row.addView(heading);
                    TextView sub=label(host,"",false);
                    sub.setMaxLines(2);
                    sub.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE);
                    sub.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
                    sub.setEllipsize(TextUtils.TruncateAt.END);
                    sub.setPadding(0,host.dp(3),0,host.dp(3));
                    row.addView(sub);
                    TextView book=label(host,"",false);
                    host.themedText(book,Surface.GREEN,Typeface.NORMAL);
                    book.setTextSize(12);
                    book.setSingleLine();
                    book.setEllipsize(TextUtils.TruncateAt.END);
                    row.addView(book);
                }
                if(row.getTag()==word)return row;
                row.setTag(word);
                ((TextView)row.getChildAt(0)).setText(word.text);
                int last=word.examples.length()-1;
                TextView sub=(TextView)row.getChildAt(1),source=(TextView)row.getChildAt(2);
                sub.setText(word.preview());
                sub.setVisibility(sub.length()==0?View.GONE:View.VISIBLE);
                String book=last<0?"":word.book(last);
                source.setText(word.labels.isEmpty()?book:word.labels+(book.isEmpty()?"":"   "+book));
                source.setVisibility(source.length()==0?View.GONE:View.VISIBLE);
                return row;
            }
        }
        Words adapter=new Words();
        adapter.reload();
        list.setAdapter(adapter);
        list.extraActions(selected->LibraryNotes.askTags(host,text->{
            if(store.setTags(selected,text,false))CloudSyncJob.enqueue(host);
            else LibraryNotes.failed(host);
        }),selected->LibraryNotes.askFormat(host,markdown->host.chooseTextFile("tapex-dictionary",markdown,
            ()->exportText(selected,host.getString(R.string.dictionary),markdown))));
        list.actions(adapter::getItem,word->{
            AlertDialog card=store.card(host,word,collection,undo);
            collection.hide();
            card.setOnDismissListener(d->{
                if(!host.isFinishing()&&!host.isDestroyed()&&collection.getWindow().getDecorView().isAttachedToWindow())collection.show();
            });
        },selected->{
            String message=selected.size()==1?host.getString(R.string.delete_custom_item,selected.get(0).text):
                host.getString(R.string.delete_selected_entries,selected.size());
            host.dialog().setMessage(message)
                .setNegativeButton(R.string.cancel,null)
                .setPositiveButton(R.string.delete,(d,i)->{
                    store.remove(host,selected,undo);
                    list.finishSelection();
                }).show();
        });
        // A batch edit sends one preferences callback per key. Reload once.
        form.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
            boolean queued;
            final Runnable refresh=()->{queued=false;adapter.reload();};
            final SharedPreferences.OnSharedPreferenceChangeListener changes=(prefs,key)->{
                if(!queued){queued=true;form.post(refresh);}
            };
            public void onViewAttachedToWindow(View view){store.prefs.registerOnSharedPreferenceChangeListener(changes);}
            public void onViewDetachedFromWindow(View view){
                store.prefs.unregisterOnSharedPreferenceChangeListener(changes);
                form.removeCallbacks(refresh);
            }
        });
        search.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence value,int start,int count,int after){}
            public void onTextChanged(CharSequence value,int start,int before,int count){adapter.filter();}
            public void afterTextChanged(Editable value){}
        });
        form.requestFocus();
        return new Panel(form,()->{
            String[] labels={host.getString(R.string.word_sort_recent),host.getString(R.string.word_sort_word),
                host.getString(R.string.word_sort_book)};
            host.dialog().setTitle(R.string.sort).setSingleChoiceItems(labels,options.getInt("word-order",0),(d,i)->{
                options.edit().putInt("word-order",i).apply();
                adapter.reload();
                list.setSelection(0);
                d.dismiss();
            }).setNegativeButton(R.string.cancel,null).show();
        });
    }

    private static void example(Surface host,LinearLayout parent,Word word,int i,java.util.function.Consumer<JSONObject> open){
        LinearLayout block=new LinearLayout(host);
        block.setOrientation(LinearLayout.VERTICAL);
        block.setBackground(background(host,host.appearance.control,12));
        block.setPadding(host.dp(14),host.dp(12),host.dp(14),host.dp(12));
        if(!word.example(i).isEmpty()&&!word.example(i).trim().equalsIgnoreCase(word.text)){
            TextView excerpt=label(host,"",false);
            excerpt.setText(marked(word.example(i),word.text));
            host.themedText(excerpt,Surface.INK,Typeface.NORMAL);
            excerpt.setTextSize(16);
            excerpt.setLineSpacing(0,1.14f);
            excerpt.setMaxLines(3);
            excerpt.setEllipsize(TextUtils.TruncateAt.END);
            excerpt.setOnClickListener(v->{
                boolean expand=excerpt.getMaxLines()==3;
                excerpt.setMaxLines(expand?Integer.MAX_VALUE:3);
                excerpt.setEllipsize(expand?null:TextUtils.TruncateAt.END);
            });
            block.addView(excerpt);
        }
        JSONObject example=word.examples.optJSONObject(i);
        boolean link=open!=null&&example.has("source")&&example.has("sourceHash");
        if(link||!word.book(i).isEmpty()){
            TextView source=label(host,word.book(i).isEmpty()?host.getString(R.string.example_open):word.book(i),false);
            if(link){
                host.themedText(source,Surface.GREEN,Typeface.BOLD);
                source.setMinHeight(host.dp(44));
                source.setGravity(Gravity.CENTER_VERTICAL);
                source.setContentDescription(host.getString(R.string.example_open)+" "+word.book(i));
                android.graphics.drawable.Drawable icon=host.getDrawable(R.drawable.example_book).mutate();
                icon.setTint(host.appearance.accent);
                source.setCompoundDrawablePadding(host.dp(8));
                source.setCompoundDrawablesRelativeWithIntrinsicBounds(icon,null,null,null);
                source.setOnClickListener(v->open.accept(example));
            }
            source.setTextSize(13);
            if(block.getChildCount()>0)source.setPadding(0,host.dp(8),0,0);
            block.addView(source);
        }
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);
        params.bottomMargin=host.dp(6);
        if(block.getChildCount()>0)parent.addView(block,params);
    }

    private AlertDialog card(Surface host,Word word,AlertDialog collection,LibraryNotes.Undo undo){
        boolean quick=collection==null;
        LinearLayout form=column(host);
        ScrollView scroll=new ScrollView(host);
        scroll.addView(form);
        LinearLayout header=new LinearLayout(host);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0,host.dp(10),0,host.dp(8));
        EditText heading=new EditText(host);
        host.themedText(heading,Surface.INK,Typeface.BOLD);
        heading.setText(word.text);
        heading.setHint(R.string.dictionary_word);
        heading.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        heading.setHorizontallyScrolling(false);
        heading.setMaxLines(Integer.MAX_VALUE);
        heading.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT);
        heading.setMinHeight(host.dp(48));
        heading.setPadding(0,host.dp(6),0,host.dp(6));
        heading.setBackgroundTintList(new android.content.res.ColorStateList(
            new int[][]{{android.R.attr.state_focused},{}},new int[]{host.appearance.accent,host.appearance.line}));
        heading.setTextSize(22);
        header.addView(heading,new LinearLayout.LayoutParams(0,-2,1));
        form.addView(header);
        EditText note=new EditText(host);
        note.setHint(R.string.dictionary_note_hint);
        note.setText(word.meaning);
        note.setTextSize(16);
        note.setMinHeight(host.dp(48));
        note.setGravity(Gravity.TOP|Gravity.START);
        note.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        note.setLineSpacing(0,1.08f);
        note.setPadding(0,host.dp(6),0,host.dp(10));
        note.setBackgroundTintList(heading.getBackgroundTintList());
        host.themedText(note,Surface.INK,Typeface.NORMAL);
        form.addView(note);
        LinearLayout info=new LinearLayout(host);
        info.setOrientation(LinearLayout.VERTICAL);
        form.addView(info);
        DefinitionPanel panel=new DefinitionPanel(host,word,info,heading,note);
        panel.setup(header);
        form.addView(panel.offer);
        // Source information belongs to the definition, independent of the book passages.
        form.addView(panel.credits);
        AlertDialog.Builder builder=host.dialog().setView(scroll).setPositiveButton(R.string.save,null)
            .setNegativeButton(R.string.cancel,null);
        if(!quick)builder.setNeutralButton(R.string.text_selection_more,null);
        AlertDialog dialog=builder.create();
        java.util.function.BooleanSupplier dirty=()->!word.text.contentEquals(heading.getText())
            ||!word.meaning.contentEquals(note.getText());
        java.util.function.Consumer<JSONObject> open=quick?null:
            example->((LibraryActivity)host).openExample(example,dialog,collection,dirty);
        if(!word.labels.isEmpty()){
            TextView tags=label(host,word.labels,false);
            host.themedText(tags,Surface.GREEN,Typeface.NORMAL);
            form.addView(tags);
        }
        int last=word.examples.length()-1;
        if(last>=0){
            example(host,form,word,last,open);
            if(last>0){
                LinearLayout older=new LinearLayout(host);
                older.setOrientation(LinearLayout.VERTICAL);
                TextView toggle=action(host,R.string.dictionary_examples);
                toggle.setOnClickListener(v->{
                    if(older.getChildCount()==0)for(int i=last-1;i>=0;i--)example(host,older,word,i,open);
                    boolean expand=older.getVisibility()==View.GONE;
                    older.setVisibility(expand?View.VISIBLE:View.GONE);
                    toggle.setText(expand?R.string.dictionary_collapse:R.string.dictionary_examples);
                });
                older.setVisibility(View.GONE);
                form.addView(toggle);
                form.addView(older);
            }
        }
        form.requestFocus();
        host.showBottomDialog(dialog);
        host.protectEdits(dialog,dirty,true);
        Button save=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        Button cancel=dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        for(Button action:new Button[]{save,cancel}){
            action.setAllCaps(false);
            action.setPaddingRelative(host.dp(7),0,host.dp(7),0);
            action.setMinHeight(host.dp(48));
        }
        if(!quick){
            Button more=dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
            more.setContentDescription(host.getString(R.string.text_selection_more));
            more.setText("");
            more.setMinWidth(host.dp(48));
            android.graphics.drawable.Drawable icon=host.getDrawable(R.drawable.library_more).mutate();
            icon.setTint(host.appearance.ink);
            more.setCompoundDrawablesRelativeWithIntrinsicBounds(icon,null,null,null);
            more.setOnClickListener(v->{
                android.widget.PopupMenu menu=new android.widget.PopupMenu(host.menuContext(),v);
                menu.getMenu().add(R.string.note_tags).setOnMenuItemClickListener(item->{
                    LibraryNotes.editTags(host,word.labels,text->{
                        if(setTags(Collections.singletonList(word),text,true)){
                            CloudSyncJob.enqueue(host);
                            dialog.dismiss();
                        }else LibraryNotes.failed(host);
                    });
                    return true;
                });
                menu.getMenu().add(R.string.delete).setOnMenuItemClickListener(item->{
                    host.dialog().setMessage(host.getString(R.string.delete_custom_item,word.text))
                        .setNegativeButton(R.string.cancel,null)
                        .setPositiveButton(R.string.delete,(d,i)->{remove(host,Collections.singletonList(word),undo);dialog.dismiss();}).show();
                    return true;
                });
                menu.show();
            });
            TextWatcher controls=new TextWatcher(){
                public void beforeTextChanged(CharSequence value,int start,int count,int after){}
                public void onTextChanged(CharSequence value,int start,int before,int count){}
                public void afterTextChanged(Editable value){
                    boolean editing=dirty.getAsBoolean();
                    save.setText(editing?R.string.save:R.string.done);
                    more.setVisibility(editing?View.GONE:View.VISIBLE);
                    cancel.setVisibility(editing?View.VISIBLE:View.GONE);
                }
            };
            heading.addTextChangedListener(controls);
            note.addTextChangedListener(controls);
            controls.afterTextChanged(note.getText());
        }
        save.setOnClickListener(v->{
            if(!quick&&!dirty.getAsBoolean()){dialog.dismiss();return;}
            int error;
            try{error=saveCard(word,panel.title(),note.getText().toString(),panel.source,panel.translationLemma);}
            catch(JSONException invalid){error=R.string.save_file_failed;}
            if(error!=0){
                heading.setError(host.getString(error));
                heading.requestFocus();
                return;
            }
            dialog.dismiss();
            if(quick)Toast.makeText(host,R.string.dictionary_saved,Toast.LENGTH_SHORT).show();
        });
        return dialog;
    }

    private static final class DefinitionPanel {
        private static final Handler main=new Handler(Looper.getMainLooper());
        final Surface host;
        final Word word;
        final LinearLayout info;
        final EditText heading,note;
        WordDefinitions source;
        String translationLemma;
        final LinearLayout offer,credits;
        boolean loading;
        int revision;

        DefinitionPanel(Surface host,Word word,LinearLayout info,EditText heading,EditText note){
            this.host=host;
            this.word=word;
            this.info=info;
            this.heading=heading;
            this.note=note;
            offer=new LinearLayout(host);
            credits=new LinearLayout(host);
            credits.setOrientation(LinearLayout.VERTICAL);
            translationLemma=word.data.optString("translationLemma");
            if(!word.definition.isEmpty())
                source=new WordDefinitions(word.data.optString("lemma",word.text),word.definition,word.data.optBoolean("suggested"));
        }

        ImageButton icon(LinearLayout header,int drawable,int title,Runnable run){
            ImageButton button=new ImageButton(host);
            button.setImageResource(drawable);
            button.setColorFilter(host.appearance.accent);
            button.setContentDescription(host.getString(title));
            button.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(host.appearance.pressed),null,background(host,0xff000000,24)));
            button.setOnClickListener(v->run.run());
            header.addView(button,new LinearLayout.LayoutParams(host.dp(48),host.dp(48)));
            return button;
        }

        String title(){return clean(heading.getText().toString());}

        boolean validTitle(){
            if(valid(title()))return true;
            heading.setError(host.getString(R.string.dictionary_short));
            heading.requestFocus();
            return false;
        }

        void setup(LinearLayout header){
            ImageButton search=icon(header,R.drawable.selection_search,R.string.definition_find,()->{
                if(loading||!validTitle())return;
                String term=WordDefinitions.term(title());
                if(term.isEmpty())new TextActions(host).searchWord(title());
                else if(source==null)find(term);
                else insert(source.definition);
            });
            ImageButton translate=icon(header,R.drawable.selection_translate,R.string.text_selection_translate,()->translate(false));
            translate.setOnLongClickListener(v->{translate(true);return true;});
            Runnable refresh=()->{
                int action=WordDefinitions.term(title()).isEmpty()?R.string.text_selection_web:R.string.definition_find;
                search.setContentDescription(host.getString(action));
                search.setTooltipText(host.getString(action));
                String pair=translationPair();
                String hint=pair.isEmpty()?host.getString(R.string.text_selection_translate):
                    host.getString(R.string.dictionary_translate,pair.replace("|"," → ").toUpperCase(Locale.ROOT));
                translate.setContentDescription(hint);
                translate.setTooltipText(hint);
                showSource();
            };
            heading.addTextChangedListener(new TextWatcher(){
                public void beforeTextChanged(CharSequence value,int start,int count,int after){}
                public void onTextChanged(CharSequence value,int start,int before,int count){}
                public void afterTextChanged(Editable value){
                    revision++;
                    offer.removeAllViews();
                    loading=false;
                    translationLemma=title().equalsIgnoreCase(word.text)?word.data.optString("translationLemma"):"";
                    source=title().equalsIgnoreCase(word.text)&&!word.definition.isEmpty()
                        ?new WordDefinitions(word.data.optString("lemma",word.text),word.definition,word.data.optBoolean("suggested")):null;
                    refresh.run();
                }
            });
            refresh.run();
        }

        void suggest(String id){
            if(packId()==null||offer.getChildCount()!=0)return;
            DictionaryPacks.suggest(host,offer,id);
        }

        String packId(){
            String term=DictionaryArchive.key(title());
            if(!WordDefinitions.term(term).isEmpty())return "ru";
            return term.matches("[a-z]+(?:[-'][a-z]+)*")&&translationPair().equals("en|ru")?"en-ru":null;
        }

        String translationPair(){
            return WordDefinitions.translationPair(title(),word.key.substring(0,word.key.indexOf('|')),preferredLanguage(host),secondLanguage());
        }

        // A missing entry never forwards a word to the network without a separate tap.
        boolean offline(String id,String text,boolean translate,Runnable online){
            DictionaryArchive archive=DictionaryPacks.installed(host,id);
            if(archive==null)return false;
            int request=revision;
            loading=true;
            info.removeAllViews();
            info.addView(label(host,host.getString(R.string.pack_searching),false));
            worker.execute(()->{
                try{
                    DictionaryArchive.Hit hit=archive.lookup(text);
                    main.post(()->{
                        if(!active()||request!=revision)return;
                        loading=false;
                        if(hit!=null){
                            if(translate){
                                translationLemma=hit.title;
                                insert(hit.text);
                            }else accept(new WordDefinitions(hit.title,hit.text,false));
                            showSource();
                        }else{
                            showSource();
                            info.addView(label(host,host.getString(R.string.pack_missing),false));
                            TextView search=action(host,R.string.pack_online);
                            search.setOnClickListener(v->{
                                if(active()&&request==revision&&!loading)online.run();
                            });
                            info.addView(search);
                        }
                    });
                }catch(java.io.IOException|RuntimeException invalid){
                    main.post(()->{
                        if(!active()||request!=revision)return;
                        loading=false;
                        showSource();
                        host.dialog().setMessage(R.string.pack_corrupt)
                            .setPositiveButton(R.string.packs_title,(d,i)->DictionaryPacks.show(host))
                            .setNegativeButton(R.string.cancel,null).show();
                    });
                }
            });
            return true;
        }

        void translate(boolean choose){
            if(loading||!validTitle())return;
            String text=title();
            String pair=translationPair();
            if(!choose&&packId()!=null&&(pair.equals("ru|en")||pair.equals("en|ru"))
                    &&offline(pair.replace('|','-'),text,true,()->translate(true)))return;
            int request=revision;
            Runnable external=()->new TextActions(host).translateWord(text,result->{
                if(request==revision&&!text.equalsIgnoreCase(result.trim()))insert(result);
            });
            if(pair.isEmpty()){external.run();return;}
            SharedPreferences prefs=host.getSharedPreferences(LANG_PREFS,0);
            if(!choose&&prefs.getBoolean("mymemory",false)){
                translateOnline(text,pair,external);
                return;
            }
            String direction=pair.replace("|"," → ").toUpperCase(Locale.ROOT);
            host.dialog().setTitle(host.getString(R.string.dictionary_translate,direction))
                .setMessage(R.string.dictionary_online_info)
                .setPositiveButton(R.string.text_selection_translate,(d,i)->{
                    prefs.edit().putBoolean("mymemory",true).apply();
                    translateOnline(text,pair,external);
                })
                .setNeutralButton(R.string.dictionary_external,(d,i)->{
                    prefs.edit().remove("mymemory").apply();
                    external.run();
                })
                .setNegativeButton(R.string.cancel,null).show();
        }

        void translateOnline(String text,String pair,Runnable external){
            int request=revision;
            loading=true;
            info.removeAllViews();
            info.addView(label(host,host.getString(R.string.dictionary_translating),false));
            worker.execute(()->{
                String value;
                try{value=WordDefinitions.translate(text,pair);}
                catch(java.io.IOException|JSONException|RuntimeException failure){value=null;}
                String translation=value;
                main.post(()->{
                    if(!active()||revision!=request)return;
                    loading=false;
                    showSource();
                    if(translation!=null){insert(translation);suggest(pair.replace('|','-'));}
                    else host.dialog().setMessage(R.string.dictionary_translation_failed)
                        .setPositiveButton(R.string.dictionary_external,(d,i)->external.run())
                        .setNegativeButton(R.string.cancel,null).show();
                });
            });
        }
        boolean active(){
            return note.isAttachedToWindow()&&!host.isFinishing()&&!host.isDestroyed();
        }

        void insert(String result){
            if(!active())return;
            String before=note.getText().toString();
            String after=withResult(before,result);
            if(!after.equals(before)){
                if(before.trim().isEmpty())note.getText().replace(0,before.length(),after);
                else note.getText().append(after.substring(before.length()));
            }
        }

        void credit(String title){
            TextView credit=label(host,"",false);
            credit.setTextSize(12);
            credit.setPadding(0,host.dp(8),0,host.dp(12));
            credit.setText(Html.fromHtml("<a href=\""+WordDefinitions.article(title)+"\">"+host.getString(R.string.definition_source)
                +"</a>  <a href=\"https://creativecommons.org/licenses/by-sa/4.0/\">CC BY-SA 4.0</a>",Html.FROM_HTML_MODE_LEGACY));
            credit.setLinkTextColor(host.appearance.accent);
            credit.setMovementMethod(android.text.method.LinkMovementMethod.getInstance());
            credit.setMinHeight(host.dp(44));
            credits.addView(credit);
        }

        void showSource(){
            info.removeAllViews();
            credits.removeAllViews();
            if(!translationLemma.isEmpty()&&(source==null||!translationLemma.equalsIgnoreCase(source.title)))credit(translationLemma);
            if(source==null)return;
            if(!source.title.equalsIgnoreCase(title())){
                String match=host.getString(source.suggested?R.string.definition_guess:R.string.definition_form,source.title);
                TextView adjust=action(host,R.string.definition_adjust);
                adjust.setText(host.getString(R.string.word_form_edit,match));
                adjust.setTextSize(14);
                adjust.setContentDescription(match+". "+host.getString(R.string.definition_adjust));
                adjust.setOnClickListener(v->{if(!loading)manual(source.title);});
                credits.addView(adjust);
            }
            credit(source.title);
        }

        void manual(String query){
            LinearLayout form=column(host);
            EditText field=new EditText(host);
            host.themedText(field,Surface.INK,Typeface.NORMAL);
            field.setSingleLine();
            field.setText(query);
            field.setSelectAllOnFocus(true);
            form.addView(field);
            AlertDialog dialog=host.dialog().setTitle(R.string.definition_adjust).setMessage(R.string.definition_missing)
                .setView(form).setPositiveButton(R.string.definition_retry,null).setNegativeButton(R.string.cancel,null).show();
            Runnable search=()->{
                String term=WordDefinitions.term(field.getText().toString());
                if(term.isEmpty())field.setError(host.getString(R.string.definition_russian));
                else{dialog.dismiss();find(term);}
            };
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->search.run());
            field.setOnEditorActionListener((v,id,event)->{search.run();return true;});
        }

        void accept(WordDefinitions result){
            if(source!=null&&source.suggested){
                String current=note.getText().toString();
                if(current.equals(source.definition)||current.endsWith("\n"+source.definition))
                    note.getText().delete(current.length()-source.definition.length(),current.length());
            }
            source=result;
            insert(result.definition);
        }

        void find(String query){
            if(!offline("ru",query,false,()->findOnline(query)))findOnline(query);
        }

        void findOnline(String query){
            int request=revision;
            loading=true;
            info.removeAllViews();
            info.addView(label(host,host.getString(R.string.definition_loading),false));
            worker.execute(()->{
                try{
                    WordDefinitions result=WordDefinitions.lookup(query);
                    main.post(()->{
                        if(!active()||revision!=request)return;
                        loading=false;
                        if(result!=null){accept(result);suggest("ru");}
                        showSource();
                        if(result==null)manual(query);
                    });
                }catch(java.io.IOException|JSONException|RuntimeException error){
                    main.post(()->{
                        if(!active()||revision!=request)return;
                        loading=false;
                        showSource();
                        info.addView(label(host,host.getString(R.string.definition_offline),false));
                    });
                }
            });
        }
    }
}
