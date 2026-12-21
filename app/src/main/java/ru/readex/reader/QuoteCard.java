package ru.readex.reader;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.Gravity;
import android.widget.*;

import java.io.IOException;
import java.util.HashSet;
import java.util.function.Consumer;

@android.annotation.SuppressLint("ViewConstructor") // Created in code with its host, never inflated from XML.
final class QuoteCard extends IllustratedCard {
    private static final int WIDTH=844,BRAND_SPACE=68;
    private final String text,source;
    private final Block standard;
    private final java.util.Map<CardCatalog.Entry,Block> layouts=new java.util.HashMap<>();

    // The inlined value matches Layout.BREAK_STRATEGY_BALANCED on API 23–28.
    @android.annotation.SuppressLint("InlinedApi")
    private static StaticLayout layout(String text,Typeface font,int size,int width,boolean compact){
        TextPaint paint=new TextPaint(Paint.ANTI_ALIAS_FLAG);
        paint.setTypeface(font);
        paint.setTextSize(size);
        return StaticLayout.Builder.obtain(text,0,text.length(),paint,width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED)
            .setIncludePad(!compact)
            .setLineSpacing(0,compact?1f:1.08f).build();
    }

    private final class Block {
        final StaticLayout quote,credit;
        final int top,left,width,gap;
        final boolean fits;

        Block(CardCatalog.Entry item){
            boolean compact=item!=null;
            width=compact?item.width:WIDTH;
            left=compact?item.left:(W-WIDTH)/2;
            gap=compact?38:62;
            int y=compact?item.top+BRAND_SPACE:102;
            int height=compact?item.bottom-y:614;
            credit=source.isEmpty()?null:layout(source,LABEL,compact?48:36,width,compact);
            int extra=credit==null?0:credit.getHeight()+gap;
            StaticLayout body;
            int size=compact?90:80;
            int minimum=compact?item.minFont:36;
            do{
                body=layout(text,SERIF,size,width,compact);
                if(body.getHeight()+extra<=height||size==minimum)break;
                size=Math.max(minimum,size-4);
            }while(true);
            quote=body;
            int space=height-body.getHeight()-extra;
            top=y+space/2;
            fits=space>=0;
        }
    }

    QuoteCard(Context context,String text,String source){
        super(context);
        this.text=text;
        this.source=source;
        standard=new Block(null);
        fitCurrentGroup();
        onChange(this::render);
    }

    private Block block(CardCatalog.Entry item){
        return item==null?standard:layouts.computeIfAbsent(item,Block::new);
    }

    @Override boolean accepts(CardDesign candidate){return block(candidate.download).fits;}
    boolean fits(){return block(layoutEntry()).fits;}

    void render(){
        Canvas canvas=begin();
        if(!fits())return;
        setContentDescription(text+"\n"+(source.isEmpty()?"":source+". ")+
            designName()+". "+getContext().getString(R.string.year_switch));
        drawContent(canvas);
    }

    @Override void drawContent(Canvas c){
        Block b=block(layoutEntry());
        drawBrand(c,b.left+b.width/2f,b.top-BRAND_SPACE);
        c.translate(b.left,b.top);
        b.quote.getPaint().setColor(ink);
        b.quote.draw(c);
        if(b.credit!=null){
            c.translate(0,b.quote.getHeight());
            p.setColor(accent);
            c.drawRect(b.width/2f-45,b.gap/2f-4,b.width/2f+45,b.gap/2f-1,p);
            c.translate(0,b.gap);
            b.credit.getPaint().setColor(accent);
            b.credit.draw(c);
        }
    }

    interface Bookmark { void save(Consumer<Boolean> result); }

    static void show(Surface host,String text,String source,Runnable done,Bookmark bookmark){
        if(text.trim().isEmpty())return;
        if(text.length()+source.length()>99990){
            Toast.makeText(host,R.string.text_selection_long,Toast.LENGTH_SHORT).show();
            return;
        }
        QuoteCard card=text.length()+source.length()>2000?null:
            new QuoteCard(host,text.trim(),source);
        if(card==null||!card.fits()){
            host.dialog().setMessage(R.string.quote_card_long)
                .setNegativeButton(android.R.string.cancel,null)
                .setPositiveButton(R.string.quote_card_as_text,(d,i)->{
                    TextActions.share(host,source.isEmpty()?text:text+"\n\n— "+source);
                    done.run();
                }).show();
            return;
        }
        new Preview(host,card,done,bookmark);
    }

    private static final class Preview {
        private final Surface host;
        private final QuoteCard card;
        private final AlertDialog dialog;
        private final TextView local,gallery,share;
        private final HashSet<String> exported=new HashSet<>();
        private boolean bookmarked,busy,shared;

