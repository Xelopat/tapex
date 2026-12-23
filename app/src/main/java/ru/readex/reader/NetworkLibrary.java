package ru.readex.reader;

import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.*;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import org.json.*;

import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import ru.readex.reader.CatalogSearch.Source;
import ru.readex.reader.CatalogResults.Item;

final class NetworkLibrary implements View.OnAttachStateChangeListener {
    private final LibraryActivity host;
    private final ReadingAppearance a;
    private final LinearLayout form;
    private final ScrollView scroll;
    private final TextView title;
    private final SharedPreferences saved;
    private final Supplier<List<Book>> known;
    private final Consumer<Book> open;
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private final Deque<Place> history=new ArrayDeque<>();
    private final List<Source> sources=new ArrayList<>();
    private final CatalogSearch search=new CatalogSearch();
    private final CatalogResults results;
    private final List<Item> matches=new ArrayList<>();
    private final Map<Source,Item> actions=new LinkedHashMap<>();
    private final Runnable onClose;
    private boolean managing,global;
    private int expected,received;
    private String pendingSearch="";
    private String term="";
    private CatalogResults.Position position=new CatalogResults.Position();
    private Source source;
    private CatalogClient client;
    private Future<?> task;
    private int generation;
    private boolean overlay,editing;

    private static final class Place {
        final String name;
        final Opds.Page page;
        final CatalogResults.Position position=new CatalogResults.Position();
        final String query;
        Place(String name,Opds.Page page,String query){this.name=name;this.page=page;this.query=query;}
    }

    NetworkLibrary(LibraryActivity host,LinearLayout form,ScrollView scroll,TextView title,
                   Supplier<List<Book>> known,Consumer<Book> open,Runnable onClose){
        this.host=host;this.form=form;this.scroll=scroll;this.title=title;this.known=known;this.open=open;
        this.onClose=onClose;
        results=new CatalogResults(host,()->{managing=true;home();});
        results.setVisibility(View.GONE);
        ((LinearLayout)scroll.getParent()).addView(results,new LinearLayout.LayoutParams(-1,-2));
        a=host.appearance;saved=host.getSharedPreferences("network-libraries",0);
        sources.addAll(customSources(saved));
        sources.add(new Source(s(R.string.net_moshkov),Opds.MOSHKOV,false));
        sources.add(new Source(s(R.string.net_wiki),CatalogBooks.WIKI,false));
        Source tolstoy=new Source("Tolstoy.ru",CatalogBooks.TOLSTOY,false);
        tolstoy.assets=host.getAssets();
        sources.add(tolstoy);
        sources.add(new Source("Project Gutenberg",Opds.GUTENBERG,false));
        Set<String> disabled=saved.getStringSet("disabled",Collections.emptySet());
        for(Source source:sources)source.enabled=!disabled.contains(source.url);
        form.addOnAttachStateChangeListener(this);
    }

    @Override public void onViewAttachedToWindow(View view){}
    @Override public void onViewDetachedFromWindow(View view){dispose();}

    static List<Source> customSources(android.content.SharedPreferences saved){
        List<Source> sources=new ArrayList<>();
        try{
            JSONArray list=new JSONArray(saved.getString("sources","[]"));
            for(int i=0;i<list.length();i++){
                JSONObject item=list.getJSONObject(i);
                Source source=new Source(item.getString("name"),item.getString("url"),item.optBoolean("calibre"));
                source.covers=item.optBoolean("covers",false);
                if(!source.builtin())sources.add(source);
            }
        }catch(JSONException ignored){}
        return sources;
    }

    private void save(){
        if(!term.isEmpty())pendingSearch=term;
        clearResults();
        JSONArray list=new JSONArray();
        Set<String> disabled=new HashSet<>();
        try{
            for(Source item:sources){
                if(!item.enabled)disabled.add(item.url);
                if(!item.builtin())list.put(new JSONObject().put("name",item.name).put("url",item.url).put("calibre",item.calibre).put("covers",item.covers));
            }
        }catch(JSONException impossible){throw new AssertionError(impossible);}
        saved.edit().putString("sources",list.toString()).putStringSet("disabled",disabled).apply();
    }

