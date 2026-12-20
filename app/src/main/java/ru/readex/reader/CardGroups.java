package ru.readex.reader;

import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.view.Gravity;
import android.widget.*;
import java.util.function.IntConsumer;
import static ru.readex.reader.CardDesign.*;

/** Collection trigger under a card and scrollable tabs in the gallery. */
final class CardGroups {
    static String title(Surface host,int group){
        return group==BUILTIN?"Tapex":host.getString(group==PHOTOS?R.string.card_photos:ALBUMS[group-1].title);
    }

    private static Drawable icon(Surface host,int id,int color,int size){
        Drawable d=host.getDrawable(id).mutate();
        d.setTint(color);
        d.setBounds(0,0,host.dp(size),host.dp(size));
        return d;
    }

    static Button dropdown(Surface host){
        Button b=new Button(host,null,android.R.attr.borderlessButtonStyle);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setMinHeight(host.dp(48));
        b.setPadding(host.dp(8),0,host.dp(8),0);
        b.setGravity(Gravity.CENTER);
        host.themedText(b,Surface.GREEN,Typeface.BOLD);
        b.setCompoundDrawablePadding(host.dp(4));
        b.setCompoundDrawablesRelative(null,null,icon(host,R.drawable.card_dropdown,host.appearance.accent,20),null);
        return b;
    }

    static final class Tabs {
        final HorizontalScrollView strip;
        private final Surface host;
        private final LinearLayout row;
        private final TextView[] tabs=new TextView[PHOTOS+1];
        private int current=-1;

        Tabs(Surface host,IllustratedCard card,IntConsumer choose){
            this.host=host;
            strip=new HorizontalScrollView(host);
            strip.setHorizontalScrollBarEnabled(false);
            strip.setOverScrollMode(android.view.View.OVER_SCROLL_NEVER);
            strip.setContentDescription(host.getString(R.string.card_groups));
            row=new LinearLayout(host);
            strip.addView(row,new FrameLayout.LayoutParams(-2,-2));
            boolean[] loaded=new boolean[PHOTOS+1];
            for(CardDesign d:card.backgrounds())loaded[d.group()]=true;
            addTab(BUILTIN,choose);
            addTab(PHOTOS,choose);
            // Keep the order stable while the gallery is open, including during downloads.
            for(int i=1;i<PHOTOS;i++)if(loaded[i])addTab(i,choose);
            for(int i=1;i<PHOTOS;i++)if(!loaded[i])addTab(i,choose);
        }

        private void addTab(int group,IntConsumer choose){
            TextView tab=new TextView(host){
                @Override public CharSequence getAccessibilityClassName(){return Button.class.getName();}
            };
            host.bindAppearance(tab,a->{
                tab.setTypeface(a.typeface,Typeface.BOLD);
                tab.setTextColor(current==group?a.accent:a.muted);
            });
            tabs[group]=tab;
            tab.setText(title(host,group));
            tab.setGravity(Gravity.CENTER);
            tab.setSingleLine(true);
            tab.setTextSize(15);
            tab.setMinHeight(host.dp(48));
            tab.setPadding(host.dp(11),0,host.dp(11),0);
            tab.setFocusable(true);
            tab.setOnClickListener(v->choose.accept(group));
            row.addView(tab,new LinearLayout.LayoutParams(-2,-2));
        }

        private Drawable underline(){
            android.graphics.drawable.GradientDrawable line=new android.graphics.drawable.GradientDrawable();
            line.setColor(host.appearance.accent);
            line.setCornerRadius(host.dp(2));
            android.graphics.drawable.LayerDrawable layer=new android.graphics.drawable.LayerDrawable(new Drawable[]{line});
            layer.setLayerHeight(0,host.dp(3));
            layer.setLayerGravity(0,Gravity.BOTTOM|Gravity.FILL_HORIZONTAL);
            layer.setLayerInset(0,host.dp(10),0,host.dp(10),0);
            return layer;
        }

        void select(int group,IllustratedCard card){
            boolean[] loaded=new boolean[PHOTOS+1];
            for(CardDesign d:card.backgrounds())loaded[d.group()]=true;
            for(int i=0;i<tabs.length;i++){
                TextView tab=tabs[i];
                boolean selected=group==i;
                tab.setSelected(selected);
                tab.setBackground(selected?underline():null);
                int color=selected?host.appearance.accent:host.appearance.muted;
                tab.setTextColor(color);
                boolean missing=i!=BUILTIN&&i!=PHOTOS&&!loaded[i];
                tab.setCompoundDrawablePadding(host.dp(5));
                tab.setCompoundDrawablesRelative(null,null,missing?icon(host,R.drawable.font_download,color,15):null,null);
                tab.setContentDescription(missing?tab.getText()+", "+host.getString(R.string.card_download_group):null);
            }
            if(current==group)return;
            boolean first=current<0;
            current=group;
            TextView active=tabs[group];
            active.post(()->{
                if(current!=group)return;
                int left=(active.getLeft()+active.getRight()-strip.getWidth())/2;
                if(first)strip.scrollTo(left,0);
                else strip.smoothScrollTo(left,0);
            });
        }
    }
}