        Preview(Surface host,QuoteCard card,Runnable done,Bookmark bookmark){
            this.host=host;
            this.card=card;
            card.render();
            LinearLayout body=new LinearLayout(host);
            body.setOrientation(LinearLayout.VERTICAL);
            ScrollView scroll=new ScrollView(host);
            FrameLayout frame=card.preview(host,false);
            scroll.addView(frame,-1,-2);
            body.addView(scroll,new LinearLayout.LayoutParams(-1,-2,1));
            body.addView(card.navigation(host),-1,-2);
            LinearLayout actions=new LinearLayout(host);
            body.addView(actions,-1,-2);
            local=action(actions,R.string.add_bookmark,R.drawable.selection_bookmark);
            gallery=action(actions,R.string.quote_to_gallery,R.drawable.font_download);
            share=action(actions,R.string.text_selection_share,R.drawable.library_share);
            dialog=host.dialog().setView(body).create();
            dialog.setOnDismissListener(d->{if(bookmarked||shared||!exported.isEmpty())done.run();});
            ImageButton close=new ImageButton(host);
            close.setImageResource(R.drawable.library_close);
            close.setBackground(null);
            close.setContentDescription(host.getString(R.string.close));
            close.setOnClickListener(v->{if(!busy)dialog.cancel();});
            frame.addView(close,new FrameLayout.LayoutParams(host.dp(48),host.dp(48),Gravity.TOP|Gravity.START));
            card.onChange(()->{
                card.render();
                close.setColorFilter(card.ink);
                update(false);
            });
            close.setColorFilter(card.ink);
            local.setOnClickListener(v->{
                update(true);
                bookmark.save(ok->{
                    if(!visible())return;
                    bookmarked=ok;
                    update(false);
                    toast(ok?R.string.quote_bookmarked:R.string.quote_bookmark_failed);
                });
            });
            gallery.setOnClickListener(v->{
                update(true);
                host.requestQuoteGallery(granted->{
                    if(!visible())return;
                    if(granted)write(true);
                    else{update(false);toast(R.string.quote_gallery_denied);}
                });
            });
            share.setOnClickListener(v->{update(true);write(false);});
            dialog.show();
            dialog.getWindow().setLayout(host.dp(Math.min(384,
                host.getResources().getConfiguration().screenWidthDp-24)),-2);
            dialog.getWindow().getDecorView().setClipToOutline(true);
        }

        private TextView action(LinearLayout row,int label,int icon){
            TextView button=new Button(host,null,android.R.attr.borderlessButtonStyle);
            button.setAllCaps(false);
            button.setGravity(Gravity.CENTER);
            button.setTextSize(13);
            button.setText(label);
            button.setMinHeight(host.dp(64));
            button.setPadding(host.dp(2),host.dp(10),host.dp(2),host.dp(10));
            button.setCompoundDrawablePadding(host.dp(4));
            icon(button,icon);
            row.addView(button,new LinearLayout.LayoutParams(0,-1,1));
            return button;
        }

        private void icon(TextView button,int id){
            Drawable drawable=host.getDrawable(id).mutate();
            drawable.setTint(host.appearance.accent);
            drawable.setBounds(0,0,host.dp(22),host.dp(22));
            button.setCompoundDrawables(null,drawable,null,null);
        }

        private boolean visible(){return dialog.isShowing()&&!host.isFinishing()&&!host.isDestroyed();}
        private void toast(int message){Toast.makeText(host,message,Toast.LENGTH_SHORT).show();}

        private void update(boolean working){
            busy=working;
            dialog.setCancelable(!working);
            boolean saved=exported.contains(card.designId());
            card.setEnabled(!busy);
            local.setEnabled(!busy&&!bookmarked);
            gallery.setEnabled(!busy&&!saved);
            share.setEnabled(!busy);
            icon(local,bookmarked?R.drawable.library_checked:R.drawable.selection_bookmark);
            icon(gallery,saved?R.drawable.library_checked:R.drawable.font_download);
        }

        private void write(boolean toGallery){
            new Thread(()->{
                try{
                    if(toGallery){
                        QuoteGallery.save(host.getApplicationContext(),card.image());
                        host.runOnUiThread(()->{
                            if(!visible())return;
                            exported.add(card.designId());
                            update(false);
                            toast(R.string.quote_gallery_saved);
                        });
                        return;
                    }
                    BookShare.Transfer image=BookShare.shareImage(host,card.image(),"tapex-quote.png");
                    host.runOnUiThread(()->{
                        if(!visible()){
                            image.discard(host);
                            return;
                        }
                        shared=true;
                        dialog.dismiss();
                        image.choose(host,R.string.quote_card);
                    });
                }catch(IOException|RuntimeException failure){
                    host.runOnUiThread(()->{
                        if(!visible())return;
                        update(false);
                        toast(toGallery?R.string.quote_gallery_failed:R.string.prepare_share_failed);
                    });
                }
            },"export-quote").start();
        }
    }
}
