package ru.readex.reader;

import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.List;
import java.util.function.IntConsumer;

final class RecentBooksDialog extends Dialog {
    private final Surface host;
    private final ReadingAppearance theme;
    private final CoverLoader covers;

    RecentBooksDialog(Surface host,List<Book> books,List<String> paths,ReadingStatus status,IntConsumer select){
        super(host);
        this.host=host;
        theme=host.appearance;
        covers=new CoverLoader(host);
        setOnDismissListener(d->covers.close());
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setCanceledOnTouchOutside(true);
        LinearLayout body=column();
        body.setPadding(0,dp(8),0,dp(10));
        LinearLayout header=new LinearLayout(host);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(18),0,dp(8),0);
        header.addView(text(host.getString(R.string.recent_books),20,theme.ink,true,2),new LinearLayout.LayoutParams(0,-2,1));
        ImageButton close=new ImageButton(host);
        close.setImageResource(R.drawable.library_close);
        close.setColorFilter(theme.ink);
        close.setContentDescription(host.getString(R.string.done));
        close.setBackground(ripple());
        close.setOnClickListener(v->dismiss());
        header.addView(close,dp(46),dp(46));
        body.addView(header,-1,-2);
        LinearLayout rows=column();
        CatalogRules rules=CatalogRules.load(host);
        for(int i=0;i<books.size();i++){
            int index=i;
            Book book=books.get(i);
            if(i>0){
                View divider=new View(host);
                divider.setBackgroundColor(ReadingAppearance.mix(theme.paper,theme.ink,.14f));
                LinearLayout.LayoutParams inset=new LinearLayout.LayoutParams(-1,1);
                inset.setMarginStart(dp(76));
                inset.setMarginEnd(dp(18));
                rows.addView(divider,inset);
            }
            LinearLayout row=new LinearLayout(host);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(18),dp(10),dp(18),dp(10));
            row.setBackground(ripple());
            row.setOnClickListener(v->{dismiss();select.accept(index);});
            FrameLayout thumb=new FrameLayout(host);
            thumb.setBackground(round(theme.control,4));
            thumb.setClipToOutline(true);
            thumb.addView(new LibraryCoverTile.MiniCover(host),-1,-1);
            ImageView image=new ImageView(host);
            image.setBackgroundColor(theme.control);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            thumb.addView(image,-1,-1);
            covers.bind(image,book,rules);
            row.addView(thumb,dp(44),dp(64));
            LinearLayout info=column();
            info.setPadding(dp(14),0,dp(8),0);
            info.addView(text(book.displayTitle(),16,theme.ink,true,2));
            if(!book.author.isEmpty())info.addView(text(book.author,14,theme.muted,false,1));
            if(!paths.get(i).isEmpty())info.addView(text(paths.get(i),12,theme.muted,false,2));
            row.addView(info,new LinearLayout.LayoutParams(0,-2,1));
            int progress=status.isRead(book.identity)?100:status.progress(book.identity);
            if(progress>=0)row.addView(text(progress+"%",13,theme.accent,false,1));
            rows.addView(row,-1,-2);
        }
        ScrollView scroll=new ScrollView(host);
        scroll.addView(rows);
        body.addView(scroll,-1,-2);
        setContentView(body);
        Window window=getWindow();
        window.setGravity(Gravity.BOTTOM);
        window.setBackgroundDrawable(round(theme.paper,20));
        window.setDimAmount(.32f);
        window.getAttributes().y=dp(10);
        window.setLayout(dp(Math.min(480,host.getResources().getConfiguration().screenWidthDp-20)),-2);
    }
    private int dp(int value){return host.dp(value);}
    private LinearLayout column(){
        LinearLayout column=new LinearLayout(host);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }
    private TextView text(String value,int size,int color,boolean bold,int lines){
        TextView label=new TextView(host);
        label.setText(value);
        label.setTextSize(size);
        label.setTypeface(theme.typeface,bold?Typeface.BOLD:Typeface.NORMAL);
        label.setTextColor(color);
        label.setMaxLines(lines);
        label.setEllipsize(TextUtils.TruncateAt.END);
        return label;
    }
    private GradientDrawable round(int color,int radius){
        GradientDrawable shape=new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }
    private RippleDrawable ripple(){
        return new RippleDrawable(ColorStateList.valueOf(theme.pressed),null,round(Color.WHITE,12));
    }
}
