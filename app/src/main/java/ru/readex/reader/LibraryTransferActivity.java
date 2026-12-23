package ru.readex.reader;

import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.widget.ImageButton;
import android.content.ContentResolver;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

public final class LibraryTransferActivity extends Surface {
    private final CloudDownloads cloudDownloads=new CloudDownloads(this);
    static final String BOOK = "transfer-book", TITLE = "transfer-title", ENTRY = "transfer-entry", BOOKS = "transfer-selection";
    static final int RESULT_TRANSFER=61;
    private static final int PICK_IMPORT=1, PICK_EXPORT=2, PICK_MATCH=3, GOOGLE_AUTH=4;
    private static final int[] SECTIONS={LibraryTransfer.FILES,LibraryTransfer.METADATA,LibraryTransfer.READING,LibraryTransfer.SETTINGS,LibraryTransfer.VOCABULARY};
    private static final int[] LABELS={R.string.transfer_files,R.string.transfer_metadata,R.string.transfer_reading,R.string.transfer_settings,R.string.transfer_vocabulary};
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private LinearLayout pane,bar;
    private ScrollView scroll;
    private int cloudOffset;
    private boolean editingSync;
    private int page;
    private Book current;
    private String entry;
    private boolean rarContainer;
    private ArrayList<String> selection,initialSelection;
    private LibraryTransfer.ExportScope exportScope;
    private int exportMask;
    private LibraryTransfer.Preview preview;
    private LibraryTransfer.Item manual;
    private File exported;
    private Future<?> job;
    private int generation;
    private boolean applying;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        try {
            String book=getIntent().getStringExtra(BOOK);
            if(book!=null) current=Book.read(new JSONArray(book));
        } catch(Exception failure) { finish();return; }
        entry=getIntent().getStringExtra(ENTRY);
        rarContainer=entry!=null&&!entry.isEmpty()&&current!=null&&current.type().equals("RAR");
        if(entry==null || current!=null && !current.type().equals("ZIP"))entry="";
        initialSelection=getIntent().getStringArrayListExtra(BOOKS);
        selection=initialSelection;
        LinearLayout root=new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        bar=new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(bar,new LinearLayout.LayoutParams(-1,-2));
        scroll=new ScrollView(this);
        pane=new LinearLayout(this);
        pane.setOrientation(LinearLayout.VERTICAL);
        pane.setPadding(dp(18),dp(10),dp(18),dp(24));
        scroll.addView(pane);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        mount(settingsFrame(root,()->false));
        if(android.os.Build.VERSION.SDK_INT>=33)getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,this::navigateBack);
        if(state!=null&&state.containsKey("export-mask")){
            selection=state.getStringArrayList("export-books");
            chooseExport(state.getInt("export-mask"));
        }else home();
    }

    @Override protected void onSaveInstanceState(Bundle state){
        super.onSaveInstanceState(state);
        if(page==R.string.transfer_create||page==R.string.transfer_ready){
            state.putInt("export-mask",exportMask);
            if(selection!=null)state.putStringArrayList("export-books",selection);
        }
    }

    private void home() {
        editingSync=false;
        clearPreview();
        if(exported!=null){exported.delete();exported=null;}
        if(initialSelection!=null){chooseExport();return;}
        heading(current==null?R.string.transfer_sync_title:R.string.transfer_book_title);
        if(current==null)link(R.string.sync_google,R.drawable.library_cloud,this::cloud,R.string.sync_link_hint);
        else text(currentTitle());
        link(R.string.transfer_create,R.drawable.library_transfer,this::chooseExport,current==null?R.string.transfer_export_hint:R.string.transfer_export_current);
        link(R.string.transfer_restore,R.drawable.library_open_file,()->pick(PICK_IMPORT),R.string.transfer_restore_hint);
    }

    private void link(int title,int icon,Runnable action,int summary){
        Button row=link(title,icon,action);
        bindAppearance(row,a->{
            String name=getString(title);
            android.text.SpannableString caption=new android.text.SpannableString(name+"\n"+getString(summary));
            caption.setSpan(new android.text.style.RelativeSizeSpan(.84f),name.length()+1,caption.length(),0);
            caption.setSpan(new android.text.style.ForegroundColorSpan(a.muted),name.length()+1,caption.length(),0);
            row.setText(caption);
            row.setPaddingRelative(dp(4),dp(10),dp(4),dp(10));
        });
    }

    private Button link(int title,int icon,Runnable action){
        Button row=button(title,action);
        row.setCompoundDrawablePadding(dp(14));
        bindAppearance(row,a->{
            android.graphics.drawable.Drawable glyph=getDrawable(icon).mutate();
            glyph.setTint(a.accent);
            android.graphics.drawable.Drawable arrow=getDrawable(R.drawable.library_disclosure).mutate();
            arrow.setTint(a.muted);
            row.setCompoundDrawablesRelativeWithIntrinsicBounds(glyph,null,arrow,null);
        });
        return row;
    }

    private void cloud(){
        heading(editingSync?R.string.sync_options:R.string.sync_title);
        android.content.SharedPreferences prefs=CloudSync.prefs(this);
        if(CloudSync.active()){
            text(CloudSync.progress(this));
            pane.postDelayed(()->{if(live(generation)&&syncPage(page))cloud();},750);
            return;
        }
        String type=prefs.getString(CloudSync.TYPE,null);
        if(type==null){
            if(!CloudSync.googleAvailable(this)){
                text(getString(R.string.sync_google_unavailable));
                link(R.string.transfer_create,R.drawable.library_transfer,this::chooseExport,R.string.transfer_export_hint);
                link(R.string.transfer_restore,R.drawable.library_open_file,()->pick(PICK_IMPORT),R.string.transfer_restore_hint);
                return;
            }
            SyncOptions.prepare(prefs);
        }
        if(editingSync){
            syncSettings(prefs);
            return;
        }
        if(type==null){
            text(getString(R.string.sync_start_summary, syncSummary(prefs)));
            if(prefs.getBoolean(CloudLibrary.CATALOG,false))
                text(getString(prefs.getBoolean(CloudLibrary.WIFI,false)?R.string.sync_wifi:R.string.sync_mobile_info)).setTextSize(14);
            Button connect=button(R.string.sync_connect,this::syncNow);
            connect.getLayoutParams().width=LinearLayout.LayoutParams.MATCH_PARENT;
            link(R.string.sync_options,R.drawable.library_settings,this::openSyncSettings);
            return;
        }
        TextView provider=text(getString(R.string.sync_google));
        themedText(provider,INK,Typeface.BOLD);
        provider.setOnLongClickListener(v->{
            dialog().setTitle(R.string.sync_google).setMessage(getString(R.string.sync_quota,
                prefs.getInt("last-drive-calls",0),prefs.getInt("last-drive-units",0),
                prefs.getLong("drive-calls",0),prefs.getLong("drive-units",0)))
                .setPositiveButton(R.string.done,null).show();
            return true;
        });

        long time=prefs.getLong(CloudSync.LAST,0);
        boolean unfinished=prefs.getBoolean(CloudSync.PARTIAL,false);
        if(unfinished)themedText(text(getString(R.string.sync_partial)),INK,Typeface.BOLD);
        else if(time!=0)text(getString(R.string.sync_status,
            java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,java.text.DateFormat.SHORT)
                .format(new java.util.Date(time)),prefs.getInt(CloudSync.COUNT,0)));
        String error=prefs.getString(CloudSync.ERROR,"");
        if(!unfinished&&prefs.contains(CloudSyncJob.PENDING)&&(error.isEmpty()||"sync_network".equals(error)||"sync_busy".equals(error)))
            text(getString(R.string.sync_waiting));
        if(error.startsWith("sync_")){
            text(getString(CloudSync.errorLabel(error)));
        }
        button("sync_conflict".equals(error)?R.string.sync_review:error.isEmpty()?R.string.sync_now:R.string.sync_try_again,this::syncNow);
        link(R.string.sync_options,R.drawable.library_settings,this::openSyncSettings);
        if(CloudLibrary.listed(prefs)){
            int missing=new CloudDownloads.Plan(CloudLibrary.available(prefs),null).books.size();
            if(missing>0)button(R.string.sync_download_all,()->cloudDownloads.confirm(null,
                getString(R.string.sync_library_download),this::cloud))
                .setText(getString(R.string.sync_download_count,missing));
        }
        if(CloudLibrary.listed(prefs))button(R.string.catalog_storage,this::storage);
        themedText(text(getString(R.string.sync_account)),INK,Typeface.BOLD);
        text(getString(R.string.sync_data_info)).setTextSize(14);
        button(R.string.sync_disconnect,()->dialog().setMessage(R.string.sync_confirm)
            .setNegativeButton(android.R.string.cancel,null)
            .setPositiveButton(R.string.sync_disconnect,(d,w)->{
                busy(R.string.sync_running,false);
                CloudSync.disconnect(this,ok->{
                    if(!isFinishing()&&!isDestroyed()){cloud();if(!ok)alert(ReaderWeb.dataError(this,R.string.sync_invalid));}
                });
            }).show());
    }

    private void openSyncSettings(){
        editingSync=true;
        cloud();
    }

    private String syncSummary(android.content.SharedPreferences p){
        List<String> items=new ArrayList<>();
        if(CloudLibrary.listed(p)){
            int books=R.string.sync_summary_list;
            if(p.getBoolean(CloudLibrary.CATALOG,false)){
                if(!p.getBoolean(CloudLibrary.SELECTIVE,false))books=R.string.sync_summary_books;
                else if(!p.getStringSet(CloudLibrary.SELECTED,java.util.Collections.emptySet()).isEmpty())
                    books=R.string.sync_summary_selected;
            }
            items.add(getString(books));
        }
        items.add(getString(R.string.sync_summary_reading));
        if(p.getBoolean(CloudData.STATS,false))items.add(getString(R.string.sync_summary_stats));
        if(p.getBoolean(CloudData.WORDS,false))items.add(getString(R.string.sync_summary_words));
        if(p.getBoolean(CloudData.SHELVES,false))items.add(getString(R.string.sync_summary_shelves));
        return android.icu.text.ListFormatter.getInstance(getResources().getConfiguration().getLocales().get(0)).format(items);
    }

    private void syncSettings(android.content.SharedPreferences prefs){
        android.widget.Switch auto=new android.widget.Switch(this);
        auto.setText(R.string.sync_auto);
        auto.setMinHeight(dp(54));
        auto.setTextSize(16);
        themedSwitch(auto);
        auto.setChecked(prefs.getBoolean(CloudSync.AUTO,true));
        pane.addView(auto,new LinearLayout.LayoutParams(-1,-2));
        text(getString(R.string.sync_default)).setTextSize(14);
        syncOption(prefs,CloudLibrary.LIST,R.string.catalog_list);
        syncOption(prefs,CloudData.STATS,R.string.sync_stats);
        syncOption(prefs,CloudData.WORDS,R.string.sync_words);
        syncOption(prefs,CloudData.SHELVES,R.string.sync_shelves);
        if(CloudLibrary.listed(prefs)){
            themedText(text(getString(R.string.sync_file_controls)),INK,Typeface.BOLD);
            syncOption(prefs,CloudLibrary.CATALOG,R.string.sync_books);
        }
        if(prefs.getBoolean(CloudLibrary.CATALOG,false)){
            Button scope=button(R.string.sync_all_files,()->uploadScope(prefs));
            if(CloudLibrary.legacySelection(prefs))text(getString(R.string.sync_reselect));
            if(prefs.getBoolean(CloudLibrary.SELECTIVE,false))
                scope.setText(prefs.getStringSet(CloudLibrary.SELECTED,java.util.Collections.emptySet()).isEmpty()?
                    getString(R.string.sync_download_only):getString(R.string.sync_selected_files,prefs.getStringSet(CloudLibrary.SELECTED,java.util.Collections.emptySet()).size()));
        }
        if(CloudLibrary.listed(prefs))syncOption(prefs,CloudLibrary.WIFI,R.string.sync_wifi);
        boolean receiving=prefs.getBoolean(CloudLibrary.SELECTIVE,false)&&prefs.getStringSet(CloudLibrary.SELECTED,java.util.Collections.emptySet()).isEmpty();
        TextView uploadHint=prefs.getBoolean(CloudLibrary.CATALOG,false)&&!receiving?
            text(getString(auto.isChecked()?R.string.sync_upload_auto:R.string.sync_upload_manual)):null;
        if(uploadHint!=null)uploadHint.setTextSize(14);
        auto.setOnCheckedChangeListener((v,enabled)->{
            prefs.edit().putBoolean(CloudSync.AUTO,enabled).apply();
            if(uploadHint!=null)uploadHint.setText(enabled?R.string.sync_upload_auto:R.string.sync_upload_manual);
            if(enabled){CloudSync.optionsChanged();CloudSyncJob.enqueue(this);}
            else CloudSyncJob.clear(this);
        });
        exclusions(prefs);
        button(R.string.done,this::navigateBack);
    }

    private void syncOption(android.content.SharedPreferences prefs,String key,int label){
        android.widget.Switch option=new android.widget.Switch(this);
        option.setText(label);
        option.setMinHeight(dp(50));
        option.setTextSize(16);
        themedSwitch(option);
        option.setChecked(CloudLibrary.LIST.equals(key)?CloudLibrary.listed(prefs):prefs.getBoolean(key,false));
        option.setOnCheckedChangeListener((v,on)->{
            if(on==(CloudLibrary.LIST.equals(key)?CloudLibrary.listed(prefs):prefs.getBoolean(key,false)))return;
            if(CloudSync.active()){cloud();return;}
            Runnable save=()->{
                android.content.SharedPreferences.Editor setting=prefs.edit().putBoolean(key,on);
                if(CloudLibrary.LIST.equals(key)&&!on)setting.putBoolean(CloudLibrary.CATALOG,false);
                if(CloudLibrary.CATALOG.equals(key))setting.putBoolean(CloudLibrary.LIST,true);
                setting.apply();
                CloudSync.optionsChanged();
                option.setChecked(on);
                if(CloudLibrary.CATALOG.equals(key)||CloudLibrary.LIST.equals(key)||CloudLibrary.WIFI.equals(key)){
                    if("sync_wifi_wait".equals(prefs.getString(CloudSync.ERROR,"")))prefs.edit().remove(CloudSync.ERROR).apply();
                    cloud();
                }
                CloudSyncJob.enqueue(this);
            };
            if(on&&CloudLibrary.CATALOG.equals(key)){
                option.setChecked(false);
                uploadScope(prefs);
            }else save.run();
        });
        pane.addView(option,new LinearLayout.LayoutParams(-1,-2));
        if(CloudData.STATS.equals(key))text(getString(R.string.sync_stats_hint)).setTextSize(14);
    }

    private void uploadScope(android.content.SharedPreferences prefs){
        boolean wifi=prefs.getBoolean(CloudLibrary.WIFI,false);
        String[] choices={getString(R.string.sync_all),getString(R.string.sync_pick),getString(R.string.sync_download_only)};
        int selectedMode=!prefs.getBoolean(CloudLibrary.SELECTIVE,false)?0:
            prefs.getStringSet(CloudLibrary.SELECTED,java.util.Collections.emptySet()).isEmpty()?2:1;
        dialog().setTitle(R.string.sync_mode).setSingleChoiceItems(choices,selectedMode,(d,index)->{
            d.dismiss();
            if(index==0)saveUploads(prefs,null,null,wifi);
            else if(index==1)chooseUploads(prefs,wifi);
            else downloadOnly(prefs,wifi);
        }).setNegativeButton(android.R.string.cancel,null).show();
    }

    private void downloadOnly(android.content.SharedPreferences prefs,boolean wifi){
        dialog().setTitle(R.string.sync_download_only).setMessage(R.string.sync_no_upload)
            .setPositiveButton(R.string.sync_save_selection,(d,w)->enableUploads(prefs,
                java.util.Collections.emptySet(),java.util.Collections.emptySet(),wifi))
            .setNegativeButton(android.R.string.cancel,null).show();
    }

    private void chooseUploads(android.content.SharedPreferences prefs,boolean wifi){
        Set<String> picked=new LinkedHashSet<>();
        Set<String> saved=prefs.getStringSet(CloudLibrary.SELECTED,java.util.Collections.emptySet());
        busy(R.string.sync_hashing,true);
        work(()->{
            List<Book> books=new ArrayList<>();
            BookEdits edits=new BookEdits(this);
            CloudLibrary index=new CloudLibrary(this);
            index.index(null);
            Set<String> excluded=CloudPrivacy.excluded(this);
            CloudLibrary.Uploads uploads=new CloudLibrary.Uploads(prefs);
            boolean restore=!saved.isEmpty()&&!CloudLibrary.legacySelection(prefs);
            for(Map.Entry<String,List<Book>> row:index.local.entrySet()){
                if(Thread.currentThread().isInterrupted())throw new InterruptedException();
                if(excluded.contains(row.getKey()))continue;
                for(Book file:row.getValue())books.add(edits.apply(file));
                Book selected=restore?uploads.source(row.getKey(),row.getValue()):null;
                if(selected!=null)picked.add(selected.readerId());
            }
            books.sort(java.util.Comparator.comparing(Book::displayTitle,String.CASE_INSENSITIVE_ORDER));
            return books;
        },books->{cloud();pickUploads(prefs,books,picked,wifi);});
    }

    private void saveUploads(android.content.SharedPreferences prefs,Set<String> selected,Set<String> hints,boolean wifi){
        if(CloudSync.active()){cloud();alert(R.string.sync_running);return;}
        busy(R.string.sync_hashing,true);
        work(()->new CloudStorage.Summary(this,selected),summary->{
            cloud();
            dialog().setTitle(R.string.sync_books)
                .setMessage((hints!=null&&selected.size()<hints.size()?getString(R.string.sync_selection_summary,hints.size())+"\n\n":"")+
                    getString(R.string.catalog_summary,summary.count,CloudStorage.size(this,summary.total),
                    summary.existing,CloudStorage.size(this,summary.bytes))+getString(wifi?R.string.sync_wifi:R.string.sync_mobile_info)+"\n\n"+
                    getString(R.string.sync_book_info))
                .setNegativeButton(android.R.string.cancel,null)
                .setPositiveButton(R.string.sync_save_selection,(d,w)->enableUploads(prefs,selected,hints,wifi)).show();
        });
    }

    private void enableUploads(android.content.SharedPreferences prefs,Set<String> selected,Set<String> hints,boolean wifi){
        if(CloudSync.active()){cloud();alert(R.string.sync_running);return;}
        android.content.SharedPreferences.Editor edit=prefs.edit().putBoolean(CloudLibrary.LIST,true).putBoolean(CloudLibrary.CATALOG,true)
            .putBoolean(CloudLibrary.SELECTIVE,selected!=null).putBoolean(CloudLibrary.WIFI,wifi);
        if(selected!=null)edit.putStringSet(CloudLibrary.SELECTED,selected).putStringSet(CloudLibrary.PREFERRED,hints);
        if("sync_wifi_wait".equals(prefs.getString(CloudSync.ERROR,"")))edit.remove(CloudSync.ERROR);
        edit.apply();
        CloudSync.optionsChanged();
        CloudSyncJob.filesAdded(this);
        cloud();
    }

    private String itemLabel(JSONObject item){
        return item.optString("title")+", "+Book.extension(item.optString("name")).toUpperCase(java.util.Locale.ROOT)+
            ", "+CloudStorage.size(this,item.optLong("size"));
    }
    private void storage(){
        heading(R.string.catalog_storage);
        android.content.SharedPreferences p=CloudSync.prefs(this);
        JSONObject data=CatalogState.read(p,CloudLibrary.INVENTORY);
        List<String> all=CatalogState.keys(data);
        all.sort(java.util.Comparator.comparing(h->data.optJSONObject(h).optString("title"),String.CASE_INSENSITIVE_ORDER));
        long bytes=0;
        int count=0;
        for(String h:all){
            JSONObject item=data.optJSONObject(h);
            if(item.optBoolean("downloadable")){count++;bytes+=item.optLong("size");}
        }
        text(getString(R.string.catalog_usage,count,CloudStorage.size(this,bytes)));
        if(CatalogState.read(p,CatalogState.PENDING).length()>0)text(getString(R.string.catalog_queued));
        button(R.string.sync_now,this::syncNow);
        if(all.isEmpty())return;
        button(R.string.catalog_duplicates,()->{
            busy(R.string.sync_hashing,true);
            work(()->CloudStorage.similar(this,data),pairs->{
                storage();
                if(pairs.isEmpty()){alert(R.string.catalog_unique);return;}
                String[] choices=new String[pairs.size()];
                for(int i=0;i<choices.length;i++){
                    String[] pair=pairs.get(i);
                    choices[i]=itemLabel(data.optJSONObject(pair[0]))+"\n"+itemLabel(data.optJSONObject(pair[1]));
                }
                dialog().setTitle(R.string.catalog_duplicates).setItems(choices,(d,i)->{
                    String[] pair=pairs.get(i);
                    String[] names=new String[2];
                    for(int k=0;k<2;k++){
                        JSONObject item=data.optJSONObject(pair[k]);
                        names[k]=itemLabel(item)+"\n"+item.optString("author")+", "+item.optString("name");
                    }
                    dialog().setTitle(R.string.catalog_primary).setItems(names,(picker,keep)->
                        CloudStorage.confirm(this,p.getString("device",""),pair[1-keep],names[keep],
                            CatalogState.JOIN,pair[keep],R.string.catalog_join_hint,this::syncNow))
                        .setNegativeButton(android.R.string.cancel,null).show();
                }).setNegativeButton(android.R.string.cancel,null).show();
            });
        });
        String[] labels=new String[all.size()];
        for(int i=0;i<labels.length;i++){
            String h=all.get(i);
            JSONObject item=data.optJSONObject(h);
            labels[i]=itemLabel(item)+(item.optBoolean("downloadable")?"":", "+getString(R.string.catalog_only));
        }
        button(R.string.catalog_manage,()->dialog().setTitle(R.string.catalog_manage).setItems(labels,(d,i)->{
            String h=all.get(i);
            CloudStorage.menu(this,h,labels[i],null,this::syncNow);
        }).setNegativeButton(android.R.string.cancel,null).show());
    }

    private void exclusions(android.content.SharedPreferences prefs){
        int count=CloudPrivacy.excluded(this).size();
        Button button=button(R.string.sync_exclude,()->{
            busy(R.string.sync_hashing,true);
            Map<String,String> hashes=new HashMap<>();
            Map<String,String> labels=new HashMap<>();
            Set<String> selected=new LinkedHashSet<>();
            Set<String> saved=CloudPrivacy.excluded(this);
            work(()->{
                List<Book> books=new ArrayList<>();
                BookEdits edits=new BookEdits(this);
                for(Book file:LibraryTransfer.library(this).values()){
                    if(Thread.currentThread().isInterrupted())throw new InterruptedException();
                    if(!Book.FORMATS.contains(Book.extension(file.name)))continue;
                    try{
                        String hash=BookContent.hashForOpening(this,file,"");
                        Book b=edits.apply(file);
                        if(labels.putIfAbsent(hash,b.displayTitle())!=null)continue;
                        hashes.put(b.readerId(),hash);
                        if(saved.contains(hash))selected.add(b.readerId());
                        books.add(b);
                    }catch(IOException|SecurityException ignored){}
                }
                books.sort(java.util.Comparator.comparing(Book::displayTitle,String.CASE_INSENSITIVE_ORDER));
                return books;
            },books->{
                cloud();
                pickBooks(books,selected,R.string.sync_exclude_count,()->{
                    if(CloudSync.active()){cloud();alert(R.string.sync_running);return;}
                    Set<String> hidden=new LinkedHashSet<>(saved);
                    hidden.removeAll(hashes.values());
                    for(String id:selected)hidden.add(hashes.get(id));
                    hashes.keySet().retainAll(selected);
                    CloudPrivacy.link(this,hashes);
                    CloudPrivacy.save(this,hidden,labels);
                    CloudSync.optionsChanged();
                    CloudSyncJob.enqueue(this);
                    cloud();
                });
            });
        });
        if(count>0)button.setText(getString(R.string.sync_exclude_count,count));
    }

    private void pickUploads(android.content.SharedPreferences prefs,List<Book> books,Set<String> selected,boolean wifi){
        pickBooks(books,selected,R.string.sync_filter_files,()->{
            if(selected.isEmpty()){downloadOnly(prefs,wifi);return;}
            busy(R.string.sync_hashing,true);
            work(()->{
                Set<String> digests=new LinkedHashSet<>();
                for(Book file:books)if(selected.contains(file.readerId())){
                    if(Thread.currentThread().isInterrupted())throw new InterruptedException();
                    digests.add(BookContent.hashForOpening(this,file,""));
                }
                return digests;
            },digests->saveUploads(prefs,digests,selected,wifi));
        });
    }

    private void pickBooks(List<Book> books,Set<String> selected,int title,Runnable apply){
        Map<String,Integer> names=new HashMap<>();
        for(Book b:books){
            names.merge(b.displayTitle(),1,Integer::sum);
        }
        LinearLayout content=new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(12),dp(6),dp(12),dp(8));
        AlertDialog picker=dialog().setView(content).create();
        // Keep actions above the scrolling list, including with large fonts and the IME open.
        LinearLayout bar=new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        content.addView(bar,-1,-2);
        ImageButton close=new ImageButton(this,null,android.R.attr.borderlessButtonStyle);
        close.setImageResource(R.drawable.library_close);
        close.setColorFilter(appearance.ink);
        close.setContentDescription(getString(android.R.string.cancel));
        close.setOnClickListener(v->picker.cancel());
        bar.addView(close,dp(48),dp(48));
        TextView count=new TextView(this);
        count.setTextSize(16);
        themedText(count,INK,Typeface.BOLD);
        count.setText(getString(title,selected.size()));
        bar.addView(count,new LinearLayout.LayoutParams(0,-2,1));
        Button done=new Button(this,null,android.R.attr.borderlessButtonStyle);
        done.setText(R.string.done);
        done.setAllCaps(false);
        done.setMinHeight(dp(48));
        done.setTextSize(15);
        themedText(done,GREEN,Typeface.BOLD);
        done.setOnClickListener(v->{picker.dismiss();apply.run();});
        bar.addView(done,-2,-2);
        LinearLayout search=new LinearLayout(this);
        search.setGravity(Gravity.CENTER_VERTICAL);
        content.addView(search,-1,-2);
        CheckBox all=choice();
        if(title==R.string.zip_file_count)search.addView(all,dp(48),dp(48));
        android.widget.EditText query=field(search,R.string.library_search_hint);
        query.setLayoutParams(new LinearLayout.LayoutParams(0,-2,1));
        if(getResources().getConfiguration().fontScale>1.3f)query.setHint(R.string.search_short);
        android.widget.ListView list=new android.widget.ListView(this);
        if(title==R.string.sync_exclude_count){
            TextView hint=new TextView(this);
            themedText(hint,MUTED,Typeface.NORMAL);
            hint.setTextSize(14);
            hint.setText(R.string.sync_exclude_hint);
            hint.setPadding(dp(4),dp(6),dp(4),dp(12));
            list.addHeaderView(hint,null,false);
        }
        content.addView(list,new LinearLayout.LayoutParams(-1,0,1));
        TextView empty=new TextView(this);
        themedText(empty,MUTED,Typeface.NORMAL);
        empty.setText(R.string.no_books_found);
        empty.setGravity(Gravity.CENTER);
        content.addView(empty,new LinearLayout.LayoutParams(-1,dp(56)));
        list.setEmptyView(empty);
        List<Book> shown=new ArrayList<>(books);
        android.widget.BaseAdapter adapter=new android.widget.BaseAdapter(){
            public int getCount(){return shown.size();}
            public Book getItem(int i){return shown.get(i);}
            public long getItemId(int i){return i;}
            public View getView(int i,View recycled,android.view.ViewGroup parent){
                CheckBox box=recycled instanceof CheckBox?(CheckBox)recycled:choice();
                Book b=getItem(i);
                String id=title==R.string.zip_file_count?b.identity:b.readerId();
                String detail=names.get(b.displayTitle())>1?b.identity:b.author;
                String label=b.displayTitle()+", "+b.type();
                if(title==R.string.zip_file_count){
                    if(exportScope.archived.contains(id))label=getString(R.string.archive)+" — "+label;
                    else if(exportScope.outside.contains(id))label=getString(R.string.zip_hidden)+" — "+label;
                }
                SpannableString line=new SpannableString(detail.isEmpty()?label:label+"\n"+detail);
                if(!detail.isEmpty()){
                    line.setSpan(new RelativeSizeSpan(.84f),label.length()+1,line.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    line.setSpan(new ForegroundColorSpan(appearance.muted),label.length()+1,line.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                box.setText(line);
                box.setOnCheckedChangeListener(null);
                box.setChecked(selected.contains(id));
                box.setOnCheckedChangeListener((v,on)->{
                    if(on)selected.add(id);else selected.remove(id);
                    count.setText(getString(title,selected.size()));
                    if(title==R.string.zip_file_count)notifyDataSetChanged();
                });
                return box;
            }
        };
        list.setAdapter(adapter);
        query.addTextChangedListener(new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void afterTextChanged(android.text.Editable s){}
            public void onTextChanged(CharSequence s,int start,int before,int count){
                String term=s.toString().trim().toLowerCase(java.util.Locale.ROOT);
                shown.clear();
                for(Book b:books)if((b.displayTitle()+" "+b.author+" "+b.name).toLowerCase(java.util.Locale.ROOT).contains(term))shown.add(b);
                adapter.notifyDataSetChanged();
                list.setSelection(term.isEmpty()?0:list.getHeaderViewsCount());
            }
        });
        picker.show();
        picker.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if(title==R.string.zip_file_count){
            Runnable refresh=()->{
                done.setEnabled(!selected.isEmpty());
                done.setAlpha(done.isEnabled()?1f:.45f);
                all.setEnabled(!shown.isEmpty());
                all.setChecked(!shown.isEmpty()&&shown.stream().allMatch(b->selected.contains(b.identity)));
                int action=query.length()==0?(all.isChecked()?R.string.unselect_all:R.string.select_all):
                    (all.isChecked()?R.string.clear_matches:R.string.select_matches);
                all.setContentDescription(getString(action));
                all.setTooltipText(getString(action));
            };
            adapter.registerDataSetObserver(new android.database.DataSetObserver(){
                @Override public void onChanged(){refresh.run();}
            });
            all.setOnClickListener(v->{
                boolean clear=!all.isChecked();
                for(Book file:shown){
                    if(clear)selected.remove(file.identity);
                    else selected.add(file.identity);
                }
                count.setText(getString(title,selected.size()));
                adapter.notifyDataSetChanged();
            });
            refresh.run();
        }
    }

    private android.widget.EditText field(LinearLayout parent,int hint){
        android.widget.EditText input=new android.widget.EditText(this);
        input.setSingleLine(true);
        input.setSaveEnabled(false);
        input.setHint(hint);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        input.setMinHeight(dp(52));
        input.setTextSize(16);
        themedText(input,INK,Typeface.NORMAL);
        bindAppearance(input,a->{
            input.setHintTextColor(a.muted);
            input.setBackgroundTintList(ColorStateList.valueOf(a.accent));
        });
        parent.addView(input,new LinearLayout.LayoutParams(-1,-2));
        return input;
    }

    private boolean syncing(){return !isDestroyed()&&!isFinishing()&&page==R.string.sync_running;}
    private final CloudSync.Listener syncListener=new CloudSync.Listener(){
        public void finished(int error){
            if(!syncing())return;
            cloud();
            if(error!=0&&error!=R.string.sync_conflict&&!CloudSync.prefs(LibraryTransferActivity.this).contains(CloudSync.TYPE))
                alert(error);
        }
        public void approveTransfer(Runnable approved){
            if(!syncing())return;
            dialog().setTitle(R.string.sync_change_account).setMessage(R.string.sync_transfer_warning)
                .setNegativeButton(android.R.string.cancel,(d,w)->cloud())
                .setOnCancelListener(d->cloud())
                .setPositiveButton(R.string.sync_transfer_confirm,(d,w)->approved.run()).show();
        }
        public void authorize(android.app.PendingIntent intent){
            try{startIntentSenderForResult(intent.getIntentSender(),GOOGLE_AUTH,null,0,0,0);}
            catch(android.content.IntentSender.SendIntentException e){finished(R.string.sync_google_denied);}
        }
        public void conflict(JSONArray conflicts,Consumer<String> resolve){
            if(!isFinishing()&&!isDestroyed()&&page==R.string.sync_title)
                compare(conflicts,0,new JSONObject(),resolve);
        }
    };

    private void syncNow(){
        busy(R.string.sync_running,false);
        CloudSync.start(this,this::syncing,syncListener);
    }

    private void compare(JSONArray conflicts,int index,JSONObject answers,Consumer<String> resolve){
        if(index==conflicts.length()){
            busy(R.string.sync_running,false);
            resolve.accept(answers.toString());
            return;
        }
        JSONObject conflict=conflicts.optJSONObject(index);
        JSONArray values=conflict.optJSONArray("values");
        String[] options=new String[values.length()];
        String kind=conflict.optString("kind");
        String title=CloudData.WORDS.equals(kind)?getString(R.string.sync_words):
            CloudData.SHELVES.equals(kind)?conflict.optString("key").substring(65):getString(R.string.sync_title);
        for(int i=0;i<options.length;i++){
            JSONObject value=values.optJSONObject(i);
            String summary=getString(R.string.sync_deleted);
            if(value!=null){
                if(!value.optString("bookTitle").isEmpty())title=value.optString("bookTitle");
                if(CloudData.WORDS.equals(kind)){
                    title=value.optString("word");
                    StringBuilder card=new StringBuilder(value.optString("meaning"));
                    JSONArray examples=value.optJSONArray("examples");
                    if(examples!=null&&examples.length()>0){
                        JSONObject sample=examples.optJSONObject(examples.length()-1);
                        if(sample!=null)card.append("\n").append(sample.optString("book")).append("\n").append(sample.optString("example"));
                    }
                    summary=card.toString().trim();
                    if(summary.isEmpty())summary=title;
                    if(summary.length()>220)summary=summary.substring(0,220)+"…";
                }else if(CloudData.SHELVES.equals(kind))summary=getString(R.string.sync_in_shelf);
                else if(conflict.optBoolean("position")){
                    summary=getString(R.string.sync_section,value.optInt("index")+1);
                    if(!value.isNull("progress"))summary=value.optInt("progress")+"%, "+summary;
                }
                else {
                    summary=(value.optString("note","")+" "+value.optString("quote","")).trim();
                    if(summary.length()>120)summary=summary.substring(0,120)+"…";
                    if(value.has("tags"))summary+=" "+value.optString("tags");
                    if(value.has("color"))summary+=" "+value.optString("color");
                    if(summary.trim().isEmpty())summary=getString(R.string.sync_section,value.optJSONObject("position").optInt("index")+1);
                }
            }
            boolean here=i==conflict.optInt("local");
            String source=getString(here?R.string.sync_local:R.string.sync_remote);
            JSONArray origins=conflict.optJSONArray("origins");
            JSONObject origin=origins==null?null:origins.optJSONObject(i);
            if(origin!=null){
                String label=origin.optString("label").replaceAll("[\\p{Cntrl}]"," ").trim();
                if(!here&&!label.isEmpty()){
                    source=label;
                    for(int j=0;j<origins.length();j++){
                        JSONObject other=origins.optJSONObject(j);
                        if(j!=i&&j!=conflict.optInt("local")&&other!=null&&label.equals(other.optString("label"))
                                &&origin.optString("device").matches("[a-f0-9]{4}")){
                            source+=", "+origin.optString("device");
                            break;
                        }
                    }
                }
                long stamp=origin.optLong("time");
                if(stamp>0)source+=", "+java.text.DateFormat.getDateTimeInstance(
                    java.text.DateFormat.SHORT,java.text.DateFormat.SHORT).format(new java.util.Date(stamp));
            }
            options[i]=source+"\n"+summary;
        }
        dialog().setTitle(title+"  ("+(index+1)+"/"+conflicts.length()+")")
            .setItems(options,(dialog,which)->{
                try{answers.put(conflict.optString("token"),which);}
                catch(org.json.JSONException e){alert(R.string.sync_invalid);return;}
                compare(conflicts,index+1,answers,resolve);
            }).setNegativeButton(android.R.string.cancel,null).show();
    }

    private int defaultSections(){
        return current!=null||initialSelection!=null?LibraryTransfer.BOOK_SECTIONS:LibraryTransfer.BOOK_SECTIONS|LibraryTransfer.SETTINGS;
    }

    private void chooseExport(){chooseExport(defaultSections());}

    private void chooseExport(int initialMask) {
        heading(R.string.transfer_create);
        exportScope=null;
        Button preset=initialSelection==null?link(R.string.transfer_scope,R.drawable.library_settings,null):null;
        Button selected=current==null?button(R.string.transfer_whole_library,null):null;
        if(selected==null)text(currentTitle());
        else {
            selected.setText(exportLabel());
            selected.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
            selected.setCompoundDrawablePadding(dp(10));
            android.graphics.drawable.Drawable arrow=getDrawable(R.drawable.library_disclosure).mutate();
            arrow.setTint(appearance.accent);
            selected.setCompoundDrawablesRelativeWithIntrinsicBounds(null,null,arrow,null);
            selected.setEnabled(false);
        }
        if(rarContainer)text(getString(R.string.transfer_rar_archive));
        int defaults=defaultSections();
        CheckBox[] sections=sectionChoices(LibraryTransfer.ALL,initialMask);
        if(preset!=null)preset.setOnClickListener(v->{
            int[] masks={defaults,LibraryTransfer.ALL,LibraryTransfer.SETTINGS};
            String[] labels={getString(current==null?R.string.transfer_no_words:R.string.transfer_current_only),
                getString(R.string.transfer_all_data),getString(R.string.transfer_settings_only)};
            int mask=chosen(sections);
            int checked=mask==masks[0]?0:mask==masks[1]?1:mask==masks[2]?2:-1;
            dialog().setTitle(R.string.transfer_scope).setSingleChoiceItems(labels,checked,(d,which)->{
                for(int i=0;i<sections.length;i++)sections[i].setChecked(LibraryTransfer.has(masks[which],SECTIONS[i]));
                d.dismiss();
            }).show();
        });
        TextView privacy=text(getString(R.string.transfer_private_notes));
        Button prepare=button(R.string.transfer_prepare,()->beginExport(chosen(sections)));
        Runnable update=()->{
            int mask=chosen(sections);
            exportMask=mask;
            if(preset!=null)preset.setText(mask==LibraryTransfer.ALL?R.string.transfer_all_data:
                mask==LibraryTransfer.SETTINGS?R.string.transfer_settings_only:
                mask==defaults?(current==null?R.string.transfer_no_words:R.string.transfer_current_only):R.string.transfer_custom_data);
            boolean words=LibraryTransfer.has(mask,LibraryTransfer.VOCABULARY);
            boolean books=LibraryTransfer.has(mask,LibraryTransfer.BOOK_SECTIONS);
            privacy.setText(words?R.string.transfer_words_privacy:R.string.transfer_private_notes);
            privacy.setVisibility(words||LibraryTransfer.has(mask,LibraryTransfer.READING)?View.VISIBLE:View.GONE);
            boolean ready=mask!=0&&(current!=null||!books||
                exportScope!=null&&!exportScope.selected(selection).isEmpty());
            prepare.setEnabled(ready);
            prepare.setAlpha(ready?1f:.45f);
            if(selected!=null)selected.setVisibility(books?View.VISIBLE:View.GONE);
        };
        for(CheckBox check:sections)if(check!=null)check.setOnCheckedChangeListener((v,value)->update.run());
        update.run();
        if(selected!=null){
            selected.setOnClickListener(v->chooseBooks(selected,update));
            work(()->new LibraryTransfer.ExportScope(this,LibraryTransfer.library(this),initialSelection),scope->{
                if(page!=R.string.transfer_create||!selected.isAttachedToWindow())return;
                exportScope=scope;
                selected.setText(exportLabel());
                selected.setEnabled(true);
                update.run();
            });
        }
    }

    private String exportLabel(){
        String label=getString(R.string.transfer_whole_library);
        if(exportScope==null)return label;
        List<Book> files=exportScope.selected(selection);
        label+="\n"+getString(R.string.book_file_counts,LibraryActivity.distinctBooks(files),files.size());
        int outside=0,archived=0;
        for(Book file:files){
            if(exportScope.outside.contains(file.identity))outside++;
            if(exportScope.archived.contains(file.identity))archived++;
        }
        if(!exportScope.outside.isEmpty())label+="\n"+getString(R.string.zip_outside,outside,exportScope.outside.size());
        if(!exportScope.archived.isEmpty())label+="\n"+getString(R.string.zip_archived,archived,exportScope.archived.size());
        return label;
    }

    private void chooseBooks(Button button,Runnable update){
        List<Book> books=new ArrayList<>();
        BookEdits edits=new BookEdits(this);
        for(Book file:exportScope.files)books.add(edits.apply(file));
        if(books.isEmpty()){alert(R.string.no_books_found);return;}
        Set<String> picked=new LinkedHashSet<>();
        for(Book file:exportScope.selected(selection))picked.add(file.identity);
        pickBooks(books,picked,R.string.zip_file_count,()->{
            selection=new ArrayList<>(picked);
            button.setText(exportLabel());
            update.run();
        });
    }

    private void beginExport(int sections) {
        if(sections==0)return;
        List<Book> books=new ArrayList<>();
        if(LibraryTransfer.has(sections,LibraryTransfer.BOOK_SECTIONS)){
            if(current!=null)books.add(current);
            else books.addAll(exportScope.selected(selection));
            if(books.isEmpty())return;
        }
        busy(R.string.transfer_working,true);
        work(()->LibraryTransfer.unavailable(this,books,entry),missing->{
            if(missing.isEmpty())writeExport(books,sections);
            else confirmMissing(books,missing,sections);
        });
    }

    private void confirmMissing(List<Book> books,Set<String> missing,int sections) {
        List<String> names=new ArrayList<>();
        for(Book book:books)if(missing.contains(book.identity))names.add(book.displayTitle());
        chooseExport(sections);
        dialog().setTitle(R.string.transfer_unavailable)
            .setMessage(String.join("\n",names)).setNegativeButton(android.R.string.cancel,null)
            .setPositiveButton(R.string.transfer_continue_available,(dialog,which)->{
                books.removeIf(book->missing.contains(book.identity));
                writeExport(books,sections);
            }).show();
    }

    private void writeExport(List<Book> books,int sections) {
        busy(R.string.transfer_working,true);
        int request=generation;
        Consumer<String> write=json->{
            if(!live(request))return;
            if(json==null){fail(ReaderWeb.dataError(this,R.string.transfer_failed));return;}
            work(()->LibraryTransfer.export(this,books,entry,sections,new JSONObject(json)),file->{
                if(exported!=null)exported.delete();
                exported=file;
                exportReady(books,sections);
            });
        };
        if(sections==LibraryTransfer.VOCABULARY)write.accept("{}");
        else ReadingBackup.transferSnapshot(getApplicationContext(),write::accept);
    }

    private String currentTitle(){
        String title=getIntent().getStringExtra(TITLE);
        if(title==null||title.trim().isEmpty())title=entry.isEmpty()?current.displayTitle():entry;
        if(current.volume>0&&entry.isEmpty()){
            String number=java.text.NumberFormat.getInstance(getResources().getConfiguration().getLocales().get(0)).format(current.volume);
            title+=", "+getString(R.string.volume_number,number);
        }
        return title;
    }

    private void reviseExport(){
        if(exported!=null){exported.delete();exported=null;}
        chooseExport(exportMask);
    }

    private void exportReady(List<Book> books,int sections) {
        heading(R.string.transfer_ready);
        if(current!=null&&LibraryTransfer.has(sections,LibraryTransfer.BOOK_SECTIONS))text(currentTitle());
        List<String> included=new ArrayList<>();
        for(int i=0;i<SECTIONS.length;i++)if(LibraryTransfer.has(sections,SECTIONS[i]))included.add(getString(LABELS[i]));
        text(String.join(", ",included));
        String size=android.text.format.Formatter.formatFileSize(this,exported.length());
        text(LibraryTransfer.has(sections,LibraryTransfer.BOOK_SECTIONS)?getString(R.string.book_file_counts,LibraryActivity.distinctBooks(books),books.size())+"\n"+size:size);
        if(LibraryTransfer.has(sections,LibraryTransfer.VOCABULARY))text(getString(R.string.transfer_words_privacy));
        button(R.string.transfer_change_scope,this::reviseExport);
        button(R.string.transfer_save,()->pick(PICK_EXPORT));
        Button share=button(R.string.share_file,()->{
            File source=exported;
            busy(R.string.transfer_working,false);
            work(()->BookShare.shareTransfer(this,source),transfer->{
                exported=null;
                transfer.choose(this);
                home();
            });
        });
        share.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        android.graphics.drawable.Drawable icon=getDrawable(R.drawable.library_share).mutate();
        icon.setTint(appearance.accent);
        share.setCompoundDrawablesRelativeWithIntrinsicBounds(null,null,icon,null);
        share.setCompoundDrawablePadding(dp(8));
        LinearLayout.LayoutParams box=new LinearLayout.LayoutParams(-2,-2);
        box.gravity=Gravity.END;
        share.setLayoutParams(box);
    }

    private void pick(int request) {
        boolean save=request==PICK_EXPORT;
        Intent intent=new Intent(save?Intent.ACTION_CREATE_DOCUMENT:Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType(request==PICK_MATCH?"*/*":"application/zip");
        if(save) intent.putExtra(Intent.EXTRA_TITLE,"tapex-transfer.zip");
        try {startActivityForResult(intent,request);}
        catch(android.content.ActivityNotFoundException failure){fail();}
    }

    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if(request==GOOGLE_AUTH){
            if(result!=RESULT_OK||data==null){cloud();return;}
            busy(R.string.sync_running,false);
            CloudSync.googleResult(this,data,this::syncing,syncListener);
            return;
        }
        if(result!=RESULT_OK || data==null || data.getData()==null)return;
        Uri uri=data.getData();
        if(request==PICK_IMPORT) readImport(uri);
        if(request==PICK_MATCH && preview!=null && manual!=null) matchFile(uri);
        if(request==PICK_EXPORT && exported!=null) {
            File source=exported;
            busy(R.string.transfer_working,false);
            work(()->{LibraryTransfer.save(this,source,uri);return null;},ignored->{
                home();
                alert(R.string.reading_profile_exported);
            });
        }
    }

    private void readImport(Uri uri) {
        clearPreview();
        busy(R.string.transfer_working,true);
        work(()->LibraryTransfer.inspect(this,uri,LibraryTransfer.library(this)),result->{
            preview=result;
            showPreview();
        });
    }

    private void showPreview() {
        LibraryTransfer.Preview backup=preview;
        heading(R.string.transfer_restore);
        if(backup.legacy) {
            text(getString(R.string.transfer_legacy));
            button(R.string.transfer_apply,()->apply(LibraryTransfer.ALL,false));
            return;
        }
        TextView summary=text("");
        CheckBox[] sections=sectionChoices(backup.sections,backup.sections);
        TextView words=backup.words==null?null:text(getString(R.string.transfer_words_summary,backup.words.count,
            backup.words.added,backup.words.updated));
        Button differences=backup.words==null||backup.words.conflicts.isEmpty()?null:
            button(R.string.transfer_word_differences,()->reviewWords(backup.words));
        if(differences!=null)differences.setText(getString(R.string.transfer_word_differences,backup.words.conflicts.size()));
        CheckBox replace=choice();
        replace.setText(R.string.transfer_replace_position);
        pane.addView(replace);
        Button resolve=button(R.string.transfer_resolve,this::chooseItem);
        Button applyButton=button(R.string.transfer_apply,()->apply(chosen(sections),!replace.isChecked()));
        Runnable update=()->{
            int mask=chosen(sections);
            boolean books=LibraryTransfer.has(mask,LibraryTransfer.BOOK_SECTIONS);
            int visible=LibraryTransfer.has(mask,LibraryTransfer.VOCABULARY)?View.VISIBLE:View.GONE;
            if(words!=null)words.setVisibility(visible);
            if(differences!=null)differences.setVisibility(visible);
            summary.setVisibility(books?View.VISIBLE:View.GONE);
            int missing=books?previewSummary(summary,LibraryTransfer.has(mask,LibraryTransfer.FILES)):0;
            resolve.setVisibility(missing>0?View.VISIBLE:View.GONE);
            boolean existing=LibraryTransfer.has(mask,LibraryTransfer.READING)&&
                backup.items.stream().anyMatch(item->item.target!=null);
            replace.setVisibility(existing?View.VISIBLE:View.GONE);
            if(!existing)replace.setChecked(false);
            boolean ready=mask!=0&&(!books||
                preview.items.stream().noneMatch(item->!item.matches.isEmpty()&&item.target==null));
            applyButton.setEnabled(ready);
            applyButton.setAlpha(ready?1f:.45f);
        };
        for(CheckBox check:sections)if(check!=null)check.setOnCheckedChangeListener((v,value)->update.run());
        update.run();
    }

    private void reviewWords(VocabularyTransfer words){
        CharSequence[] cards=new CharSequence[words.conflicts.size()];
        for(int i=0;i<cards.length;i++){
            VocabularyTransfer.Conflict conflict=words.conflicts.get(i);
            cards[i]=conflict.local.text;
        }
        dialog().setTitle(R.string.transfer_word_review).setItems(cards,(d,index)->{
            VocabularyTransfer.Conflict pair=words.conflicts.get(index);
            dialog().setTitle(pair.local.text).setMessage(getString(R.string.transfer_word_compare,
                pair.local.text,pair.local.meaning,pair.incoming.text,pair.incoming.meaning))
                .setPositiveButton(R.string.done,null).show();
        }).setPositiveButton(R.string.done,null).show();
    }

    private String archiveCounts(LibraryTransfer.Preview backup){
        Set<String> hashes=new LinkedHashSet<>();
        for(LibraryTransfer.Item item:backup.items)hashes.add(item.hash);
        return getString(R.string.book_file_counts,hashes.size(),backup.items.size())+"\n";
    }

    private int previewSummary(TextView summary,boolean includeFiles){
        int matched=0,added=0,missing=0;
        for(LibraryTransfer.Item item:preview.items) {
            if(item.target!=null)matched++;
            else if(item.matches.isEmpty()&&includeFiles)added++;
            else missing++;
        }
        summary.setText(getString(R.string.transfer_preview,added,matched,missing,archiveCounts(preview)));
        return missing;
    }

    private void chooseItem() {
        List<LibraryTransfer.Item> unmatched=new ArrayList<>();
        for(LibraryTransfer.Item item:preview.items)
            if(item.target==null)unmatched.add(item);
        unmatched.sort(java.util.Comparator.comparing(item->item.matches.isEmpty()));
        CharSequence[] names=new CharSequence[unmatched.size()];
        for(int i=0;i<names.length;i++){
            LibraryTransfer.Item item=unmatched.get(i);
            names[i]=item.name+"  #"+item.copy.substring(0,6);
        }
        dialog().setTitle(R.string.transfer_resolve).setItems(names,(dialog,which)->{
            manual=unmatched.get(which);
            if(manual.matches.isEmpty()) {pick(PICK_MATCH);return;}
            CharSequence[] candidates=new CharSequence[manual.matches.size()];
            for(int i=0;i<candidates.length;i++) candidates[i]=manual.matches.get(i).label();
            dialog().setTitle(manual.name).setItems(candidates,(list,selected)->{
                manual.target=manual.matches.get(selected);
                for(LibraryTransfer.Item other:preview.items)if(other.target==null&&other.hash.equals(manual.hash)){
                    other.matches.removeIf(candidate->candidate.label().equals(manual.target.label()));
                }
                showPreview();
            }).setNegativeButton(android.R.string.cancel,null).show();
        }).setNegativeButton(android.R.string.cancel,null).show();
    }

    private void matchFile(Uri uri) {
        LibraryTransfer.Item item=manual;
        busy(R.string.transfer_working,true);
        work(()->{
            ContentResolver resolver=getContentResolver();
            Book picked=Book.selected(this,uri,resolver.getType(uri));
            if(picked==null)return null;
            Book book=LibraryTransfer.library(this).getOrDefault(picked.identity,picked);
            return new LibraryTransfer.Match(book,"",BookContent.hash(this,book,""));
        },match->{
            showPreview();
            if(match==null){alert(R.string.transfer_failed);return;}
            if(item.changedEdition(match)){
                dialog().setTitle(R.string.transfer_changed_edition)
                    .setMessage(R.string.transfer_different_file).setNegativeButton(android.R.string.cancel,null)
                    .setPositiveButton(R.string.transfer_use_edition,(dialog,which)->setManualMatch(uri,item,match)).show();
                return;
            }
            setManualMatch(uri,item,match);
        });
    }

    private void setManualMatch(Uri uri,LibraryTransfer.Item item,LibraryTransfer.Match match){
        try {getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);}
        catch(SecurityException ignored){}
        item.target=match;
        showPreview();
    }

    private void apply(int sections,boolean preferLocal) {
        if(sections==0 || applying)return;
        LibraryTransfer.Preview backup=preview;
        if(LibraryTransfer.has(sections,LibraryTransfer.VOCABULARY)&&backup.words!=null&&!backup.words.conflicts.isEmpty()){
            dialog().setTitle(R.string.transfer_word_review).setMessage(getString(R.string.transfer_word_merge,backup.words.conflicts.size()))
                .setNeutralButton(R.string.transfer_word_review,(d,i)->reviewWords(backup.words))
                .setNegativeButton(R.string.cancel,null)
                .setPositiveButton(R.string.transfer_word_join,(d,i)->startImport(backup,sections,preferLocal)).show();
        }else startImport(backup,sections,preferLocal);
    }

    private void startImport(LibraryTransfer.Preview backup,int sections,boolean preferLocal){
        applying=true;
        busy(R.string.transfer_working,false);
        if(sections==LibraryTransfer.VOCABULARY){
            finishImport(backup,sections,preferLocal,null);
            return;
        }
        int request=generation;
        ReadingBackup.transferSnapshot(getApplicationContext(),json->{
            if(!live(request))return;
            if(json==null){fail(ReaderWeb.dataError(this,R.string.transfer_failed));return;}
            work(()->{
                JSONObject snapshot=new JSONObject(json);
                ReadingProfile profile=backup.legacy || LibraryTransfer.has(sections,LibraryTransfer.SETTINGS)?
                    backup.settings(this,snapshot,false):null;
                JSONObject records=backup.legacy?(profile.readerRecords==null?new JSONObject():profile.readerRecords):
                    LibraryTransfer.has(sections,LibraryTransfer.READING)?backup.validation():new JSONObject();
                return new Object[]{snapshot,records};
            },validated->ReadingBackup.validateState(getApplicationContext(),(JSONObject)validated[1],result->{
                if(!live(request))return;
                if(!"true".equals(result)){fail();return;}
                prepareImport(backup,sections,preferLocal,(JSONObject)validated[0]);
            }));
        });
    }

    private void prepareImport(LibraryTransfer.Preview backup,int sections,boolean preferLocal,JSONObject snapshot) {
        int request=generation;
        work(()->{
            if(!backup.legacy)backup.prepare(this,sections);
            return backup.legacy || LibraryTransfer.has(sections,LibraryTransfer.SETTINGS)?backup.settings(this,snapshot,true):null;
        },profile->{
            JSONObject records=backup.legacy?profile.readerRecords:backup.reading;
            if(records==null || records.length()==0) {
                finishImport(backup,sections,preferLocal,profile);
                return;
            }
            ReadingBackup.importState(getApplicationContext(),records,backup.verified,preferLocal,count->{
                if(!live(request))return;
                if(count==null){fail();return;}
                backup.notes=count;
                finishImport(backup,sections,preferLocal,profile);
            });
        });
    }

    private void finishImport(LibraryTransfer.Preview backup,int sections,boolean preferLocal,ReadingProfile profile) {
        try {
            if(backup.legacy) {
                if(profile.bookStatuses!=null)new ReadingStatus(this).restoreBackup(profile.bookStatuses);
            } else backup.commit(this,sections,preferLocal);
            if(profile!=null) {
                String saved=ReadingSettingsActivity.savedOptions(this);
                JSONObject old=new JSONObject(saved.isEmpty()?"{}":saved);
                for(String key:new String[]{ReadingButtons.FORWARD_KEY,ReadingButtons.BACK_KEY})
                    if(old.has(key))profile.options.put(key,old.get(key));
                ReadingThemeSchedule.clearOverride(this);
                ReadingThemeSchedule.resolve(this,profile.options);
                ReadingSettingsActivity.storeOptions(this,profile.options);
                ReaderActivity.storeOrientation(this,profile.orientation);
            }
        } catch(Exception failure) {fail();return;}
        applying=false;
        refreshAppearance();
        setResult(RESULT_OK);
        heading(R.string.reading_profile_imported);
        if(!backup.legacy&&LibraryTransfer.has(sections,LibraryTransfer.VOCABULARY))
            text(getString(R.string.transfer_words_summary,backup.words.count,backup.words.added,backup.words.updated));
        if(!backup.legacy&&LibraryTransfer.has(sections,LibraryTransfer.BOOK_SECTIONS)) {
            text(getString(R.string.transfer_result,backup.added,backup.matched,backup.notes,backup.missing,archiveCounts(backup)));
            if(backup.conflicts>0)text(getString(R.string.transfer_conflicts,backup.conflicts));
            for(LibraryTransfer.Item item:backup.items)if(item.target==null)text(item.name);
        }
        clearPreview();
        button(R.string.done,this::finish);
    }

    private CheckBox[] sectionChoices(int available,int selected) {
        CheckBox[] choices=new CheckBox[SECTIONS.length];
        for(int i=0;i<choices.length;i++) {
            if(!LibraryTransfer.has(available,SECTIONS[i]))continue;
            CheckBox check=choice();
            check.setText(LABELS[i]);
            check.setChecked(LibraryTransfer.has(selected,SECTIONS[i]));
            pane.addView(check);
            choices[i]=check;
        }
        return choices;
    }

    private int chosen(CheckBox[] checks) {
        int chosen=0;
        for(int i=0;i<checks.length;i++)if(checks[i]!=null && checks[i].isChecked())chosen|=SECTIONS[i];
        return chosen;
    }

    private CheckBox choice(){
        CheckBox box=new CheckBox(this);
        box.setMinHeight(dp(48));
        box.setTextSize(16);
        box.setPaddingRelative(dp(8),dp(8),0,dp(8));
        themedText(box,INK,Typeface.NORMAL);
        bindAppearance(box,a->box.setButtonTintList(new ColorStateList(
            new int[][]{{android.R.attr.state_checked},{}},new int[]{a.accent,a.muted})));
        return box;
    }

    private static boolean syncPage(int id){
        return id==R.string.sync_title||id==R.string.sync_options;
    }

    private void heading(int title) {
        // Preserve the settings position across option changes and local file scans.
        if(syncPage(page)&&(!syncPage(title)||page==title))cloudOffset=scroll.getScrollY();
        else if(page!=R.string.sync_hashing&&page!=R.string.catalog_storage)cloudOffset=0;
        page=title;
        pane.removeAllViews();
        scroll.scrollTo(0,0);
        if(syncPage(title)&&cloudOffset>0&&!CloudSync.active()){
            int offset=cloudOffset;
            scroll.post(()->{if(page==title)scroll.scrollTo(0,offset);});
        }
        bar.removeAllViews();
        TextView back=new TextView(this);
        back.setText("‹");
        back.setTextSize(32);
        back.setGravity(Gravity.CENTER);
        themedText(back,INK,Typeface.NORMAL);
        back.setContentDescription(getString(R.string.net_back));
        back.setOnClickListener(v->navigateBack());
        back.setVisibility(applying||title==R.string.transfer_working?View.GONE:View.VISIBLE);
        bindAppearance(back,a->back.setBackground(new RippleDrawable(ColorStateList.valueOf(a.pressed),null,null)));
        bar.addView(back,new LinearLayout.LayoutParams(dp(52),dp(56)));
        TextView heading=new TextView(this);
        heading.setText(title);heading.setTextSize(21);
        heading.setPaddingRelative(back.getVisibility()==View.GONE?dp(18):0,dp(6),dp(12),dp(6));
        themedText(heading,INK,Typeface.BOLD);
        if(Build.VERSION.SDK_INT>=28)heading.setAccessibilityHeading(true);
        bar.addView(heading,new LinearLayout.LayoutParams(0,-2,1));
    }

    private TextView text(String value) {
        TextView text=new TextView(this);
        text.setTextSize(16);
        text.setPadding(dp(4),dp(6),dp(4),dp(12));
        text.setText(value);
        themedText(text,MUTED,Typeface.NORMAL);
        pane.addView(text);
        return text;
    }

    private Button button(int label,Runnable action) {
        Button button=new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setMinHeight(dp(48));
        button.setTextSize(16);
        button.setBackgroundTintList(null);
        button.setStateListAnimator(null);
        boolean primary=label==R.string.sync_try_again||label==R.string.sync_connect||label==R.string.sync_now||label==R.string.sync_review||
            label==R.string.transfer_prepare||label==R.string.transfer_save||
            label==R.string.transfer_apply||label==R.string.done;
        button.setGravity((primary?Gravity.CENTER_HORIZONTAL:Gravity.START)|Gravity.CENTER_VERTICAL);
        bindAppearance(button,a->{
            GradientDrawable shape=new GradientDrawable();
            shape.setCornerRadius(dp(12));
            shape.setColor(primary?a.accent:android.graphics.Color.TRANSPARENT);
            button.setBackground(new RippleDrawable(ColorStateList.valueOf(a.pressed),shape,null));
            button.setTextColor(primary?a.paper:a.ink);
            button.setTypeface(a.typeface,primary?Typeface.BOLD:Typeface.NORMAL);
            button.setPaddingRelative(dp(primary?18:4),dp(7),dp(primary?18:4),dp(7));
        });
        if(action!=null)button.setOnClickListener(view->action.run());
        LinearLayout.LayoutParams box=new LinearLayout.LayoutParams(primary?-2:-1,-2);
        box.gravity=Gravity.END;
        box.topMargin=primary?dp(10):0;
        pane.addView(button,box);
        return button;
    }

    private void busy(int title,boolean cancelable) {
        heading(title);
        ProgressBar progress=new ProgressBar(this);
        bindAppearance(progress,a->progress.setIndeterminateTintList(ColorStateList.valueOf(a.accent)));
        pane.addView(progress,new LinearLayout.LayoutParams(-1,dp(52)));
        if(title==R.string.sync_running){
            int current=generation;
            TextView detail=text("");
            pane.postDelayed(new Runnable(){
                public void run(){
                    if(!live(current)||!syncing())return;
                    detail.setText(CloudSync.sending>0?CloudSync.progress(LibraryTransferActivity.this):"");
                    pane.postDelayed(this,500);
                }
            },500);
        }
        if(cancelable)button(android.R.string.cancel,()->{cancel();if(title==R.string.sync_hashing)cloud();else home();});
    }

    private <T> void work(Callable<T> action,Consumer<T> success) {
        int request=generation;
        job=worker.submit(()->{
            try {
                T result=action.call();
                runOnUiThread(()->{
                    if(!live(request)) {
                        if(result instanceof File)((File)result).delete();
                        if(result instanceof LibraryTransfer.Preview)((LibraryTransfer.Preview)result).close();
                        return;
                    }
                    success.accept(result);
                });
            } catch(Exception failure) {
                android.util.Log.w("pochitay","Book transfer failed",failure);
                runOnUiThread(()->{if(live(request))fail();});
            }
        });
    }

    private boolean live(int request) {return generation==request && !isDestroyed() && !isFinishing();}

    private void alert(int message) {
        dialog().setMessage(message).setPositiveButton(android.R.string.ok,null).show();
    }

    private void fail() {fail(R.string.transfer_failed);}

    private void fail(int message) {
        applying=false;
        home();
        alert(message);
    }

    private void clearPreview() {
        if(preview!=null)preview.close();
        preview=null;
        manual=null;
    }

    private void cancel() {
        generation++;
        if(job!=null)job.cancel(true);
    }

    // The API 33+ callback is registered in onCreate. Older Android calls this override.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed(){navigateBack();}

    private void navigateBack(){
        if(applying)return;
        if(page==R.string.sync_hashing){cancel();cloud();return;}
        if(page==R.string.sync_options){editingSync=false;cloud();return;}
        if(page==R.string.catalog_storage){cloud();return;}
        if(page==R.string.sync_title||page==R.string.sync_running){home();return;}
        if(page==R.string.transfer_ready){reviseExport();return;}
        if(initialSelection!=null&&page==R.string.transfer_create)finish();
        else if(page==R.string.transfer_create||page==R.string.transfer_restore)home();
        else finish();
    }

    @Override public void onDestroy() {
        cloudDownloads.cancel();
        cancel();
        worker.shutdownNow();
        clearPreview();
        if(exported!=null)exported.delete();
        super.onDestroy();
    }
}
