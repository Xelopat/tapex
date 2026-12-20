package ru.readex.reader;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.animation.AccelerateDecelerateInterpolator;

final class YearCard extends IllustratedCard {
    private static final int CREAM=0xfffff1cf,INK=0xff112f39;
    private ValueAnimator motion;
    private float opened;
    private int year;
    private String time,days;
    private int books;

    YearCard(Context context){super(context);}

    @Override boolean wrapped(){return opened<1;}
    void reveal(Runnable done){
        if(motion!=null||!wrapped())return;
        if(!ValueAnimator.areAnimatorsEnabled()){opened=1;invalidate();done.run();return;}
        motion=ValueAnimator.ofFloat(0,1);
        motion.setDuration(640);
        motion.setInterpolator(new AccelerateDecelerateInterpolator());
        motion.addUpdateListener(a->{
            opened=(float)a.getAnimatedValue();
            invalidate();
            if(opened==1){motion=null;done.run();}
        });
        motion.start();
    }
    @Override protected void onDetachedFromWindow(){
        if(motion!=null)motion.cancel();
        super.onDetachedFromWindow();
    }
    @Override protected void onDraw(Canvas c){
        if(opened>0)super.onDraw(c);
        if(opened<1){
            c.save();
            c.scale(getWidth()/(float)W,getHeight()/(float)H);
            float offset=opened*(H/2+40);
            for(int side=-1;side<=1;side+=2){
                c.save();
                c.translate(0,side*offset);
                c.clipRect(0,side<0?0:H/2,W,side<0?H/2:H);
                wrap(c);
                c.restore();
            }
            c.restore();
        }
    }

    private void text(Canvas c,String s,float x,float y,float size,float max,int color,Typeface font){
        p.setColor(color);p.setTextAlign(Paint.Align.CENTER);p.setTypeface(font);p.setTextSize(size);
        float width=p.measureText(s);
        if(width>max)p.setTextSize(size*max/width);
        c.drawText(s,x,y,p);
    }
    private void star(Canvas c,float x,float y,float size,int color){
        path.rewind();path.moveTo(x,y-size);
        for(int i=1;i<8;i++){
            double angle=i*Math.PI/4;
            float radius=i%2==0?size:size*.24f;
            path.lineTo(x+(float)Math.sin(angle)*radius,y-(float)Math.cos(angle)*radius);
        }
        path.close();p.setColor(color);c.drawPath(path,p);
    }
    private void wrap(Canvas c){
        c.drawColor(0xff174b45);
        for(int y=0;y<H+120;y+=108)for(int x=0;x<W+120;x+=108){
            boolean alternate=(y/108+x/108)%2==0;
            star(c,x,y,alternate?26:12,alternate?0xff367267:0xff629079);
            p.setColor(0xffc7ac65);c.drawCircle(x+54,y+54,4,p);
        }
        p.setColor(0xffaa3833);
        c.drawRect(463,0,617,H,p);c.drawRect(0,598,W,752,p);
        p.setColor(0xffffb86f);
        for(float edge:new float[]{-61,61}){
            c.drawRect(538+edge,0,542+edge,H,p);
            c.drawRect(0,673+edge,W,677+edge,p);
        }
        c.save();c.rotate(-6,540,675);
        p.setColor(0x44142324);c.drawRoundRect(176,480,924,908,28,28,p);
        p.setColor(CREAM);c.drawRoundRect(166,462,914,890,25,25,p);
        p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(3);p.setColor(0xffb68d4d);
        c.drawRoundRect(185,481,895,871,14,14,p);p.setStyle(Paint.Style.FILL);
        star(c,540,542,32,0xffad4532);
        text(c,getContext().getString(R.string.year_review),540,642,66,620,INK,LABEL);
        text(c,String.valueOf(year),540,803,164,580,0xffa43e32,SERIF);
        c.restore();
    }
    void render(int year,String time,String days,int books,boolean wrapped){
        this.year=year;opened=wrapped?0:1;
        this.time=time;
        this.days=days;
        this.books=books;
        drawContent(begin());
    }
    @Override void drawContent(Canvas c){
        CardCatalog.Entry entry=layoutEntry();
        if(entry!=null){
            c.translate(entry.left+entry.width/2f-W/2f,entry.top+(entry.bottom-entry.top-740)/2f);
        }
        drawBrand(c,W/2f,8);
        Context ctx=getContext();
        text(c,ctx.getString(R.string.year_heading),540,136,58,810,ink,SERIF);
        text(c,String.valueOf(year),540,307,204,850,ink,SERIF);
        p.setColor((ink&0xffffff)|0x55000000);
        c.drawRect(119,350,961,353,p);
        text(c,time,540,462,106,860,accent,LABEL);
        text(c,ctx.getString(R.string.year_time),540,530,39,900,ink,Typeface.DEFAULT);
        text(c,days,313,638,84,350,ink,LABEL);
        text(c,String.valueOf(books),767,638,84,350,ink,LABEL);
        text(c,ctx.getString(R.string.year_days),313,704,38,406,ink,Typeface.DEFAULT);
        text(c,ctx.getString(R.string.year_books),767,704,38,406,ink,Typeface.DEFAULT);
        p.setColor((ink&0xffffff)|0x44000000);
        c.drawRect(539,570,542,704,p);
    }
}
