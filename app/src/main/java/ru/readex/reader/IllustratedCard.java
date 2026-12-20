package ru.readex.reader;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.Toast;
import java.util.List;

/** The preview and the shared PNG use the very same bitmap. */
abstract class IllustratedCard extends View {
    static final int W=1080,H=1350;
    static final Typeface SERIF=Typeface.create("serif",Typeface.NORMAL);
    static final Typeface LABEL=Typeface.create("sans-serif-medium",Typeface.NORMAL);
    final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    // Drawing the artwork can leave translucent ink or a shader on p.
    private final Paint previewPaint=new Paint(Paint.FILTER_BITMAP_FLAG);
    final Path path=new Path();
    final Bitmap art=Bitmap.createBitmap(W,H,Bitmap.Config.ARGB_8888);
    private final int slop;
    private float downX,downY;
    private boolean swiping,canceled;
    private List<CardDesign> designs;
    private CardDesign design;
    private ImageButton gallery;
    private android.widget.Button category;
    private Runnable redraw;

    IllustratedCard(Context context){
        super(context);
        designs=CardDesign.available(context);
        design=CardDesign.load(context,designs);
        slop=ViewConfiguration.get(context).getScaledTouchSlop();
    }

    FrameLayout preview(Surface host,boolean withGalleryButton){
        FrameLayout container=new FrameLayout(host);
        container.addView(this,new FrameLayout.LayoutParams(-1,-2));
        if(!withGalleryButton)return container;
        gallery=new ImageButton(host);
        gallery.setImageResource(R.drawable.card_gallery);
        gallery.setContentDescription(host.getString(R.string.card_gallery));
        gallery.setTooltipText(gallery.getContentDescription());
        gallery.setBackground(null);
        gallery.setOnClickListener(v->showGallery());
        container.addView(gallery,new FrameLayout.LayoutParams(host.dp(48),host.dp(48),Gravity.TOP|Gravity.END));
        updateGallery();
        return container;
    }

    @Override public void setEnabled(boolean enabled){
        super.setEnabled(enabled);
        updateGallery();
    }

    private void updateGallery(){
        if(category!=null){
            category.setText(CardGroups.title((Surface)getContext(),group()));
            category.setContentDescription(getContext().getString(R.string.card_gallery)+", "+category.getText());
            category.setEnabled(isEnabled());
        }
        if(gallery==null)return;
        gallery.setVisibility(wrapped()?GONE:VISIBLE);
        gallery.setEnabled(isEnabled());
        gallery.setColorFilter(ink);
    }

    void onChange(Runnable render){
        redraw=render;
        setOnClickListener(v->changeDesign(1));
    }