    private int dp(int size){return host.dp(size);}
    private String s(int id){return host.getString(id);}
    private TextView text(String value,int size,int color,boolean bold){
        TextView view=new TextView(host);
        view.setText(value);view.setTextSize(size);view.setTextColor(color);
        view.setTypeface(a.typeface,bold?Typeface.BOLD:Typeface.NORMAL);
        return view;
    }
    private void note(String value,int color){
        TextView label=text(value,14,color,false);
        label.setPadding(dp(6),dp(8),dp(6),dp(14));
        form.addView(label);
    }
    private void reset(String heading){
        global=false;
        results.hide();scroll.setVisibility(View.VISIBLE);
        hideKeyboard();
        title.setText(heading);title.setMaxLines(2);title.setEllipsize(TextUtils.TruncateAt.END);
        form.removeAllViews();scroll.scrollTo(0,0);
    }
    private void hideKeyboard(){
        host.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(form.getWindowToken(),0);
    }
    private ImageView icon(int id,int color){
        ImageView icon=new ImageView(host);icon.setImageResource(id);icon.setColorFilter(color);
        icon.setScaleType(ImageView.ScaleType.CENTER);return icon;
    }
    private void row(int glyph,int tint,String name,String hint,int end,Runnable action,Source item){
        LinearLayout row=new LinearLayout(host);row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(glyph==0?52:68));
        row.setPadding(dp(6),dp(8),dp(2),dp(8));
        row.setBackground(host.buttonBackground(Color.TRANSPARENT,a.pressed,14));
        if(glyph!=0){
            ImageView image=icon(glyph,tint);
            image.setBackground(host.shape(ReadingAppearance.mix(a.paper,tint,.12f),13));
            row.addView(image,dp(44),dp(44));
        }
        LinearLayout labels=new LinearLayout(host);labels.setOrientation(LinearLayout.VERTICAL);
        labels.setPadding(dp(glyph==0?2:13),0,dp(6),0);
        TextView first=text(name,16,a.ink,glyph!=0);
        first.setMaxLines(3);first.setEllipsize(TextUtils.TruncateAt.END);
        labels.addView(first);
        if(!hint.isEmpty()){
            TextView subtitle=text(hint,13,a.muted,false);
            subtitle.setMaxLines(2);subtitle.setEllipsize(TextUtils.TruncateAt.END);
            subtitle.setPadding(0,dp(3),0,0);labels.addView(subtitle);
        }
        row.addView(labels,new LinearLayout.LayoutParams(0,-2,1));
        if(item!=null){
            if(!item.builtin()){
                ImageButton more=host.iconButton(R.drawable.library_more,s(R.string.edit)+", "+name,()->edit(item,item.calibre));
                more.setBackground(host.buttonBackground(Color.TRANSPARENT,a.pressed,20));
                row.addView(more,dp(42),dp(44));
            }
            Switch enable=new Switch(host);host.themedSwitch(enable);
            enable.setContentDescription(host.getString(R.string.net_include,name));
            enable.setChecked(item.enabled);
            enable.setOnCheckedChangeListener((v,checked)->{
                item.enabled=checked;
                if(!checked)item.signOut();
                save();
            });
            row.addView(enable,-2,dp(48));
        }else row.addView(icon(end,end==R.drawable.library_download?a.accent:a.muted),dp(30),dp(32));
        row.setOnClickListener(v->action.run());form.addView(row,new LinearLayout.LayoutParams(-1,-2));
    }

    private void action(String value,boolean primary,Runnable click){
        Button b=host.button(value,primary,v->click.run());
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,-2);
        b.setMinHeight(dp(48));p.topMargin=dp(8);form.addView(b,p);
    }

    void home(String initial){
        home();
        if(!initial.isEmpty())results.prefill(initial);
    }
    void home(){
        history.clear();source=null;client=null;overlay=editing=false;
        if(!managing){
            String again=pendingSearch;pendingSearch="";
            if(!again.isEmpty()&&sources.stream().anyMatch(it->it.enabled))searchAll(again);
            else showSearch();
            return;
        }
        reset(s(R.string.net_library));
        row(R.drawable.library_server,a.accent,s(R.string.net_calibre),s(R.string.net_calibre_hint),
                R.drawable.library_disclosure,()->edit(null,true),null);
        row(R.drawable.library_plus,a.accent,s(R.string.net_add),s(R.string.net_add_hint),
                R.drawable.library_disclosure,()->edit(null,false),null);
        note(s(R.string.net_settings_hint),a.muted);
        for(Source item:sources){
            boolean lib=item.url.equals(Opds.MOSHKOV),gut=item.url.equals(Opds.GUTENBERG);
            int glyph=item.index()?R.drawable.library_classics:lib?R.drawable.library_volumes:gut?R.drawable.library_classics:
                    item.calibre?R.drawable.library_server:R.drawable.library_network;
            int tint=lib?(a.dark?0xffa3d8c6:0xff2b715e):gut?(a.dark?0xffffc292:0xff975825):a.accent;
            String hint=item.url.equals(CatalogBooks.WIKI)?s(R.string.net_wiki_hint):
                    item.url.equals(CatalogBooks.TOLSTOY)?s(R.string.net_tolstoy_hint):lib?s(R.string.net_moshkov_hint):gut?s(R.string.net_gutenberg_hint):android.net.Uri.parse(item.url).getAuthority();
            row(glyph,tint,item.name,hint,0,()->connect(item),item);
        }
        View divider=new View(host);divider.setBackgroundColor(a.line);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(-1,1);p.setMargins(dp(6),dp(12),dp(6),dp(10));
        form.addView(divider,p);

    }

    private EditText field(String hint,String value,int type){
        EditText input=new EditText(host);
        input.setInputType(type);input.setSingleLine();input.setTextSize(16);input.setTypeface(a.typeface);
        input.setHint(hint);input.setText(value);input.setTextColor(a.ink);input.setHintTextColor(a.muted);
        input.setBackground(host.shape(a.control,12));input.setPadding(dp(14),dp(10),dp(12),dp(10));
        input.setMinHeight(dp(50));input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);
        params.bottomMargin=dp(10);form.addView(input,params);
        return input;
    }

    private void edit(Source previous,boolean calibre){
        editing=true;
        reset(s(previous!=null?R.string.edit:calibre?R.string.net_calibre:R.string.net_add));
        note(s(calibre?R.string.net_calibre_help:R.string.net_opds_help),a.muted);
        TextView addressLabel=text(s(R.string.net_address),14,a.ink,true);
        addressLabel.setPadding(dp(6),dp(10),dp(6),dp(4));
        form.addView(addressLabel);
        EditText url=field(calibre?"192.168.1.10:8080":"https://example.org/opds",previous==null?"":previous.url,
                InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
        url.setId(View.generateViewId());
        addressLabel.setLabelFor(url.getId());
        TextView error=text("",14,a.danger,false);
        error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        error.setPadding(dp(6),0,dp(6),dp(10));
        error.setVisibility(View.GONE);
        form.addView(error);
        url.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence value,int start,int count,int after){}
            public void onTextChanged(CharSequence value,int start,int before,int count){error.setVisibility(View.GONE);}
            public void afterTextChanged(android.text.Editable value){}
        });
        EditText name=field(s(R.string.net_name),previous==null?"":previous.name,InputType.TYPE_CLASS_TEXT);
        CheckBox covers=new CheckBox(host);
        if(!calibre){
            covers.setText(R.string.net_use_for_covers);
            covers.setTextColor(a.ink);
            covers.setTypeface(a.typeface);
            covers.setChecked(previous!=null&&previous.covers);
            form.addView(covers);
        }
        Runnable submit=()->{
            URL endpoint;
            String raw=url.getText().toString().trim();
            try{endpoint=Opds.url(raw,calibre);}
            catch(Exception invalid){
                error.setText(raw.isEmpty()?(calibre?R.string.net_host_missing:R.string.net_address_missing):
                    raw.matches("^(?:[^/]+://)?[^/?#]*@.*")?R.string.net_address_login:R.string.net_address_error);
                error.setVisibility(View.VISIBLE);
                return;
            }
            String address=endpoint.toString();
            String label=name.getText().toString().trim();
            if(label.isEmpty())label=calibre?"Calibre":endpoint.getHost();
            if(address.equals(Opds.MOSHKOV)||address.equals(Opds.GUTENBERG)||
                    sources.stream().anyMatch(it->it!=previous&&it.url.equals(address))){
                error.setText(R.string.net_existing);error.setVisibility(View.VISIBLE);return;
            }
            Source item=new Source(label,address,calibre);
            item.covers=!calibre&&covers.isChecked()&&"https".equals(endpoint.getProtocol());
            if(previous!=null)item.enabled=previous.enabled;
            if(previous==null)sources.add(0,item);else sources.set(sources.indexOf(previous),item);
            save();editing=false;connect(item);
        };
        action(s(R.string.net_connect),true,submit);
        if(previous!=null)action(s(R.string.net_remove),false,()->host.dialog().setTitle(previous.name)
                .setMessage(R.string.net_remove_confirm).setNegativeButton(R.string.cancel,null)
                .setPositiveButton(R.string.net_remove,(d,i)->{sources.remove(previous);save();home();}).show());
        onEnter(name,EditorInfo.IME_ACTION_DONE,submit);
    }

    private void onEnter(EditText field,int action,Runnable submit){
        field.setImeOptions(action);field.setOnEditorActionListener((v,id,event)->{
            if(id!=action&&(event==null||event.getKeyCode()!=KeyEvent.KEYCODE_ENTER||event.getAction()!=KeyEvent.ACTION_UP))return false;
            submit.run();return true;
        });
    }

    private void clearResults(){
        search.cancel();matches.clear();actions.clear();
        received=expected=0;term="";position=new CatalogResults.Position();
    }

    private void showSearch(){
        reset(s(R.string.net_title));global=true;
        results.sourceCount((int)sources.stream().filter(src->src.enabled).count());
        scroll.setVisibility(View.GONE);
        results.show(position,term,this::searchAll,true,!term.isEmpty());
        updateSearch();
        if(term.isEmpty()&&sources.stream().anyMatch(src->src.enabled))results.focus();
    }

    private void searchAll(String query){
        if(sources.stream().noneMatch(src->src.enabled)){managing=true;home();return;}
        clearResults();term=query;
        for(Source source:sources)if(source.enabled)expected++;
        showSearch();
        search.start(sources,query,this::receive);
    }

    private String searchHint(CatalogSearch.Result result){
        int error=result.error;
        if(error==R.string.net_auth)return s(R.string.net_login);
        if(error==R.string.net_browse_only)return s(error);
        String message;
        if(error==R.string.net_status)message=host.getString(R.string.net_http_short,result.status);
        else if(error==R.string.net_offline)message=s(R.string.net_unavailable);
        else if(error==R.string.net_tls)message=s(R.string.net_tls_short);
        else if(error==R.string.net_bad_feed||error==R.string.net_html)message=s(R.string.net_invalid_response);
        else if(error==R.string.net_address_error||error==R.string.net_auth_unsupported||error==R.string.net_local_only)return s(error);
        else message=s(error);
        return host.getString(R.string.net_retry_source,message);
    }

    private void receive(CatalogSearch.Result result){
        received++;
        Source src=result.source;
        if(result.page!=null)addPage(src,result.page);
        else{
            boolean browse=result.error==R.string.net_browse_only;
            String hint=searchHint(result);
            actions.put(src,new Item(src.name,hint,false,true,()->{
                if(browse){connect(src);return;}
                if(!select(src))return;
                String query=term;
                run(src.name,s(R.string.net_loading),c->src.find(c,query),page->{
                    actions.remove(src);
                    addPage(src,page);
                    home();
                });
            }));
        }
        if(global)updateSearch();
    }

    private void addPage(Source src,Opds.Page page){
        addEntries(matches,src,page,true);
        if(page.next!=null)actions.put(src,new Item(s(R.string.net_more_books),src.name,false,true,()->{
            if(!select(src))return;
            String query=term;
            run(src.name,s(R.string.net_loading),c->CatalogBooks.books(c,c.page(page.next,null),query,
                    src.url.equals(Opds.MOSHKOV)),next->{
                actions.remove(src);
                if(next.next!=null&&next.next.toString().equals(page.next.toString()))next.next=null;
                addPage(src,next);home();
            });
        }));
    }

    private void updateSearch(){
        List<Item> rows=new ArrayList<>(matches);
        if(!results.hasScrolled())rows.sort(Comparator.comparingInt(i->i.rank));
        rows.addAll(actions.values());
        String status;
        if(term.isEmpty()){
            status=sources.stream().anyMatch(src->src.enabled)?"":s(R.string.net_no_sources);
        }else if(received<expected)status=host.getString(R.string.net_wait,received,expected);
        else if(matches.isEmpty())status=s(actions.isEmpty()?R.string.net_none:R.string.net_check_sources);
        else status=host.getString(R.string.net_matches,matches.size());
        results.update(rows,status,received<expected);
    }

    private boolean select(Source item){
        source=item;
        try{
            client=item.connection();
            return true;
        }catch(MalformedURLException invalid){edit(item,item.calibre);return false;}
    }
    private void connect(Source item){
        if(!select(item))return;
        if(item.index()){
            if(item.url.equals(CatalogBooks.WIKI)){
                push(item.name,new Opds.Page());
                results.focus();
            }else run(item.name,s(R.string.net_loading),c->item.find(c,""),page->push(item.name,page));
            return;
        }
        run(item.name,s(R.string.net_loading),c->c.page(Opds.url(item.url,false),null),page->{
            if(page.search!=null)item.template=page.search;
            push(item.name,page);
        });
    }
    private void load(String name,URL url,boolean detail){load(name,url,detail,"");}
    private void load(String name,URL url,boolean detail,String query){
        run(name,s(R.string.net_loading),c->query.isEmpty()?c.page(url,null):
                CatalogBooks.books(c,c.page(url,null),query,source.url.equals(Opds.MOSHKOV)),page->{
            if(detail)page.rows.removeIf(row->row.books.isEmpty());
            if(page.rows.isEmpty()&&page.next==null){
                Toast.makeText(host,R.string.net_empty,Toast.LENGTH_SHORT).show();render();return;
            }
            if(page.rows.size()==1&&page.next==null){
                Opds.Entry item=page.rows.get(0);
                if(!item.books.isEmpty()&&(detail||name.equals(item.title))){choose(item);return;}
            }
            push(name,page,query);
        });
    }
    private void push(String name,Opds.Page page){push(name,page,"");}
    private void push(String name,Opds.Page page,String query){
        if(page.search==null)page.search=history.isEmpty()?source.template:history.peek().page.search;
        history.push(new Place(name,page,query));
        int rows=0;
        for(Place item:history)rows+=item.page.rows.size();
        while(history.size()>24||rows>3500&&history.size()>1)rows-=history.removeLast().page.rows.size();
        render();
    }

    private void addEntries(List<Item> rows,Source src,Opds.Page page,boolean combined){
        for(Opds.Entry entry:page.rows){
            boolean book=entry.isWork();
            if(combined&&!book)continue;
            String hint=entry.byline;
            String display=entry.title;
            if(!book&&src.calibre&&display.startsWith("По полю ")){
                display=display.substring(8);hint="";
                if(display.equals("Самый новый"))display=s(R.string.net_newest);
            }
            if(combined)hint=(hint.isEmpty()?"":hint+"  —  ")+src.name;
            String heading=display;
            Item result=new Item(display,hint,book,false,()->{
                if(combined&&!select(src))return;
                if(!entry.books.isEmpty())choose(entry);else load(heading,entry.section,entry.detail);
            });
            if(combined)result.rank=entry.searchRank;
            rows.add(result);
        }
    }

    private void render(){
        overlay=editing=false;
        if(history.isEmpty()){home();return;}
        Place place=history.peek();Opds.Page page=place.page;
        reset(place.name);scroll.setVisibility(View.GONE);
        List<Item> rows=new ArrayList<>();
        addEntries(rows,source,page,false);
        if(page.next!=null)rows.add(new Item(s(R.string.net_next),"",false,true,()->load(place.name,page.next,false,place.query)));
        boolean wikiStart=source.url.equals(CatalogBooks.WIKI)&&history.size()==1;
        results.show(place.position,place.query,page.search==null&&!source.index()?null:q->{
            String heading="«"+q+"»";
            run(heading,s(R.string.net_loading),c->source.find(c,q,page.search),
                    found->push(heading,found,q));
        },false,!wikiStart);
        results.update(rows,wikiStart?s(R.string.net_wiki_hint):rows.isEmpty()?s(R.string.net_none):"",false);
    }

    private void choose(Opds.Entry entry){
        overlay=true;
        reset(s(R.string.net_download));
        TextView book=text(entry.title,19,a.ink,true);book.setPadding(dp(6),dp(10),dp(6),dp(4));form.addView(book);
        if(!entry.author.isEmpty())note(entry.author,a.muted);
        note(s(R.string.net_download_hint),a.muted);
        Map<String,Opds.Edition> unique=new LinkedHashMap<>();
        for(Opds.Edition edition:entry.books)unique.putIfAbsent(edition.url.toExternalForm(),edition);
        List<Opds.Edition> editions=new ArrayList<>(unique.values());
        editions.sort(Comparator.comparingInt(Opds.Edition::priority));
        if(editions.isEmpty())return;
        Map<String,Integer> counts=new HashMap<>();
        List<String> hints=new ArrayList<>();
        for(Opds.Edition edition:editions){
            int description=edition.description();
            String hint=description!=0?s(description):
                edition.label.isEmpty()||edition.label.equalsIgnoreCase(edition.type())?
                    edition.url.getHost():edition.label;
            hints.add(hint);
            counts.merge(edition.format+"\n"+hint,1,Integer::sum);
        }
        Map<String,Integer> seen=new HashMap<>();
        for(int i=0;i<editions.size();i++){
            String key=editions.get(i).format+"\n"+hints.get(i);
            if(counts.get(key)>1)hints.set(i,host.getString(R.string.net_variant,seen.merge(key,1,Integer::sum))+" — "+hints.get(i));
        }
        showEdition(entry,editions.get(0),hints.get(0));
        if(editions.size()>1){
            Button more=host.button(host.getString(R.string.net_more_formats,editions.size()-1),false,v->{
                form.removeView(v);
                for(int i=1;i<editions.size();i++)showEdition(entry,editions.get(i),hints.get(i));
            });
            more.setMinHeight(dp(48));
            form.addView(more,-1,-2);
        }
    }

    private void showEdition(Opds.Entry entry,Opds.Edition edition,String hint){
        row(R.drawable.library_download,a.accent,edition.type(),hint,R.drawable.library_disclosure,()->{
            List<Book> existing=known.get();
            run(entry.title,s(R.string.net_downloading),c->c.download(edition.url,(at,in,size)->
                BookImport.receive(host,in,size,entry,edition.format,existing)),open);
        },null);
    }

    private interface Request<T>{T fetch(CatalogClient client) throws Exception;}
    private <T> void run(String heading,String message,Request<T> request,Consumer<T> success){
        overlay=true;
        reset(heading);
        ProgressBar spinner=new ProgressBar(host,null,android.R.attr.progressBarStyleHorizontal);
        spinner.setIndeterminate(true);spinner.setIndeterminateTintList(ColorStateList.valueOf(a.accent));
        form.addView(spinner,new LinearLayout.LayoutParams(-1,dp(12)));
        note(message,a.muted);action(s(R.string.cancel),false,this::back);
        int id=++generation;
        CatalogClient connection=client;
        task=io.submit(()->{
            try{
                T result=request.fetch(connection);
                host.runOnUiThread(()->{
                    if(!current(id))return;
                    task=null;
                    if(!managing)source.signedIn(connection);
                    success.accept(result);
                });
            }catch(Exception e){
                host.runOnUiThread(()->{
                    if(!current(id))return;
                    task=null;reset(heading);
                    Runnable retry=()->run(heading,message,request,success);
                    int reason=CatalogClient.reason(e);
                    if(reason==R.string.net_auth){
                        note(s(connection.username.isEmpty()?R.string.net_auth:R.string.net_wrong_password),a.muted);
                        EditText user=field(s(R.string.net_username),connection.username,InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
                        EditText password=field(s(R.string.net_password),"",InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
                        Runnable login=()->{
                            connection.username=user.getText().toString().trim();connection.password=password.getText().toString();
                            retry.run();
                        };
                        action(s(R.string.net_login),true,login);
                        onEnter(password,EditorInfo.IME_ACTION_DONE,login);
                    }else{
                        note(reason==R.string.net_status?host.getString(reason,((CatalogClient.Problem)e).status):s(reason),a.danger);
                        action(s(R.string.net_retry),true,retry);
                    }
                    if(managing&&history.isEmpty()&&!source.builtin())action(s(R.string.edit),false,()->{overlay=false;edit(source,source.calibre);});
                    action(s(R.string.net_back),false,this::back);
                });
            }
        });
    }
    private boolean current(int id){return id==generation&&!io.isShutdown()&&!host.isDestroyed()&&!host.isFinishing();}

    boolean back(){
        if(task!=null){
            ++generation;task.cancel(true);task=null;client.cancel();
            try{
                CatalogClient fresh=new CatalogClient(new URL(source.url));
                fresh.username=client.username;fresh.password=client.password;client=fresh;
            }catch(MalformedURLException invalid){home();return true;}
        }
        if(editing||overlay){render();return true;}
        if(history.isEmpty()){
            if(managing){managing=false;home();return true;}
            return false;
        }
        history.pop();
        render();return true;
    }

    void close(){
        results.hide();
        ((ViewGroup)results.getParent()).removeView(results);
        scroll.setVisibility(View.VISIBLE);
        dispose();
    }

    private void dispose(){
        form.removeOnAttachStateChangeListener(this);
        ++generation;
        if(client!=null)client.cancel();
        for(Source item:sources)item.signOut();
        search.close();onClose.run();
        io.shutdownNow();client=null;history.clear();
    }
}
