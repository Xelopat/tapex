package ru.readex.reader;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;
import ru.readex.reader.LibraryActivity.StatusFilter;
import ru.readex.reader.SmartShelves.Rule;

/** The editor is opened on demand, so a plain library never builds filter options. */
final class SmartShelfDialog {
    private final Surface host;
    private final SmartShelves store;
    private final LibraryFolders folders;
    private final Collection<Book> books;
    private final LinearLayout form,extra;
    private final EditText name,query,author,series;
    private final CheckBox pinned;
    private final Rule original;
    private StatusFilter status;
    private String format,folder;
    private int days;
    private Runnable refresh;

    SmartShelfDialog(Surface host,SmartShelves store,LibraryFolders folders,Collection<Book> books,Rule original,
                     String search,StatusFilter filter){
        this.host=host;
        this.store=store;
        this.folders=folders;
        this.books=books;
        this.original=original;
        status=original==null?filter:original.status;
        format=original==null?"":original.format;
        folder=original==null?"":original.folder;
        days=original==null?0:original.days;
        form=column();
        form.setFocusableInTouchMode(true);
        form.setPadding(host.dp(20),host.dp(4),host.dp(20),0);
        name=field(form,R.string.smart_name,original==null?"":original.name);
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(80)});
        query=field(form,R.string.smart_query,original==null?search:original.query);
        TextView state=choice(form,R.string.smart_status,host.getString(status.label));
        state.setOnClickListener(v->{
            StatusFilter[] options=StatusFilter.values();
            String[] labels=new String[options.length];
            for(int i=0;i<options.length;i++)labels[i]=host.getString(options[i].label);
            pick(R.string.smart_status,labels,status.ordinal(),i->{
                status=options[i];state.setText(status.label);
            });
        });
        TextView more=new TextView(host);
        host.themedText(more,Surface.GREEN,Typeface.BOLD);
        more.setGravity(Gravity.CENTER_VERTICAL);
        more.setMinHeight(host.dp(48));
        form.addView(more);
        extra=column();
        form.addView(extra);
        author=field(extra,R.string.author,original==null?"":original.author);
        series=field(extra,R.string.series,original==null?"":original.series);
        TextView type=choice(extra,R.string.smart_format,format);
        type.setOnClickListener(v->{
            List<String> options=new ArrayList<>(Book.FORMATS);
            Collections.sort(options);
            options.replaceAll(s->s.toUpperCase(Locale.ROOT));
            options.add(0,"");
            pickText(type,R.string.smart_format,options,format,s->format=s);
        });
        TextView added=choice(extra,R.string.smart_added,period(days));
        added.setOnClickListener(v->{
            List<Integer> periods=Arrays.asList(0,1,7,30,90);
            String[] labels=new String[periods.size()];
            for(int i=0;i<labels.length;i++)labels[i]=period(periods.get(i));
            pick(R.string.smart_added,labels,periods.indexOf(days),i->{
                days=periods.get(i);added.setText(period(days));
            });
        });
        TextView location=choice(extra,R.string.smart_folder,folders.title(folder));
        location.setOnClickListener(v->{
            Set<String> paths=new HashSet<>();
            for(Book book:books){
                String path=folders.route(book);
                while(!path.isEmpty()&&paths.add(path))path=LibraryFolders.up(path);
            }
            if(!folder.isEmpty())paths.add(folder);
            List<String> options=new ArrayList<>(paths);
            options.sort(Comparator.comparing(folders::title,String.CASE_INSENSITIVE_ORDER));
            options.add(0,"");
            pickText(location,R.string.smart_folder,options,folder,s->folder=s);
        });
        boolean expanded=original!=null&&original.hasExtras();
        toggle(more,expanded);
        more.setOnClickListener(v->toggle(more,extra.getVisibility()!=View.VISIBLE));
        pinned=new CheckBox(host);
        pinned.setText(R.string.smart_pin);
        pinned.setMinHeight(host.dp(48));
        host.themedText(pinned,Surface.INK,Typeface.NORMAL);
        pinned.setButtonTintList(android.content.res.ColorStateList.valueOf(host.appearance.accent));
        pinned.setChecked(original==null||original.pinned);
        form.addView(pinned);
    }

    private LinearLayout column(){
        LinearLayout layout=new LinearLayout(host);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }
    private void toggle(TextView more,boolean expand){
        extra.setVisibility(expand?View.VISIBLE:View.GONE);
        more.setText(expand?R.string.smart_less:R.string.smart_more);
    }
    private EditText field(LinearLayout parent,int hint,String value){
        EditText text=new EditText(host);
        host.themedText(text,Surface.INK,Typeface.NORMAL);
        text.setTextSize(16);
        text.setSingleLine();
        text.setHint(hint);
        text.setContentDescription(host.getString(hint));
        text.setText(value);
        text.setMinHeight(host.dp(50));
        text.setBackgroundTintList(android.content.res.ColorStateList.valueOf(host.appearance.line));
        parent.addView(text);
        return text;
    }
    private TextView choice(LinearLayout parent,int title,String value){
        LinearLayout line=new LinearLayout(host);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setMinimumHeight(host.dp(48));
        TextView key=new TextView(host),label=new TextView(host);
        host.themedText(key,Surface.MUTED,Typeface.NORMAL);
        host.themedText(label,Surface.INK,Typeface.NORMAL);
        key.setText(title);
        label.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
        label.setTextSize(15);
        label.setText(value.isEmpty()?host.getString(R.string.smart_any):value);
        label.setMinHeight(host.dp(48));
        label.setMaxLines(2);
        label.setEllipsize(android.text.TextUtils.TruncateAt.START);
        android.graphics.drawable.Drawable arrow=host.getDrawable(R.drawable.library_disclosure).mutate();
        arrow.setTint(host.appearance.muted);
        label.setCompoundDrawablesRelativeWithIntrinsicBounds(null,null,arrow,null);
        label.setCompoundDrawablePadding(host.dp(4));
        line.addView(key,new LinearLayout.LayoutParams(0,-2,.38f));
        line.addView(label,new LinearLayout.LayoutParams(0,-2,.62f));
        line.setOnClickListener(v->label.performClick());
        parent.addView(line);
        return label;
    }
    private String period(int n){
        return n==0?host.getString(R.string.smart_any):n==1?host.getString(R.string.smart_day):host.getResources().getQuantityString(R.plurals.smart_days,n,n);
    }
    private void pick(int title,String[] labels,int checked,Consumer<Integer> choose){
        host.dialog().setTitle(title).setSingleChoiceItems(labels,checked,(d,i)->{
            d.dismiss();choose.accept(i);refresh.run();
        }).setNegativeButton(R.string.cancel,null).show();
    }
    private void pickText(TextView view,int title,List<String> items,String current,Consumer<String> choose){
        String[] labels=items.toArray(new String[0]);
        labels[0]=host.getString(R.string.smart_any);
        if(title==R.string.smart_folder)for(int i=1;i<labels.length;i++)labels[i]=folders.title(items.get(i));
        pick(title,labels,items.indexOf(current),i->{view.setText(labels[i]);choose.accept(items.get(i));});
    }

    private Rule draft(){
        return new Rule(original==null?null:original.key,name.getText().toString(),query.getText().toString(),
            status,author.getText().toString(),series.getText().toString(),format,folder,days,pinned.isChecked());
    }

    void show(ToIntFunction<Rule> count,Consumer<Rule> saved){
        LinearLayout body=column();
        ScrollView scroll=new ScrollView(host);
        scroll.addView(form);
        body.addView(scroll,new LinearLayout.LayoutParams(-1,-2,1));
        TextView matches=new TextView(host);
        host.themedText(matches,Surface.MUTED,Typeface.NORMAL);
        matches.setPadding(host.dp(24),host.dp(4),host.dp(24),host.dp(4));
        matches.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        body.addView(matches);
        refresh=()->{
            Rule rule=draft();
            if(!rule.hasConditions()){matches.setText(R.string.smart_need_condition);return;}
            int n=count.applyAsInt(rule);
            matches.setText(n==0?host.getString(R.string.smart_empty):host.getString(R.string.matches_count,n));
        };
        android.text.TextWatcher watcher=new android.text.TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int before,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int after){}
            public void afterTextChanged(android.text.Editable s){
                matches.removeCallbacks(refresh);
                matches.postDelayed(refresh,180);
            }
        };
        for(EditText field:new EditText[]{query,author,series})field.addTextChangedListener(watcher);
        refresh.run();
        AlertDialog.Builder builder=host.dialog().setTitle(original==null?R.string.smart_create:R.string.smart_edit)
            .setView(body).setPositiveButton(R.string.save,null).setNegativeButton(R.string.cancel,null);
        if(original!=null)builder.setNeutralButton(R.string.delete,null);
        AlertDialog dialog=builder.create();
        dialog.setOnDismissListener(d->matches.removeCallbacks(refresh));
        form.requestFocus();
        host.showBottomDialog(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            Rule rule=draft();
            if(rule.name.isEmpty()||store.duplicate(rule.key,rule.name)){
                name.requestFocus();
                name.setError(host.getString(rule.name.isEmpty()?R.string.smart_name:R.string.smart_duplicate));
                return;
            }
            if(!rule.hasConditions()){
                query.requestFocus();
                query.setError(host.getString(R.string.smart_need_condition));
                return;
            }
            store.save(rule);
            dialog.dismiss();
            saved.accept(rule);
        });
        if(original!=null)dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->
            confirmDelete(host,store,original,()->{dialog.dismiss();saved.accept(null);}));
    }

    static void confirmDelete(Surface host,SmartShelves store,Rule rule,Runnable removed){
        host.dialog().setMessage(host.getString(R.string.smart_delete,rule.name))
            .setNegativeButton(R.string.cancel,null)
            .setPositiveButton(R.string.delete,(d,i)->{
                store.remove(rule.key);
                removed.run();
            }).show();
    }
}
