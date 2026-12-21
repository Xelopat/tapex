package ru.readex.reader;

import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.text.TextUtils;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;

import java.util.*;
import java.util.function.Consumer;

/** The search field stays outside the scrolling, recycling list. */
@android.annotation.SuppressLint("ViewConstructor") // Created in code with its host, never inflated from XML.
final class CatalogResults extends LinearLayout {
    static final class Item {
        final String name,detail;
        final boolean book,action;
        final Runnable click;
        int rank;
        Item(String name,String detail,boolean book,boolean action,Runnable click){
            this.name=name;this.detail=detail;this.book=book;this.action=action;this.click=click;
        }
    }
    static final class Position {
        int first,top;
    }
    private final LibraryActivity host;
    private final ReadingAppearance a;
    private final EditText input;
    private final LinearLayout bar;
    private final TextView sourceSelector;
    private final TextView status;
    private final ProgressBar busy;
    private final ListView list;
    private final Rows adapter=new Rows();
    private Consumer<String> search;
    private boolean scrolling;
    private boolean expanded;
    private List<Item> delayed;
    private Position position;

    CatalogResults(LibraryActivity host,Runnable settings){
        super(host);
        this.host=host;a=host.appearance;
        setOrientation(VERTICAL);
        setPadding(0,dp(8),0,0);
        bar=new LinearLayout(host);bar.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout box=new LinearLayout(host);box.setGravity(Gravity.CENTER_VERTICAL);
        box.setBackground(host.shape(a.control,12));
        input=new EditText(host);input.setSingleLine();input.setTextSize(16);input.setTypeface(a.typeface);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH|EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setBackground(null);input.setTextColor(a.ink);input.setHintTextColor(a.muted);
        input.setPadding(dp(13),0,0,0);
        input.setOnEditorActionListener((view,id,event)->{
            if(id!=EditorInfo.IME_ACTION_SEARCH&&(event==null||event.getKeyCode()!=KeyEvent.KEYCODE_ENTER||
                    event.getAction()!=KeyEvent.ACTION_UP))return false;
            submit();return true;
        });
        box.addView(input,new LayoutParams(0,dp(50),1));
        ImageButton go=host.iconButton(R.drawable.library_search,host.getString(R.string.net_find),this::submit);
        go.setBackground(host.buttonBackground(Color.TRANSPARENT,a.pressed,12));
        box.addView(go,dp(48),dp(48));bar.addView(box,new LayoutParams(0,-2,1));
        addView(bar,new LayoutParams(-1,-2));
        sourceSelector=label(15);
        sourceSelector.setGravity(Gravity.CENTER_VERTICAL);
        sourceSelector.setMinHeight(dp(48));
        sourceSelector.setPadding(dp(6),0,dp(6),0);
        sourceSelector.setTextColor(a.accent);
        sourceSelector.setBackground(host.buttonBackground(Color.TRANSPARENT,a.pressed,12));
        android.graphics.drawable.Drawable arrow=host.getDrawable(R.drawable.library_disclosure).mutate();
        arrow.setTint(a.accent);
        sourceSelector.setCompoundDrawablesRelativeWithIntrinsicBounds(null,null,arrow,null);
        sourceSelector.setOnClickListener(v->settings.run());
        addView(sourceSelector,new LayoutParams(-1,-2));
        busy=new ProgressBar(host,null,android.R.attr.progressBarStyleHorizontal);
        busy.setIndeterminate(true);busy.setIndeterminateTintList(ColorStateList.valueOf(a.accent));
        addView(busy,new LayoutParams(-1,dp(6)));
        status=label(13);status.setTextColor(a.muted);
        status.setPadding(dp(4),dp(4),dp(4),dp(8));
        status.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        addView(status,new LayoutParams(-1,-2));
        list=new ListView(host);
        list.setSelector(new ColorDrawable(Color.TRANSPARENT));
        list.setDivider(null);list.setOverScrollMode(OVER_SCROLL_NEVER);
        list.setOnItemClickListener((parent,view,index,id)->adapter.getItem(index).click.run());
        list.setOnScrollListener(new AbsListView.OnScrollListener(){
            @Override public void onScrollStateChanged(AbsListView v,int state){
                scrolling=state!=SCROLL_STATE_IDLE;
                if(scrolling&&input.hasFocus())hideKeyboard();
                if(!scrolling&&delayed!=null)replace(delayed);
            }
            @Override public void onScroll(AbsListView v,int first,int count,int total){}
        });
        addView(list,new LayoutParams(-1,0,1));
    }

    void sourceCount(int count){sourceSelector.setText(host.getString(R.string.net_source_count,count));}