    String designName(){return design.name(getContext());}
    int group(){return design.group();}
    View navigation(Surface host){
        // The album title opens the thumbnails. Personal photos are an album too.
        category=CardGroups.dropdown(host);
        category.setMaxLines(2);
        category.setEllipsize(android.text.TextUtils.TruncateAt.END);
        category.setOnClickListener(v->showGallery());
        androidx.core.view.ViewCompat.addAccessibilityAction(this,host.getString(R.string.card_previous),
            (view,args)->stepFromAccessibility(-1));
        androidx.core.view.ViewCompat.addAccessibilityAction(this,host.getString(R.string.card_next),
            (view,args)->stepFromAccessibility(1));
        updateGallery();
        FrameLayout row=new FrameLayout(host);
        row.addView(category,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        return row;
    }
    private boolean stepFromAccessibility(int step){
        if(!isEnabled()||wrapped())return false;
        String old=designId();
        changeDesign(step);
        return !designId().equals(old);
    }
    CardCatalog.Entry layoutEntry(){return design.download;}
    boolean accepts(CardDesign candidate){return true;}

    // Preserve the saved choice if a particular quote is too long for it.
    void fitCurrentGroup(){
        if(accepts(design))return;
        CardDesign alternative=preferred(group());
        if(alternative!=null)design=alternative;
        else if(accepts(CardDesign.FOX))design=CardDesign.FOX;
        if(accepts(design))Toast.makeText(getContext(),R.string.card_too_long,Toast.LENGTH_SHORT).show();
    }

    void reloadDesigns(){
        designs=CardDesign.available(getContext());
        for(CardDesign candidate:designs)if(candidate.id.equals(design.id)){
            design=candidate;
            updateGallery();
            return;
        }
        CardDesign replacement=preferred(group());
        select(replacement!=null?replacement:CardDesign.FOX);
    }
    String designId(){return design.id;}

    List<CardDesign> backgrounds(){return java.util.Collections.unmodifiableList(designs);}

    void showGallery(){
        if(isEnabled()&&!wrapped()&&getContext() instanceof Surface){
            reloadDesigns();
            CardGallery.show((Surface)getContext(),this,group());
        }
    }

    void refreshPhotos(String id){
        designs=CardDesign.available(getContext());
        for(CardDesign candidate:designs)if(candidate.id.equals(id)){select(candidate);return;}
        select(CardDesign.FOX);
    }

    CardDesign preferred(int group){
        String id=CardDesign.remembered(getContext(),group);
        for(CardDesign d:designs)if(d.group()==group&&d.id.equals(id)&&accepts(d))return d;
        for(CardDesign d:designs)if(d.group()==group&&accepts(d))return d;
        return null;
    }

    void changeDesign(int step){
        int start=designs.indexOf(design);
        for(int i=1;i<designs.size();i++){
            CardDesign next=designs.get(Math.floorMod(start+step*i,designs.size()));
            if(next.group()==group()&&accepts(next)){select(next);return;}
        }
    }

    void select(CardDesign selected){
        if(!isEnabled()||wrapped()||redraw==null)return;
        if(!accepts(selected)){
            Toast.makeText(getContext(),R.string.card_too_long,Toast.LENGTH_SHORT).show();
            return;
        }
        design=selected;
        redraw.run();
        design.remember(getContext());
        announceForAccessibility(designName());
    }

    @Override public boolean onTouchEvent(MotionEvent event){
        if(wrapped()||!isEnabled())return super.onTouchEvent(event);
        float dx=Math.abs(event.getX()-downX),dy=Math.abs(event.getY()-downY);
        switch(event.getActionMasked()){
            case MotionEvent.ACTION_DOWN:
                downX=event.getX();downY=event.getY();
                swiping=canceled=false;
                break;
            case MotionEvent.ACTION_MOVE:
                if(!swiping&&dx>slop&&dx>dy*1.5f){
                    swiping=true;
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                break;
            case MotionEvent.ACTION_UP:
                if(canceled)break;
                if(!swiping&&dx<slop&&dy<slop){
                    if(downX<getWidth()/2f)changeDesign(-1);
                    else performClick();
                }
                else if(dx>Math.max(slop*2,getWidth()/10)&&dx>dy*1.5f)
                    changeDesign(event.getX()<downX?1:-1);
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
                canceled=true;
                break;
        }
        return true;
    }

    Bitmap image(){return art;}

    boolean wrapped(){return false;}

    @Override protected void onMeasure(int width,int height){
        int w=MeasureSpec.getSize(width);
        setMeasuredDimension(w,w*H/W);
    }
    @Override protected void onDraw(Canvas c){
        c.save();
        c.scale(getWidth()/(float)W,getHeight()/(float)H);
        c.drawBitmap(art,0,0,previewPaint);
        c.restore();
    }

    int ink,accent;
    abstract void drawContent(Canvas canvas);

    // Draw on the decoded JPEG, leaving the active card and its saved choice intact.
    void drawPhotoPreview(Bitmap photo){
        CardDesign original=design;
        design=CardDesign.FOX;
        int oldInk=ink,oldAccent=accent;
        try{
            Canvas canvas=new Canvas(photo);
            shadePhoto(canvas,photo);
            drawContent(canvas);
        }finally{
            design=original;
            ink=oldInk;
            accent=oldAccent;
        }
    }

    private void shadePhoto(Canvas c,Bitmap photo){
        boolean light=lightArea(photo,.05f,.58f);
        int shade=light?0x85fff9ee:0x9e091220;
        p.setAlpha(255);
        p.setShader(new LinearGradient(0,.58f*H,0,.81f*H,shade,shade&0x00ffffff,Shader.TileMode.CLAMP));
        c.drawRect(0,0,W,H,p);
        p.setShader(null);
        ink=light?0xff152337:Color.WHITE;
        accent=light?0xff692510:0xffffe0aa;
    }

    Canvas begin(){
        Canvas c=new Canvas(art);
        if(design.photo!=null){
            Bitmap photo=BitmapFactory.decodeFile(design.photo.getPath());
            if(photo!=null){
                p.setAlpha(255);
                c.drawBitmap(photo,null,new Rect(0,0,W,H),p);
                shadePhoto(c,art);
                photo.recycle();
                updateGallery();
                invalidate();
                return c;
            }
            Toast.makeText(getContext(),R.string.read_image_failed,Toast.LENGTH_SHORT).show();
            design=CardDesign.FOX;
        }
        if(design.download!=null){
            Bitmap image=design.download.decode(1);
            if(image!=null){
                c.drawBitmap(image,null,new Rect(0,0,W,H),previewPaint);
                image.recycle();
                ink=design.ink;
                accent=design.accent;
                updateGallery();
                invalidate();
                return c;
            }
            Toast.makeText(getContext(),R.string.card_invalid,Toast.LENGTH_SHORT).show();
            design=CardDesign.FOX;
        }
        BitmapDrawable backdrop=(BitmapDrawable)getContext().getDrawable(design.drawable);
        design.drawIllustration(c,backdrop.getBitmap());
        ink=design.ink;
        accent=design.accent;
        updateGallery();
        invalidate();
        return c;
    }

    private static boolean lightArea(Bitmap image,float top,float bottom){
        int light=0;
        for(int row=0;row<8;row++){
            int y=(int)(image.getHeight()*(top+(bottom-top)*(row+.5f)/8));
            for(int col=0;col<12;col++){
                int x=(int)(image.getWidth()*(col+.5f)/12);
                if(Color.luminance(image.getPixel(x,y))>.4f)light++;
            }
        }
        return light>=60;
    }

    // Reuse the same mask across backgrounds, tinted with the current text colour.
    private Bitmap signature;

    private Bitmap signatureMask(){
        Paint label=new Paint(Paint.ANTI_ALIAS_FLAG);
        label.setTextSize(38.4f);
        String name=getContext().getString(R.string.year_brand);
        int start=55;
        label.setTypeface(LABEL);
        int width=start+4+(int)Math.ceil(label.measureText(name));
        Bitmap mask=Bitmap.createBitmap(width,54,Bitmap.Config.ALPHA_8);
        Canvas canvas=new Canvas(mask);
        Drawable books=getContext().getDrawable(R.drawable.pochitay_bookshelf_foreground).mutate();
        books.setBounds(-20,-14,62,68);
        books.draw(canvas);
        float baseline=27-(label.ascent()+label.descent())/2;
        canvas.drawText(name,start,baseline,label);
        return mask;
    }

    final void drawBrand(Canvas canvas,float centerX,int top){
        if(signature==null)signature=signatureMask();
        p.setColor(ink);
        p.setAlpha(173); // 68% opacity
        canvas.drawBitmap(signature,Math.round(centerX-signature.getWidth()/2f),top,p);
        p.setAlpha(255);
    }
}
