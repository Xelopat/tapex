package ru.readex.reader;

import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.view.*;
import android.webkit.WebView;
import android.widget.*;
import org.json.JSONTokener;
import org.json.JSONObject;
import org.json.JSONException;

/** Native actions stay outside the book frame. The page supplies geometry, never an intent. */
final class SelectionToolbar {
    private final ReaderActivity host;
    private final FrameLayout root;
    private final WebView web;
    private LinearLayout bar,buttons;
    private HorizontalScrollView strip;
    private PopupWindow popup;
    private int minY,maxY;
    private boolean moved;
    private TextActions actions;
    private int generation;
    private Magnifier lens;
    private boolean down;
    private float dx,dy;

    SelectionToolbar(ReaderActivity host,FrameLayout root,WebView web){
        this.host=host;this.root=root;this.web=web;
    }

    private void add(TextActions.Item item){
        ImageButton button=new ImageButton(host);
        button.setContentDescription(item.label);
        button.setTooltipText(item.label);
        button.setImageDrawable(item.icon(host,Color.WHITE));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x44ffffff),null,
            new android.graphics.drawable.ColorDrawable(Color.WHITE)));
        button.setPadding(host.dp(12),host.dp(12),host.dp(12),host.dp(12));
        button.setScaleType(ImageView.ScaleType.FIT_CENTER);
        button.setOnClickListener(v->{
            if(item==actions.more)openMore(v);
            else perform(item);
        });
        (item==actions.more?bar:buttons).addView(button,new LinearLayout.LayoutParams(host.dp(48),-1));
    }
    private GradientDrawable panel(){
        GradientDrawable bg=new GradientDrawable();
        bg.setColor(0xfa2a3137);
        bg.setCornerRadius(host.dp(16));
        return bg;
    }

    private final class MovableBar extends LinearLayout {
        private final int slop=ViewConfiguration.get(host).getScaledTouchSlop();
        private float startX,startY,left,top;
        private boolean moving,scrolling,inStrip;
        MovableBar(){super(host);}
        @Override public boolean dispatchTouchEvent(MotionEvent event){
            int action=event.getActionMasked();
            if(action==MotionEvent.ACTION_DOWN){
                startX=event.getRawX();startY=event.getRawY();
                left=getX();top=getY();
                moving=scrolling=false;
                inStrip=event.getX()>=strip.getLeft()&&event.getX()<strip.getRight();
            }
            float x=event.getRawX()-startX,y=event.getRawY()-startY;
            if(!moving&&!scrolling&&action==MotionEvent.ACTION_MOVE&&Math.hypot(x,y)>slop){
                scrolling=inStrip&&Math.abs(x)>Math.abs(y)&&buttons.getWidth()>strip.getWidth();
                if(!scrolling){
                    MotionEvent cancel=MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel);
                    cancel.recycle();
                    moving=moved=true;
                }
            }
            if(!moving)return super.dispatchTouchEvent(event);
            if(action==MotionEvent.ACTION_MOVE&&event.getPointerCount()==1){
                int gap=host.dp(6);
                setX(Math.max(gap,Math.min(left+x,web.getWidth()-getWidth()-gap)));
                setY(Math.max(minY,Math.min(top+y,maxY)));
            }
            return true;
        }
    }

    private void divider(LinearLayout parent){
        View line=new View(host);
        line.setBackgroundColor(0x33ffffff);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,1);
        lp.setMargins(host.dp(16),0,host.dp(16),0);
        parent.addView(line,lp);
    }

    private TextView menuRow(TextActions.Item item,Runnable action){
        int gap=host.dp(6);
        TextView row=new TextView(host);
        row.setTypeface(host.appearance.typeface);
        row.setText(TextActions.SHARE.equals(item.id)?host.getString(R.string.share_passage_text):item.label);
        row.setTextColor(Color.WHITE);
        row.setTextSize(15);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinHeight(host.dp(48));
        row.setPaddingRelative(host.dp(16),gap,host.dp(20),gap);
        row.setCompoundDrawablePadding(host.dp(14));
        Drawable icon=item.icon(host,Color.WHITE);
        icon.setBounds(0,0,host.dp(22),host.dp(22));
        row.setCompoundDrawablesRelative(icon,null,null,null);
        row.setBackground(new RippleDrawable(ColorStateList.valueOf(0x44ffffff),null,
            new android.graphics.drawable.ColorDrawable(Color.WHITE)));
        row.setOnClickListener(v->{if(popup!=null)popup.dismiss();action.run();});
        return row;
    }

    private void openMore(View anchor){
        if(popup!=null)return;
        LinearLayout rows=new LinearLayout(host);
        rows.setOrientation(LinearLayout.VERTICAL);
        int gap=host.dp(6);
        rows.setPadding(0,gap,0,gap);
        for(TextActions.Item item:actions.overflowItems()){
            rows.addView(menuRow(item,()->perform(item)),new LinearLayout.LayoutParams(-1,-2));
        }
        LinearLayout menu=new LinearLayout(host);
        menu.setOrientation(LinearLayout.VERTICAL);
        menu.setBackground(panel());
        menu.setClipToOutline(true);
        if(rows.getChildCount()>0){
            ScrollView list=new ScrollView(host);
            list.setVerticalScrollBarEnabled(true);
            list.setScrollbarFadingEnabled(false);
            if(android.os.Build.VERSION.SDK_INT>=29){
                android.graphics.drawable.GradientDrawable thumb=new android.graphics.drawable.GradientDrawable();
                thumb.setColor(0x99ffffff);
                thumb.setCornerRadius(host.dp(2));
                thumb.setSize(host.dp(3),host.dp(20));
                list.setVerticalScrollbarThumbDrawable(thumb);
            }
            list.addView(rows,-1,-2);
            menu.addView(list,new LinearLayout.LayoutParams(-1,-2,1));
            divider(menu);
        }
        TextActions.Item settings=new TextActions.Item("settings",host.getString(R.string.selection_settings),
            R.drawable.library_settings,null);
        menu.addView(menuRow(settings,()->host.openReadingSettings(true)),new LinearLayout.LayoutParams(-1,-2));
        int width=Math.min(host.dp(242),web.getWidth()-2*gap);
        int above=Math.round(bar.getY())-minY-gap,below=maxY-Math.round(bar.getY())-gap;
        // Keep the selected text and the book visible even with many installed apps.
        int limit=Math.min(host.dp(278),Math.round(web.getHeight()*.40f));
        int room=Math.max(host.dp(96),Math.min(Math.max(above,below),limit));
        menu.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(room,View.MeasureSpec.AT_MOST));
        int height=menu.getMeasuredHeight();
        if(rows.getChildCount()>0){
            // Account for wrapped labels and font scaling before clipping the scroll area.
            int viewport=menu.getChildAt(0).getMeasuredHeight();
            int fit=2*gap;
            for(int i=0;i<rows.getChildCount();i++){
                int itemHeight=rows.getChildAt(i).getMeasuredHeight();
                if(fit+itemHeight>viewport)break;
                fit+=itemHeight;
            }
            if(fit>2*gap&&fit<viewport)height-=viewport-fit;
        }
        int[] point=new int[2];
        anchor.getLocationInWindow(point);
        int x=point[0]+anchor.getWidth()-width;
        int y=point[1]+(below>=height||below>=above?bar.getHeight()+gap:-height-gap);
        popup=new PopupWindow(menu,width,height,true);
        popup.setBackgroundDrawable(panel());
        popup.setElevation(host.dp(6));
        popup.setOutsideTouchable(true);
        popup.setOnDismissListener(()->popup=null);
        int left=Math.max(gap,x);
        int start=root.getLayoutDirection()==View.LAYOUT_DIRECTION_RTL?root.getWidth()-left-width:left;
        popup.showAtLocation(root,Gravity.TOP|Gravity.START,Math.max(gap,start),y);
    }

    private void build(){
        actions=new TextActions(host);
        bar=new MovableBar();
        bar.setBackground(panel());
        bar.setClipToOutline(true);
        bar.setElevation(host.dp(5));
        ImageView grip=new ImageView(host);
        grip.setImageResource(R.drawable.selection_grip);
        grip.setColorFilter(0x99ffffff);
        grip.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        grip.setPadding(host.dp(6),0,0,0);
        grip.setContentDescription(host.getString(R.string.selection_move));
        grip.setOnClickListener(v->{
            if(bar==null)return;
            moved=true;
            bar.setY(bar.getY()<(minY+maxY)/2f?maxY:minY);
        });
        bar.addView(grip,new LinearLayout.LayoutParams(host.dp(48),-1));
        buttons=new LinearLayout(host);
        strip=new HorizontalScrollView(host);
        strip.setHorizontalScrollBarEnabled(false);
        strip.setHorizontalFadingEdgeEnabled(true);
        strip.setFadingEdgeLength(host.dp(14));
        strip.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        strip.addView(buttons,new FrameLayout.LayoutParams(-2,-1));
        bar.addView(strip,new LinearLayout.LayoutParams(0,-1,1));
        for(TextActions.Item item:actions.pinned)add(item);
        add(actions.more);
        bar.setVisibility(View.GONE);
        root.addView(bar);
    }
    void invalidate(){
        hide();
        if(bar!=null)root.removeView(bar);
        bar=buttons=null;
        strip=null;
        actions=null;
    }
    void hide(){
        moved=false;
        conceal();
    }
    private void conceal(){
        if(popup!=null)popup.dismiss();
        generation++;
        if(bar!=null)bar.setVisibility(View.GONE);
        if(Build.VERSION.SDK_INT>=28&&lens!=null){lens.dismiss();lens=null;}
    }
    private static int number(Uri uri,String name,int fallback){
        try{return Integer.parseInt(uri.getQueryParameter(name));}
        catch(NumberFormatException e){return fallback;}
    }
    void position(Uri uri){
        if(uri.getBooleanQueryParameter("pan",false)){conceal();return;}
        float scale=web.getWidth()/(float)Math.max(1,number(uri,"width",1));
        if(uri.getBooleanQueryParameter("drag",false)){
            conceal();
            if(down&&Build.VERSION.SDK_INT>=28){
                dx=number(uri,"dx",0)*scale;
                dy=number(uri,"dy",0)*scale;
                lens=new Magnifier(web);
            }
            return;
        }
        conceal();
        if(bar==null)build();
        int y=Math.round(number(uri,"y",0)*scale);
        int height=host.dp(48);
        int count=buttons.getChildCount()+1;
        int grip=host.dp(48),available=web.getWidth()-host.dp(12)-grip;
        int cell=Math.max(host.dp(42),Math.min(host.dp(48),available/Math.max(1,Math.min(count,6))));
        int padding=(cell-host.dp(24))/2;
        for(int i=0;i<count;i++){
            View button=i<buttons.getChildCount()?buttons.getChildAt(i):bar.getChildAt(2);
            button.getLayoutParams().width=cell;
            button.setPadding(padding,host.dp(12),padding,host.dp(12));
        }
        int width=grip+Math.min(cell*count,available);
        strip.scrollTo(0,0);
        minY=Math.max(0,Math.round(number(uri,"min",0)*scale));
        maxY=Math.max(minY,Math.min(web.getHeight(),Math.round(number(uri,"max",web.getHeight())*scale))-height);
        if(moved)y=Math.round(bar.getY());
        FrameLayout.LayoutParams params=new FrameLayout.LayoutParams(width,height,Gravity.TOP|Gravity.CENTER_HORIZONTAL);
        params.topMargin=Math.max(minY,Math.min(y,maxY));
        int limit=Math.max(0,(web.getWidth()-width)/2-host.dp(6));
        bar.setTranslationX(moved?Math.max(-limit,Math.min(bar.getTranslationX(),limit)):0);
        bar.setTranslationY(0);
        bar.setLayoutParams(params);
        bar.setVisibility(View.VISIBLE);
    }
    void touch(MotionEvent e){
        int action=e.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN)down=true;
        if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL||action==MotionEvent.ACTION_POINTER_DOWN)down=false;
        if(Build.VERSION.SDK_INT<28||lens==null)return;
        if(!down){lens.dismiss();lens=null;}
        else if(action==MotionEvent.ACTION_MOVE)lens.show(e.getX()-web.getX()-dx,e.getY()-web.getY()-dy);
    }
    private void perform(TextActions.Item item){
        int token=generation;
        if(TextActions.BOOKMARK.equals(item.id)||TextActions.NOTE.equals(item.id)){
            String action=TextActions.NOTE.equals(item.id)?"startPassageNote":"saveSelectedPassage";
            web.evaluateJavascript("globalThis."+action+"?.()",result->{
                if(!"true".equals(result))Toast.makeText(host,R.string.quote_bookmark_failed,Toast.LENGTH_SHORT).show();
            });
            return;
        }
        boolean image=TextActions.CARD.equals(item.id);
        boolean dictionary=TextActions.DICTIONARY.equals(item.id);
        String script=dictionary?"globalThis.dictionaryPassage?.()":image?"globalThis.sharedPassage?.(true)":
            TextActions.SHARE.equals(item.id)?"globalThis.sharedPassage?.()":"globalThis.selectedPassage?.()";
        web.evaluateJavascript(script,json->{
            if(token!=generation||host.isFinishing()||host.isDestroyed()||json==null)return;
            try{
                Object value=new JSONTokener(json).nextValue();
                Runnable done=()->{
                    if(token==generation)web.evaluateJavascript("globalThis.dismissPassage?.()",null);
                };
                if(dictionary&&value instanceof JSONObject){
                    JSONObject passage=(JSONObject)value;
                    Vocabulary.add(host,passage,done);
                }else if(image&&value instanceof JSONObject){
                    JSONObject parts=(JSONObject)value;
                    int draft=parts.getInt("draft");
                    QuoteCard.show(host,parts.getString("text"),parts.getString("source"),done,
                        result->web.evaluateJavascript("globalThis.saveQuoteCard?.("+draft+")",
                            saved->result.accept("true".equals(saved))));
                }else if(!image&&value instanceof String)actions.send(item,(String)value,done);
            }catch(JSONException ignored){}
        });
    }
}