    private int dp(int size){return host.dp(size);}
    private TextView label(int size){
        TextView label=new TextView(host);label.setTextSize(size);label.setTypeface(a.typeface);
        label.setEllipsize(TextUtils.TruncateAt.END);return label;
    }
    private void hideKeyboard(){
        host.getSystemService(InputMethodManager.class).hideSoftInputFromWindow(getWindowToken(),0);
        input.clearFocus();
    }
    private void submit(){
        String term=input.getText().toString().trim();
        if(term.isEmpty()){focus();return;}
        hideKeyboard();
        if(search!=null)search.accept(term);
    }
    void focus(){
        input.requestFocus();
        input.post(()->{if(input.isShown()&&input.hasFocus())
            host.getSystemService(InputMethodManager.class).showSoftInput(input,0);});
    }
    boolean hasScrolled(){
        return scrolling||list.getFirstVisiblePosition()>0||list.getChildCount()>0&&list.getChildAt(0).getTop()<0;
    }
    private void remember(){
        if(position!=null&&list.getChildCount()>0){
            position.first=list.getFirstVisiblePosition();position.top=list.getChildAt(0).getTop();
        }
    }
    void prefill(String text){
        input.setText(text);input.setSelection(text.length());
        focus();
    }
    void show(Position pos,String term,Consumer<String> search,boolean global,boolean expanded){
        this.search=search;position=pos;scrolling=false;delayed=null;
        setVisibility(VISIBLE);
        bar.setVisibility(search==null?GONE:VISIBLE);
        sourceSelector.setVisibility(global?VISIBLE:GONE);
        input.setHint(global?R.string.net_hint:R.string.net_search);
        input.setText(term);input.setSelection(term.length());
        list.setVisibility(expanded?VISIBLE:GONE);
        this.expanded=expanded;requestLayout();
    }
    @Override protected void onMeasure(int width,int height){
        if(expanded){
            int desired=dp(Math.min(680,Math.round(getResources().getConfiguration().screenHeightDp*.72f)));
            if(MeasureSpec.getMode(height)!=MeasureSpec.UNSPECIFIED)desired=Math.min(desired,MeasureSpec.getSize(height));
            height=MeasureSpec.makeMeasureSpec(desired,MeasureSpec.EXACTLY);
        }
        super.onMeasure(width,height);
    }
    void update(List<Item> items,String message,boolean loading){
        busy.setVisibility(loading?VISIBLE:INVISIBLE);
        status.setText(message);status.setVisibility(message.isEmpty()?GONE:VISIBLE);
        if(scrolling)delayed=items;else replace(items);
    }
    private void replace(List<Item> items){
        delayed=null;adapter.items=items;
        if(list.getAdapter()==null){
            // A new screen has its own anchor. ListView's data-change sync would
            // otherwise restore the previous screen's first visible item.
            list.setAdapter(adapter);
            list.setSelectionFromTop(position.first,position.top);
        }else adapter.notifyDataSetChanged();
    }
    void hide(){
        remember();hideKeyboard();delayed=null;scrolling=false;position=null;
        list.setAdapter(null);adapter.items=Collections.emptyList();
        setVisibility(GONE);
    }

    private final class Rows extends BaseAdapter {
        List<Item> items=Collections.emptyList();
        public int getCount(){return items.size();}
        public Item getItem(int i){return items.get(i);}
        public long getItemId(int i){return i;}
        public View getView(int i,View recycled,ViewGroup parent){
            Row row=recycled instanceof Row?(Row)recycled:new Row();
            row.bind(items.get(i));return row;
        }
    }
    private final class Row extends LinearLayout {
        final TextView name=label(16),detail=label(13),count=label(14);
        final ImageView icon=new ImageView(host);
        boolean download;
        Row(){
            super(host);setGravity(Gravity.CENTER_VERTICAL);setBaselineAligned(false);
            setPadding(dp(6),dp(9),dp(4),dp(9));
            setBackground(host.buttonBackground(Color.TRANSPARENT,a.pressed,12));
            LinearLayout body=new LinearLayout(host);body.setOrientation(VERTICAL);
            name.setMaxLines(3);detail.setMaxLines(2);detail.setTextColor(a.muted);
            detail.setPadding(0,dp(3),0,0);
            body.addView(name);body.addView(detail);
            addView(body,new LayoutParams(0,-2,1));
            count.setTextColor(a.muted);addView(count,new LayoutParams(-2,-2));
            icon.setImageResource(R.drawable.library_disclosure);icon.setColorFilter(a.muted);
            icon.setScaleType(ImageView.ScaleType.CENTER);addView(icon,dp(38),dp(38));
        }
        void bind(Item item){
            name.setText(item.name);name.setTextColor(item.action?a.accent:a.ink);
            name.setTypeface(a.typeface,item.book||item.action?Typeface.BOLD:Typeface.NORMAL);
            boolean number=!item.book&&item.detail.startsWith("(")&&item.detail.endsWith(")")&&
                    item.detail.length()<12&&TextUtils.isDigitsOnly(item.detail.substring(1,item.detail.length()-1).trim());
            detail.setVisibility(item.detail.isEmpty()||number?GONE:VISIBLE);detail.setText(number?"":item.detail);
            count.setVisibility(number?VISIBLE:GONE);
            if(number)count.setText(item.detail.substring(1,item.detail.length()-1).trim());
            if(item.book!=download){
                download=item.book;
                icon.setImageResource(download?R.drawable.library_download:R.drawable.library_disclosure);
                icon.setColorFilter(download?a.accent:a.muted);
                icon.setBackground(download?host.shape(ReadingAppearance.mix(a.paper,a.accent,.1f),12):null);
            }
        }
    }
}
