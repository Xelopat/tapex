package ru.readex.reader;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.CheckedTextView;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.Button;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class LibraryNotes {
    private static final Pattern KEY=Pattern.compile("bookmarks:position:([a-f0-9-]{36})(?::([\\s\\S]+))?");

    static final class Entry {
        final Book book;
        final String group,title,author,entry,note,quote,color,search;
        final Map<String,String> tags=new LinkedHashMap<>();
        final String labels;
        private String editionLabel;
        final JSONObject position,record;
        final int page;
        final boolean unlocated;

        Entry(Book book,String group,String entry,JSONObject value,String unknownTitle) throws JSONException {
            this.book=book;
            this.group=group;
            this.entry=entry;
            this.title=book!=null?book.displayTitle():value.optString("bookTitle",unknownTitle);
            this.author=book!=null?book.author:value.optString("bookAuthor","");
            this.note=value.optString("note","").trim();
            this.quote=value.optString("quote","").trim();
            this.color=value.optString("color","yellow");
            this.page=value.optInt("page",0);
            this.record=value;
            this.position=value.getJSONObject("position");
            this.unlocated=value.has("unlocated");
            JSONArray raw=value.optJSONArray("tags");
            if(raw!=null)for(int i=0;i<raw.length();i++){
                if(!(raw.opt(i) instanceof String))continue;
                String name=raw.optString(i).trim().replaceFirst("^#+","").trim().replaceAll("\\s+"," ");
                if(!name.isEmpty())tags.putIfAbsent(CatalogRules.normalize(name),name);
            }
            labels=tags.isEmpty()?"":"#"+String.join("  #",tags.values());
            this.search=CatalogRules.normalize(title+" "+author+" "+entry+" "+note+" "+quote+" "+labels);
        }

        String excerpt(){
            return note.isEmpty()?quote:quote.isEmpty()?note:note+"\n"+quote;
        }

        String caption(android.content.Context context){
            if(!quote.isEmpty()){
                String cited=context.getString(R.string.notes_quoted,quote);
                return note.isEmpty()?cited:note+"\n"+cited;
            }
            return note.isEmpty()?context.getString(R.string.notes_bookmark):note;
        }

        String location(android.content.Context context){
            if(unlocated)return context.getString(R.string.transfer_note_unlocated);
            return page>0?context.getString(R.string.notes_page,page):
                context.getString(R.string.notes_section,1+position.optInt("index",0));
        }

        String bookLabel(){
            if(editionLabel!=null)return editionLabel;
            String label=author.isEmpty()?title:title+" — "+author;
            return entry.isEmpty()?label:label+" — "+entry;
        }

        String target() throws JSONException {
            JSONObject target=new JSONObject().put("entry",entry);
            if(!unlocated)target.put("position",position);
            return target.toString();
        }
    }

    static List<Entry> read(JSONObject records,Map<String,Book> books,String unknownTitle) throws JSONException {
        List<Entry> result=new ArrayList<>();
        for(Iterator<String> keys=records.keys();keys.hasNext();){
            String key=keys.next();
            Matcher parsed=KEY.matcher(key);
            if(!parsed.matches())continue;
            Book book=books.get(parsed.group(1));
            String entry=parsed.group(2)==null?"":parsed.group(2);
            JSONArray notes=records.getJSONArray(key);
            for(int i=0;i<notes.length();i++)result.add(new Entry(book,key,entry,notes.getJSONObject(i),unknownTitle));
        }
        result.sort(Comparator.comparing((Entry note)->CatalogRules.normalize(note.bookLabel())).thenComparing(note->note.group));
        // Identical captions need the same qualifier in filters, rows and exports.
        for(int start=0;start<result.size();){
            int end=start;
            String title=CatalogRules.normalize(result.get(start).bookLabel());
            Map<String,Integer> editions=new LinkedHashMap<>();
            while(end<result.size()){
                Entry e=result.get(end);
                if(!title.equals(CatalogRules.normalize(e.bookLabel())))break;
                editions.putIfAbsent(e.group,editions.size()+1);
                end++;
            }
            if(editions.size()>1)for(int i=start;i<end;i++){
                Entry e=result.get(i);
                String file=e.book==null?"":new java.io.File(e.book.name).getName();
                e.editionLabel=editions.get(e.group)+"/"+editions.size()+", "+e.bookLabel()+
                    (file.isEmpty()||file.equals(e.title)?"":", "+file);
            }
            start=end;
        }
        return result;
    }

    static void show(LibraryActivity host,Consumer<Consumer<List<Entry>>> load,Consumer<Entry> opener,BiConsumer<List<Entry>,Boolean> export){
        LinearLayout content=new LinearLayout(host);
        content.setOrientation(LinearLayout.VERTICAL);
        LinearLayout tabs=new LinearLayout(host);
        tabs.setPadding(host.dp(14),host.dp(10),host.dp(14),host.dp(4));
        content.addView(tabs);
        List<Entry> entries=new ArrayList<>();
        LinearLayout form=new LinearLayout(host);
        int height=Math.max(180,Math.min(450,host.getResources().getConfiguration().screenHeightDp-210));
        content.addView(form,new LinearLayout.LayoutParams(-1,host.dp(height),1));
        AlertDialog dialog=host.dialog().setView(content).create();
        SwipeList.SelectionBar bar=new SwipeList.SelectionBar(host,content,tabs,dialog);
        Undo undo=new Undo(host);
        Vocabulary.Panel dictionaryPanel=Vocabulary.list(host,dialog,bar,undo);
        View words=dictionaryPanel.view;
        content.addView(words,new LinearLayout.LayoutParams(-1,host.dp(height),1));
        words.setVisibility(View.GONE);
        form.setOrientation(LinearLayout.VERTICAL);
        EditText search=new EditText(host);
        View tools=Vocabulary.searchBar(host,form,search,R.string.notes_search);
        tools.setVisibility(View.GONE);
        LinearLayout searchRow=new LinearLayout(host);
        searchRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        searchRow.setPadding(host.dp(18),0,host.dp(18),0);
        form.addView(searchRow);
        Map<String,String> groups=new LinkedHashMap<>();
        TextView bookButton=Vocabulary.action(host,R.string.notes_all_books);
        bookButton.setSingleLine(true);
        bookButton.setEllipsize(TextUtils.TruncateAt.END);
        bookButton.setMinHeight(host.dp(48));
        bookButton.setVisibility(View.GONE);
        android.graphics.drawable.Drawable arrow=host.getDrawable(R.drawable.card_dropdown).mutate();
        arrow.setTint(host.appearance.accent);
        bookButton.setCompoundDrawablesRelativeWithIntrinsicBounds(null,null,arrow,null);
        bookButton.setCompoundDrawablePadding(host.dp(6));
        searchRow.addView(bookButton,new LinearLayout.LayoutParams(0,-2,1));
        TextView tagButton=new TextView(host);
        tagButton.setVisibility(View.GONE);
        tagButton.setGravity(android.view.Gravity.CENTER);
        tagButton.setMaxLines(1);
        tagButton.setEllipsize(TextUtils.TruncateAt.END);
        tagButton.setMaxWidth(host.dp(118));
        tagButton.setMinHeight(host.dp(46));
        tagButton.setPadding(host.dp(8),0,host.dp(4),0);
        host.themedText(tagButton,Surface.GREEN,Typeface.BOLD);
        tagButton.setText(R.string.note_tags_button);
        searchRow.addView(tagButton,new LinearLayout.LayoutParams(-2,-2));
        FrameLayout results=new FrameLayout(host);
        form.addView(results,new LinearLayout.LayoutParams(-1,0,1));
        SwipeList<Entry> list=new SwipeList<>(host,bar);
        results.addView(list,new FrameLayout.LayoutParams(-1,-1));
        TextView empty=new TextView(host);
        empty.setGravity(android.view.Gravity.CENTER);
        empty.setLineSpacing(0,1.2f);
        empty.setPadding(host.dp(16),host.dp(24),host.dp(16),host.dp(16));
        host.themedText(empty,Surface.MUTED,Typeface.NORMAL);
        results.addView(empty,new FrameLayout.LayoutParams(-1,-2));
        list.setEmptyView(empty);
        NotesAdapter adapter=new NotesAdapter(host,entries,empty);
        list.setAdapter(adapter);
        bookButton.setOnClickListener(v->{
            List<String> keys=new ArrayList<>(groups.keySet());
            keys.add(0,"");
            String[] labels=new String[keys.size()];
            labels[0]=host.getString(R.string.notes_all_books);
            for(int i=1;i<keys.size();i++)labels[i]=groups.get(keys.get(i));
            host.dialog().setTitle(R.string.notes_choose_book)
                .setSingleChoiceItems(labels,keys.indexOf(adapter.group),(d,i)->{
                    adapter.group=keys.get(i);
                    bookButton.setText(labels[i]);
                    adapter.filter(search.getText().toString());
                    list.setSelection(0);
                    d.dismiss();
                }).setNegativeButton(R.string.cancel,null).show();
        });
        Map<String,String> tags=new LinkedHashMap<>();
        tagButton.setOnClickListener(v->{
            if(!adapter.tag.isEmpty()){
                adapter.tag="";
                tagButton.setText(R.string.note_tags_button);
                adapter.filter(search.getText().toString());
                list.setSelection(0);
                return;
            }
            List<String> keys=new ArrayList<>(tags.keySet());
            keys.sort(String::compareTo);
            String[] labels=new String[keys.size()];
            for(int i=0;i<labels.length;i++)labels[i]=tags.get(keys.get(i));
            host.dialog().setTitle(R.string.note_tags)
                .setItems(labels,(d,i)->{
                    adapter.tag=keys.get(i);
                    tagButton.setText(host.getString(R.string.tag_remove,labels[i]));
                    adapter.filter(search.getText().toString());
                    list.setSelection(0);
                }).setNegativeButton(R.string.cancel,null).show();
        });
        search.addTextChangedListener(new android.text.TextWatcher(){
            @Override public void beforeTextChanged(CharSequence value,int start,int count,int after){}
            @Override public void onTextChanged(CharSequence value,int start,int before,int count){adapter.filter(value.toString());}
            @Override public void afterTextChanged(android.text.Editable value){}
        });
        form.setFocusableInTouchMode(true);
        form.requestFocus();
        android.widget.ImageButton more=new android.widget.ImageButton(host,null,android.R.attr.borderlessButtonStyle);
        more.setImageResource(R.drawable.library_more);
        more.setContentDescription(host.getString(R.string.text_selection_more));
        more.setTooltipText(more.getContentDescription());
        host.bindAppearance(more,a->more.setColorFilter(a.accent));
        Button done=footerButton(host,R.string.done);
        done.setOnClickListener(v->dialog.dismiss());
        done.setPaddingRelative(host.dp(16),host.dp(6),host.dp(18),host.dp(6));
        LinearLayout bottom=new LinearLayout(host);
        bottom.setGravity(android.view.Gravity.END);
        bottom.addView(undo.row,new LinearLayout.LayoutParams(0,-2,1));
        bottom.addView(done);
        content.addView(bottom);
        dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        dialog.show();
        int[] titles={R.string.library_notes,R.string.dictionary};
        android.content.SharedPreferences prefs=host.getSharedPreferences("collection-view",0);
        boolean[] requested={false};
        int[] revision={0};
        Runnable refresh=()->{
            int request=++revision[0];
            load.accept(notes->{
                if(request!=revision[0]||!content.isAttachedToWindow())return;
                entries.clear();
                entries.addAll(notes);
                tags.clear();
                groups.clear();
                for(Entry item:entries){
                    item.tags.forEach(tags::putIfAbsent);
                    groups.putIfAbsent(item.group,item.bookLabel());
                }
                if(!groups.containsKey(adapter.group))adapter.group="";
                if(!tags.containsKey(adapter.tag))adapter.tag="";
                bookButton.setText(groups.size()==1?groups.values().iterator().next():
                    groups.getOrDefault(adapter.group,host.getString(R.string.notes_all_books)));
                bookButton.setCompoundDrawablesRelativeWithIntrinsicBounds(null,null,groups.size()>1?arrow:null,null);
                bookButton.setClickable(groups.size()>1);
                bookButton.setFocusable(groups.size()>1);
                bookButton.setMaxLines(2);
                bookButton.setHorizontallyScrolling(false);
                tagButton.setText(adapter.tag.isEmpty()?host.getString(R.string.note_tags_button):
                    host.getString(R.string.tag_remove,tags.get(adapter.tag)));
                tagButton.setVisibility(tags.isEmpty()?View.GONE:View.VISIBLE);
                bookButton.setVisibility(groups.isEmpty()?View.GONE:View.VISIBLE);
                tools.setVisibility(entries.isEmpty()?View.GONE:View.VISIBLE);
                adapter.filter(search.getText().toString());
            });
        };
        BiConsumer<List<Entry>,String> edit=(selected,labels)->{
            list.setEnabled(false);
            list.finishSelection();
            ReadingBackup.editNotes(host.getApplicationContext(),selected,labels,result->{
                boolean saved=labels==null?result!=null&&result.startsWith("["):"true".equals(result);
                if(saved)CloudSyncJob.enqueue(host.getApplicationContext());
                if(host.isDestroyed()||!content.isAttachedToWindow())return;
                list.setEnabled(true);
                if(!saved){failed(host);refresh.run();return;}
                if(labels==null)undo.offer(selected.size(),()->{
                    list.finishSelection();
                    list.setEnabled(false);
                    ReadingBackup.restoreNotes(host.getApplicationContext(),result,restored->{
                        boolean ok="true".equals(restored);
                        if(ok)CloudSyncJob.enqueue(host.getApplicationContext());
                        if(host.isDestroyed()||!content.isAttachedToWindow())return;
                        list.setEnabled(true);
                        if(!ok)failed(host);
                        refresh.run();
                    });
                });
                refresh.run();
            });
        };
        list.extraActions(selected->askTags(host,text->edit.accept(selected,text)),
            selected->askFormat(host,markdown->export.accept(selected,markdown)));

        Consumer<Boolean> select=dictionary->{
            form.setVisibility(dictionary?View.GONE:View.VISIBLE);
            words.setVisibility(dictionary?View.VISIBLE:View.GONE);
            (dictionary?words:form).requestFocus();
            for(int i=0;i<titles.length;i++){
                TextView tab=(TextView)tabs.getChildAt(i);
                boolean active=dictionary==(i==1);
                tab.setSelected(active);
                GradientDrawable bg=new GradientDrawable();
                bg.setCornerRadius(host.dp(12));
                bg.setColor(active?host.appearance.control:0);
                tab.setBackground(bg);
                tab.setTextColor(active?host.appearance.accent:host.appearance.ink);
            }
            if(!dictionary&&!requested[0]){
                requested[0]=true;
                empty.setText(R.string.notes_empty);
                refresh.run();
            }
        };
        for(int title:titles){
            TextView tab=new TextView(host);
            tab.setGravity(android.view.Gravity.CENTER);
            tab.setText(title);
            tab.setMinHeight(host.dp(48));
            tab.setTextSize(15);
            host.bindAppearance(tab,a->{
                tab.setTypeface(a.typeface,Typeface.BOLD);
                tab.setTextColor(tab.isSelected()?a.accent:a.ink);
            });
            boolean dictionary=title==R.string.dictionary;
            tab.setOnClickListener(v->{
                prefs.edit().putBoolean("words",dictionary).apply();
                select.accept(dictionary);
            });
            tabs.addView(tab,new LinearLayout.LayoutParams(0,-2,1f));
        }
        tabs.addView(more,host.dp(48),host.dp(48));
        select.accept(prefs.getBoolean("words",false));
        more.setOnClickListener(v->{
            android.widget.PopupMenu menu=new android.widget.PopupMenu(host.menuContext(),more);
            if(words.getVisibility()==View.VISIBLE){
                menu.getMenu().add(R.string.sort).setOnMenuItemClickListener(i->{dictionaryPanel.chooseSort.run();return true;});
                menu.getMenu().add(R.string.offline_packs_short).setOnMenuItemClickListener(i->{DictionaryPacks.show(host);return true;});
                menu.getMenu().add(R.string.dictionary_language).setOnMenuItemClickListener(i->{Vocabulary.chooseLanguage(host);return true;});
            }else{
                menu.getMenu().add(R.string.notes_export_title).setEnabled(adapter.getCount()>0).setOnMenuItemClickListener(i->{
                    chooseExport(host,new ArrayList<>(adapter.visible),export);
                    return true;
                });
            }
            menu.getMenu().add(R.string.help).setOnMenuItemClickListener(i->{
                host.dialog().setMessage(R.string.delete_swipe).setPositiveButton(R.string.done,null).show();return true;
            });
            menu.show();
        });
        list.actions(adapter::getItem,note->{
            if(note.book!=null){dialog.dismiss();opener.accept(note);}
        },selected->{
            Entry first=selected.get(0);
            AlertDialog.Builder confirm=host.dialog();
            if(selected.size()==1)confirm.setTitle(R.string.remove_library_note)
                .setMessage(first.caption(host)+"\n"+first.bookLabel());
            else confirm.setMessage(host.getString(R.string.delete_selected_entries,selected.size()));
            confirm
                .setNegativeButton(R.string.cancel,null)
                .setPositiveButton(R.string.delete,(d,i)->edit.accept(selected,null)).show();
        });
    }

    static void failed(Surface host){
        android.widget.Toast.makeText(host,R.string.collection_changed,android.widget.Toast.LENGTH_LONG).show();
    }

    static final class Undo {
        final LinearLayout row;
        private final Surface host;
        private final TextView message;
        private final Button undo;
        private final Runnable clear=()->hide();
        Undo(Surface host){
            this.host=host;
            row=new LinearLayout(host);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setPaddingRelative(host.dp(16),0,0,0);
            message=new TextView(host);
            message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            host.themedText(message,Surface.INK,Typeface.NORMAL);
            row.addView(message,new LinearLayout.LayoutParams(0,-2,1));
            undo=footerButton(host,R.string.collection_undo);
            row.addView(undo);
            hide();
        }
        void hide(){
            row.removeCallbacks(clear);
            row.setVisibility(View.GONE);
            undo.setOnClickListener(null);
        }
        void offer(int count,Runnable restore){
            hide();
            message.setText(host.getString(R.string.collection_deleted,count));
            row.setVisibility(View.VISIBLE);
            undo.setOnClickListener(v->{hide();restore.run();});
            int timeout=7000;
            if(android.os.Build.VERSION.SDK_INT>=29){
                android.view.accessibility.AccessibilityManager manager=host.getSystemService(android.view.accessibility.AccessibilityManager.class);
                if(manager!=null)timeout=manager.getRecommendedTimeoutMillis(timeout,
                    android.view.accessibility.AccessibilityManager.FLAG_CONTENT_TEXT|
                    android.view.accessibility.AccessibilityManager.FLAG_CONTENT_CONTROLS);
            }
            row.postDelayed(clear,timeout);
        }
    }

    static void askFormat(Surface host,Consumer<Boolean> export){
        String[] formats={host.getString(R.string.format_markdown),host.getString(R.string.format_txt)};
        host.dialog().setTitle(R.string.batch_export).setItems(formats,(d,i)->export.accept(i==0))
            .setNegativeButton(R.string.cancel,null).show();
    }

    static void askTags(Surface host,Consumer<String> apply){
        editTags(host,null,apply);
    }
    static void editTags(Surface host,String current,Consumer<String> apply){
        EditText input=new EditText(host);
        if(current!=null)input.setText(current);
        input.setHint(R.string.batch_tags_hint);
        input.setSingleLine();
        host.themedText(input,Surface.INK,Typeface.NORMAL);
        FrameLayout form=new FrameLayout(host);
        form.setPadding(host.dp(20),host.dp(8),host.dp(20),0);
        form.addView(input);
        AlertDialog dialog=host.dialog().setTitle(current==null?R.string.batch_tags:R.string.note_tags).setView(form)
            .setNegativeButton(R.string.cancel,null).setPositiveButton(R.string.save,null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String tags=input.getText().toString();
            if(current==null&&tags.matches("[\\s,;#]*")){input.setError(host.getString(R.string.batch_tags_hint));return;}
            dialog.dismiss();
            apply.accept(tags);
        });
    }

    private static void addFooter(Surface host,LinearLayout content,Button secondary,Button primary){
        LinearLayout footer=new LinearLayout(host);
        footer.setGravity(android.view.Gravity.CENTER_VERTICAL|android.view.Gravity.END);
        footer.setPadding(0,host.dp(4),0,host.dp(4));
        secondary.setGravity(android.view.Gravity.CENTER_VERTICAL|android.view.Gravity.START);
        footer.addView(secondary,new LinearLayout.LayoutParams(0,-2,1));
        footer.addView(primary,new LinearLayout.LayoutParams(-2,-2));
        content.addView(footer,-1,-2);
    }

    private static Button footerButton(Surface host,int label){
        Button button=new Button(host,null,android.R.attr.borderlessButtonStyle);
        button.setAllCaps(false);
        button.setText(label);
        button.setMinHeight(host.dp(48));
        button.setPaddingRelative(host.dp(10),host.dp(6),host.dp(10),host.dp(6));
        button.setSingleLine(false);
        host.bindAppearance(button,a->{
            button.setTypeface(a.typeface);
            button.setTextColor(new android.content.res.ColorStateList(
                new int[][]{new int[]{android.R.attr.state_enabled},new int[0]},
                new int[]{a.ink,a.muted}));
        });
        return button;
    }

    private static void chooseExport(Surface host,List<Entry> entries,BiConsumer<List<Entry>,Boolean> export){
        LinearLayout form=new LinearLayout(host);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(host.dp(16),0,host.dp(16),0);
        RadioGroup formats=new RadioGroup(host);
        formats.setOrientation(LinearLayout.HORIZONTAL);
        RadioButton markdown=new RadioButton(host),plain=new RadioButton(host);
        markdown.setId(View.generateViewId());
        plain.setId(View.generateViewId());
        markdown.setText(R.string.format_markdown);
        plain.setText(R.string.format_txt);
        formats.addView(markdown);
        formats.addView(plain);
        for(RadioButton option:new RadioButton[]{markdown,plain}){
            option.setMinHeight(host.dp(48));
            option.setPaddingRelative(host.dp(6),0,host.dp(14),0);
            option.setButtonTintList(android.content.res.ColorStateList.valueOf(host.appearance.accent));
        }
        formats.check(markdown.getId());
        form.addView(formats);
        LinearLayout bar=new LinearLayout(host);
        bar.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView count=new TextView(host);
        host.themedText(count,Surface.INK,Typeface.NORMAL);
        bar.addView(count,new LinearLayout.LayoutParams(0,-2,1));
        Button all=new Button(host,null,android.R.attr.borderlessButtonStyle);
        all.setAllCaps(false);
        bar.addView(all);
        form.addView(bar);
        ListView list=new ListView(host);
        form.addView(list,new LinearLayout.LayoutParams(-1,-2,1));
        ExportAdapter adapter=new ExportAdapter(host,entries);
        list.setAdapter(adapter);
        AlertDialog dialog=host.dialog().setTitle(R.string.notes_export_title).setView(form).create();
        Button cancel=footerButton(host,R.string.cancel);
        Button save=footerButton(host,R.string.save);
        addFooter(host,form,cancel,save);
        cancel.setOnClickListener(v->dialog.dismiss());
        save.setOnClickListener(v->{
            List<Entry> selected=new ArrayList<>(entries);
            selected.retainAll(adapter.selected);
            if(selected.isEmpty())return;
            dialog.dismiss();
            export.accept(selected,markdown.isChecked());
        });
        dialog.show();
        Runnable refresh=()->{
            int n=adapter.selected.size();
            String description=host.getString(R.string.notes_selected,n,entries.size());
            count.setContentDescription(description);
            count.setText(host.getResources().getConfiguration().fontScale>1.5f?n+" / "+entries.size():description);
            all.setText(n==entries.size()?R.string.unselect_all:R.string.select_all);
            save.setEnabled(n>0);
            adapter.notifyDataSetChanged();
        };
        all.setOnClickListener(v->{adapter.toggle(entries);refresh.run();});
        list.setOnItemClickListener((parent,view,index,id)->{adapter.toggle(adapter.getItem(index));refresh.run();});
        refresh.run();
    }

    private static final class ExportAdapter extends BaseAdapter {
        final Set<Entry> selected=new HashSet<>();
        final List<List<Entry>> rows=new ArrayList<>();
        final Set<Integer> headers=new HashSet<>();
        final Surface host;

        ExportAdapter(Surface host,List<Entry> entries){
            this.host=host;
            selected.addAll(entries);
            Map<String,List<Entry>> groups=new LinkedHashMap<>();
            for(Entry entry:entries)groups.computeIfAbsent(entry.group,k->new ArrayList<>()).add(entry);
            for(List<Entry> group:groups.values()){
                headers.add(rows.size());
                rows.add(group);
                for(Entry note:group)rows.add(java.util.Collections.singletonList(note));
            }
        }
        void toggle(List<Entry> items){
            if(selected.containsAll(items))selected.removeAll(items);else selected.addAll(items);
        }
        @Override public int getCount(){return rows.size();}
        @Override public int getViewTypeCount(){return 2;}
        @Override public int getItemViewType(int index){return headers.contains(index)?0:1;}
        @Override public List<Entry> getItem(int position){return rows.get(position);}
        @Override public long getItemId(int position){return position;}
        @Override public View getView(int index,View converted,ViewGroup parent){
            boolean header=headers.contains(index);
            List<Entry> group=getItem(index);
            Entry entry=group.get(0);
            CheckedTextView row=converted instanceof CheckedTextView?(CheckedTextView)converted:new CheckedTextView(host);
            boolean checked=selected.containsAll(group);
            row.setCheckMarkDrawable(checked?R.drawable.library_checked:R.drawable.library_unchecked);
            row.setCheckMarkTintList(android.content.res.ColorStateList.valueOf(host.appearance.accent));
            row.setChecked(checked);
            row.setMaxLines(header?2:4);
            row.setEllipsize(TextUtils.TruncateAt.END);
            row.setMinHeight(host.dp(48));
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setPaddingRelative(host.dp(header?0:18),host.dp(8),host.dp(6),host.dp(8));
            row.setTextSize(header?16:15);
            if(converted==null)host.themedText(row,header?Surface.GREEN:Surface.INK,header?Typeface.BOLD:Typeface.NORMAL);
            if(header){
                int n=0;
                for(Entry note:group)if(selected.contains(note))n++;
                row.setText(host.getString(R.string.pair_dot,host.getString(R.string.number_ratio,n,group.size()),entry.bookLabel()));
            }else{
                String caption=host.getString(R.string.pair_dot,entry.caption(host),entry.location(host)).trim();
                row.setText(entry.tags.isEmpty()?caption:host.getString(R.string.two_lines,caption,entry.labels));
            }
            return row;
        }
    }

    private static final class NotesAdapter extends BaseAdapter {
        private final Surface host;
        private final List<Entry> all,visible=new ArrayList<>();
        private final TextView empty;
        private String tag="",group="";
        private boolean singleBook;

        NotesAdapter(Surface host,List<Entry> all,TextView empty){
            this.host=host;this.all=all;this.empty=empty;
            filter("");
        }
        void filter(String query){
            String[] words=CatalogRules.normalize(query).split("\\s+");
            visible.clear();
            singleBook=!all.isEmpty();
            for(Entry entry:all){
                if(!entry.group.equals(all.get(0).group))singleBook=false;
                if(!group.isEmpty()&&!entry.group.equals(group))continue;
                if(!tag.isEmpty()&&!entry.tags.containsKey(tag))continue;
                boolean matches=true;
                for(String word:words)if(!entry.search.contains(word)){matches=false;break;}
                if(matches)visible.add(entry);
            }
            empty.setText(all.isEmpty()?R.string.notes_empty:R.string.notes_no_results);
            notifyDataSetChanged();
        }
        @Override public int getCount(){return visible.size();}
        @Override public Entry getItem(int position){return visible.get(position);}
        @Override public long getItemId(int position){return position;}
        @Override public View getView(int index,View converted,ViewGroup parent){
            Row row=converted instanceof Row?(Row)converted:new Row(host);
            row.bind(getItem(index),singleBook||!group.isEmpty());
            return row;
        }
    }

    private static final class Row extends LinearLayout {
        private final TextView content,excerpt,book,labels;
        private final android.widget.ImageView marker;
        private final int ink;

        Row(Surface host){
            super(host);
            setPadding(host.dp(18),host.dp(8),host.dp(18),host.dp(8));
            ink=host.appearance.ink;
            marker=new android.widget.ImageView(host);
            LinearLayout.LayoutParams mark=new LinearLayout.LayoutParams(host.dp(22),host.dp(22));
            mark.setMarginEnd(host.dp(8));
            addView(marker,mark);
            LinearLayout lines=new LinearLayout(host);
            lines.setOrientation(VERTICAL);
            addView(lines,new LinearLayout.LayoutParams(0,-2,1));
            content=new TextView(host);
            content.setMaxLines(5);
            content.setEllipsize(TextUtils.TruncateAt.END);
            content.setTextSize(15);
            host.themedText(content,Surface.INK,Typeface.NORMAL);
            lines.addView(content);
            excerpt=new TextView(host);
            excerpt.setMaxLines(2);
            excerpt.setEllipsize(TextUtils.TruncateAt.END);
            excerpt.setTextSize(14);
            host.themedText(excerpt,Surface.MUTED,Typeface.NORMAL);
            lines.addView(excerpt);
            labels=new TextView(host);
            labels.setSingleLine(true);
            labels.setEllipsize(TextUtils.TruncateAt.END);
            labels.setTextSize(13);
            host.themedText(labels,Surface.GREEN,Typeface.NORMAL);
            lines.addView(labels);
            book=new TextView(host);
            book.setMaxLines(2);
            book.setEllipsize(TextUtils.TruncateAt.END);
            book.setTextSize(13);
            host.themedText(book,Surface.MUTED,Typeface.NORMAL);
            lines.addView(book);
        }

        void bind(Entry value,boolean titleInHeader){
            boolean comment=!value.note.isEmpty(),cited=!value.quote.isEmpty();
            marker.setImageResource(comment?R.drawable.selection_note:
                cited?R.drawable.selection_bookmark:R.drawable.library_bookmark);
            marker.setContentDescription(getContext().getText(comment?R.string.note_kind_comment:
                cited?R.string.note_kind_quote:R.string.notes_bookmark));
            marker.setColorFilter(androidx.core.graphics.ColorUtils.blendARGB(noteColor(value.color),ink,.30f));
            content.setMaxLines(comment&&cited?3:5);
            content.setText(comment?value.note:value.caption(getContext()));
            excerpt.setVisibility(comment&&cited?VISIBLE:GONE);
            if(comment&&cited)excerpt.setText(getContext().getString(R.string.notes_quoted,value.quote));
            labels.setText(value.labels);
            labels.setVisibility(value.tags.isEmpty()?GONE:VISIBLE);
            String detail=value.location(getContext());
            if(!titleInHeader)detail+=", "+value.bookLabel();
            if(value.book==null)detail=getContext().getString(R.string.notes_book_unavailable)+", "+detail;
            book.setText(detail);
        }
    }

    private static int noteColor(String color){
        switch(color){
            case "green":return 0xff56a65d;
            case "blue":return 0xff49a6d3;
            case "pink":return 0xffdc7195;
            case "purple":return 0xffa584de;
            default:return 0xffe8a226;
        }
    }

    static String plainText(List<Entry> notes,String title){return exportText(notes,title,false,null);}
    static String markdown(List<Entry> notes,String title){return exportText(notes,title,true,null);}

    static String exportText(List<Entry> notes,String title,boolean markdown,android.content.Context context){
        StringBuilder text=new StringBuilder(markdown?"# "+escape(title):title).append("\n\n");
        String group=null;
        String line=markdown?"\n\n":"\n";
        for(Entry note:notes){
            if(!note.group.equals(group)){
                String book=note.bookLabel().replace('\n',' ').replace('\r',' ');
                text.append(markdown?"## "+escape(book):book).append("\n\n");
                group=note.group;
            }
            if(note.note.isEmpty()&&note.quote.isEmpty()){
                String mark=context==null?"Bookmark "+note.page:note.caption(context)+", "+note.location(context);
                text.append(markdown?escape(mark):mark).append(line);
            }
            if(!note.quote.isEmpty())text.append(markdown?"> "+escape(note.quote).replace("\n","\n> "):"“"+note.quote+"”").append(line);
            if(!note.note.isEmpty())text.append(markdown?escape(note.note):note.note).append(line);
            if(!note.tags.isEmpty())text.append(markdown?escape(note.labels):note.labels).append(line);
            if(!markdown)text.append('\n');
        }
        return text.toString();
    }

    static String escape(String text){
        String input=text.replace("\r\n","\n").replace('\r','\n');
        StringBuilder plain=new StringBuilder(input.length());
        for(int i=0;i<input.length();i++){
            char character=input.charAt(i);
            switch(character){
                case '&':plain.append("&amp;");break;
                case '<':plain.append("&lt;");break;
                case '>':plain.append("&gt;");break;
                default:
                    if("\\`*_{}[]#!|+-".indexOf(character)>=0)plain.append('\\');
                    plain.append(character);
            }
        }
        return plain.toString();
    }
}
