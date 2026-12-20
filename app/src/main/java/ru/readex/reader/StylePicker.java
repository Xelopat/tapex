package ru.readex.reader;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONObject;

/** One entry point for named snapshots and the current book's override. */
final class StylePicker {
    private final Surface host;
    private final ReadingStyles styles;
    private final String key;
    private final JSONObject settings;
    private final Runnable changed;
    private LinearLayout body;

    StylePicker(Surface host,ReadingStyles styles,String key,JSONObject settings,Runnable changed){
        this.host=host;
        this.styles=styles;
        this.key=key;
        this.settings=settings;
        this.changed=changed;
    }

    private TextView label(String name,int size,int color,boolean bold){
        TextView t=new TextView(host);
        host.themedText(t,color,bold?Typeface.BOLD:Typeface.NORMAL);
        t.setTextSize(size);
        t.setText(name);
        t.setGravity(Gravity.CENTER_VERTICAL);
        return t;
    }
    private LinearLayout line(LinearLayout parent){
        LinearLayout row=new LinearLayout(host);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(host.dp(50));
        parent.addView(row,-1,-2);
        return row;
    }
    private void action(View view,Runnable click){
        android.util.TypedValue value=new android.util.TypedValue();
        host.getTheme().resolveAttribute(android.R.attr.selectableItemBackground,value,true);
        view.setBackgroundResource(value.resourceId);
        view.setFocusable(true);
        view.setOnClickListener(v->click.run());
    }
    void populate(LinearLayout body){
        this.body=body;
        body.removeAllViews();
        boolean local=styles.local(key);
        TextView hint=label(host.getString(local?R.string.style_local_hint:R.string.style_shared_hint),14,Surface.MUTED,false);
        hint.setPadding(0,host.dp(8),0,host.dp(14));
        body.addView(hint);
        View divider=new View(host);
        divider.setBackgroundColor(host.appearance.line);
        body.addView(divider,-1,1);
        java.util.List<String> names=styles.names();
        if(names.isEmpty()){
            TextView empty=label(host.getString(R.string.style_empty),15,Surface.INK,false);
            empty.setPadding(0,host.dp(16),0,host.dp(4));
            body.addView(empty);
        }
        for(String name:names){
            LinearLayout row=line(body);
            boolean match=styles.matches(name,settings);
            TextView select=label(name,16,match?Surface.GREEN:Surface.INK,match);
            select.setMinHeight(host.dp(50));
            select.setMaxLines(2);
            select.setEllipsize(android.text.TextUtils.TruncateAt.END);
            if(match){
                android.graphics.drawable.Drawable check=host.getDrawable(R.drawable.library_checked).mutate();
                check.setTint(host.appearance.accent);
                select.setCompoundDrawablesRelativeWithIntrinsicBounds(null,null,check,null);
            }
            action(select,()->{
                if(!match){styles.apply(name,settings);applyChanges();}
            });
            row.addView(select,new LinearLayout.LayoutParams(0,-2,1));
            ImageButton more=new ImageButton(host);
            more.setImageResource(R.drawable.library_more);
            more.setImageTintList(android.content.res.ColorStateList.valueOf(host.appearance.muted));
            more.setContentDescription(host.getString(R.string.style_actions,name));
            action(more,()->manage(name));
            row.addView(more,host.dp(48),host.dp(48));
        }
        TextView add=label(host.getString(R.string.style_save),16,Surface.GREEN,true);
        add.setMinHeight(host.dp(54));
        action(add,this::saveAs);
        body.addView(add,-1,-2);
    }

    private void applyChanges(){
        changed.run();
        populate(body);
    }

    private void saveAs(){
        EditText input=new EditText(host);
        input.setHint(R.string.style_name);
        input.setSingleLine();
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(48)});
        host.themedText(input,Surface.INK,Typeface.NORMAL);
        LinearLayout content=new LinearLayout(host);
        int pad=host.dp(20);
        content.setPadding(pad,host.dp(10),pad,0);
        content.addView(input,-1,-2);
        AlertDialog prompt=host.dialog().setTitle(R.string.style_save).setView(content)
            .setNegativeButton(R.string.cancel,null).setPositiveButton(R.string.save,null).create();
        prompt.setOnShowListener(d->prompt.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String name=input.getText().toString().trim();
            if(name.isEmpty()){input.setError(host.getString(R.string.style_name));return;}
            for(String other:styles.names())if(name.equalsIgnoreCase(other)){
                input.setError(host.getString(R.string.style_exists));return;
            }
            styles.save(name,settings);
            prompt.dismiss();
            populate(body);
        }));
        prompt.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        input.requestFocus();
        prompt.show();
    }
    private void manage(String name){
        host.dialog().setTitle(name).setItems(new String[]{host.getString(R.string.style_replace),host.getString(R.string.delete)},
            (d,which)->host.dialog().setTitle(host.getString(which==0?R.string.style_confirm_replace:R.string.style_confirm_delete,name))
                .setNegativeButton(R.string.cancel,null)
                .setPositiveButton(which==0?R.string.save:R.string.delete,(confirm,w)->{
                    if(which==0)styles.save(name,settings);else styles.remove(name);
                    populate(body);
                }).show()).show();
    }
}
