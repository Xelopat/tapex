package ru.readex.reader;

import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.List;
import java.util.function.Consumer;

@android.annotation.SuppressLint("ViewConstructor") // Created in code with its host, never inflated from XML.
final class LibraryCoverTile extends LinearLayout {
    private final Surface host;
    private final FrameLayout jacket;
    private final WidthCropCover cover;
    private final ImageView selection,disclosure,star,copyBadge;
    private final ImageButton actions;
    private final TextView byline;
    private final CoverLabel coverTitle,coverAuthor;
    private final LinearLayout placeholder;
    private final GradientDrawable cloth=new GradientDrawable();
    private final View imprint;
    private int clothColor;
    private static final int[] CLOTH={0xff258574,0xffad5c48,0xff87649e,0xffbf892f,0xff4076a0};
    private final QueueTitle heading;
    private boolean secondaryHeading;
    final BookBadges badges;

    // Pin metadata to the same leading edge in the RU/EN catalogue while
    // retaining RTL shaping and numeric order within Arabic and Hebrew fields.
    static String shelfText(String value){
        if(value==null||!android.text.TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(value,0,value.length()))return value;
        return android.text.BidiFormatter.getInstance(false).unicodeWrap(value);
    }

    @android.annotation.SuppressLint("ViewConstructor") // Created in code with its host, never inflated from XML.
    static final class QueueTitle extends LinearLayout {
        private final TextView title,number;
        QueueTitle(Surface host,TextView title){
            super(host);
            this.title=title;
            setBaselineAligned(false);
            // Reserve room for the badge before ellipsizing long titles.
            addView(title,new LayoutParams(-2,-2,1));
            number=new TextView(host);
            host.themedText(number,Surface.GREEN,Typeface.BOLD);
            number.setTextSize(10);
            number.setGravity(Gravity.CENTER);
            number.setIncludeFontPadding(false);
            number.setMinWidth(host.dp(17));
            number.setPadding(host.dp(3),0,host.dp(3),0);
            number.setSingleLine();
            number.setMinHeight(host.dp(17));
            host.bindAppearance(number,a->{
                GradientDrawable disk=new GradientDrawable();
                disk.setCornerRadius(host.dp(20));
                disk.setColor(ReadingAppearance.mix(a.paper,a.accent,.14f));
                number.setBackground(disk);
            });
            LayoutParams params=new LayoutParams(-2,-2);
            params.setMarginStart(host.dp(5));
            params.topMargin=host.dp(2);
            addView(number,params);
        }
        void bind(String name,Integer rank){
            title.setText(shelfText(name));
            number.setVisibility(rank==null?GONE:VISIBLE);
            if(rank!=null){
                number.setText(String.valueOf(rank));
                number.setContentDescription(getResources().getString(R.string.queue_number,rank));
            }
        }
    }
    private final ProgressBar progress;
    private final GradientDrawable backdrop=new GradientDrawable();
    private CoverStack collectionCovers;
    private boolean selected,collection,plainCloud;

    LibraryCoverTile(Surface host){
        super(host);
        this.host=host;
        setOrientation(VERTICAL);
        setGravity(Gravity.TOP);
        setFocusable(true);
        setClickable(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);

        jacket=new FrameLayout(host){
            @Override protected void onMeasure(int widthSpec,int heightSpec){
                int width=MeasureSpec.getSize(widthSpec);
                int bottom=host.dp(badges.hasBadge()?33:13);
                if(placeholder.getPaddingBottom()!=bottom)placeholder.setPadding(host.dp(9),host.dp(33),host.dp(9),bottom);
                super.onMeasure(widthSpec,MeasureSpec.makeMeasureSpec(Math.round(width*1.46f),MeasureSpec.EXACTLY));
            }
        };
        backdrop.setCornerRadius(host.dp(8));
        jacket.setBackground(backdrop);
        jacket.setClipToOutline(true);
        addView(jacket,new LayoutParams(-1,-2));

        placeholder=new LinearLayout(host);
        placeholder.setOrientation(VERTICAL);
        placeholder.setGravity(Gravity.CENTER_HORIZONTAL);
        placeholder.setBackground(cloth);
        placeholder.setPadding(host.dp(9),host.dp(35),host.dp(9),host.dp(13));
        placeholder.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        coverTitle=new CoverLabel(host,9,18,5);
        coverTitle.setTypeface(Typeface.SERIF,Typeface.BOLD);
        placeholder.addView(coverTitle,new LayoutParams(-1,0,1.7f));
        imprint=new View(host);
        LayoutParams rule=new LayoutParams(host.dp(22),host.dp(2));
        rule.topMargin=rule.bottomMargin=host.dp(5);
        placeholder.addView(imprint,rule);
        coverAuthor=new CoverLabel(host,9,13,2);
        placeholder.addView(coverAuthor,new LayoutParams(-1,0,1));
        jacket.addView(placeholder,new FrameLayout.LayoutParams(-1,-1));
        cover=new WidthCropCover(host);
        jacket.addView(cover,new FrameLayout.LayoutParams(-1,-1));
        copyBadge=addCopyBadge(host,jacket,true);
        badges=new BookBadges(host,true);
        FrameLayout.LayoutParams badgeParams=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.START);
        badgeParams.setMarginStart(host.dp(5));
        badgeParams.bottomMargin=host.dp(8);
        jacket.addView(badges,badgeParams);

        progress=new ProgressBar(host,null,android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setMinimumHeight(0);
        progress.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        jacket.addView(progress,new FrameLayout.LayoutParams(-1,host.dp(4),Gravity.BOTTOM));
        host.bindAppearance(progress,a->{
            progress.setProgressTintList(ColorStateList.valueOf(a.accent));
            progress.setProgressBackgroundTintList(ColorStateList.valueOf(ReadingAppearance.mix(a.paper,a.muted,.32f)));
        });

        actions=new ImageButton(host);
        actions.setScaleType(ImageView.ScaleType.CENTER);
        actions.setImageResource(R.drawable.library_more);
        actions.setImageTintList(ColorStateList.valueOf(Color.WHITE));
        actions.setPadding(0,0,0,0);
        actions.setStateListAnimator(null);
        actions.setBackground(cornerControl(0xb7232926));
        jacket.addView(actions,new FrameLayout.LayoutParams(host.dp(44),host.dp(44),Gravity.TOP|Gravity.END));

        selection=new ImageView(host);
        selection.setScaleType(ImageView.ScaleType.CENTER);
        selection.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        jacket.addView(selection,new FrameLayout.LayoutParams(host.dp(44),host.dp(44),Gravity.TOP|Gravity.END));

        star=new ImageView(host);
        star.setImageResource(R.drawable.library_star);
        star.setScaleType(ImageView.ScaleType.CENTER);
        star.setBackground(cornerControl(0xe2232926));
        star.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        jacket.addView(star,new FrameLayout.LayoutParams(host.dp(44),host.dp(44),Gravity.TOP|Gravity.START));
        disclosure=new ImageView(host);
        disclosure.setScaleType(ImageView.ScaleType.CENTER);
        disclosure.setImageResource(R.drawable.library_disclosure);
        disclosure.setImageTintList(ColorStateList.valueOf(Color.WHITE));
        disclosure.setBackground(cornerControl(0xb7232926));
        disclosure.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        disclosure.setVisibility(GONE);
        jacket.addView(disclosure,new FrameLayout.LayoutParams(host.dp(44),host.dp(44),Gravity.TOP|Gravity.END));

        TextView title=text(14,Surface.INK,Typeface.BOLD);
        title.setLines(getResources().getConfiguration().fontScale>=1.4f?3:2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setGravity(Gravity.TOP|Gravity.START);
        heading=new QueueTitle(host,title);
        host.bindAppearance(title,a->{
            title.setTextColor(secondaryHeading?a.muted:a.ink);
            title.setTypeface(a.typeface,secondaryHeading?Typeface.NORMAL:Typeface.BOLD);
            title.setTextSize(secondaryHeading?12:14);
        });
        LayoutParams params=new LayoutParams(-2,-2);
        params.topMargin=host.dp(6);
        addView(heading,params);
        byline=text(12,Surface.MUTED,Typeface.NORMAL);
        byline.setMaxLines(2);
        byline.setEllipsize(TextUtils.TruncateAt.END);
        addView(byline,new LayoutParams(-1,-2));
        host.bindAppearance(this,this::paint);
    }

    private TextView text(int size,int role,int weight){
        TextView view=new TextView(host);
        view.setTextSize(size);
        view.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        host.themedText(view,role,weight);
        return view;
    }

    private RippleDrawable cornerControl(int color){
        GradientDrawable disk=new GradientDrawable();
        disk.setShape(GradientDrawable.OVAL);
        disk.setColor(color);
        int margin=host.dp(8);
        return new RippleDrawable(ColorStateList.valueOf(0x66ffffff),new InsetDrawable(disk,margin),null);
    }

    private void paint(ReadingAppearance appearance){
        int tint=collection?Color.TRANSPARENT:ReadingAppearance.mix(appearance.control,appearance.accent,.09f);
        backdrop.setColor(tint);
        if(!collection){
            int paper=ReadingAppearance.mix(appearance.paper,clothColor,appearance.dark?.32f:.22f);
            cloth.setColor(paper);
            coverTitle.setTextColor(appearance.ink);
            coverAuthor.setTextColor(ReadingAppearance.mix(appearance.ink,paper,.16f));
            imprint.setBackgroundColor(ReadingAppearance.mix(appearance.ink,clothColor,.55f));
        }
        cover.setBackgroundColor(tint);
        backdrop.setStroke(selected&&!collection?host.dp(2):0,appearance.accent);
        selection.setBackground(cornerControl(selected?appearance.accent:0xb7232926));
        selection.setImageTintList(ColorStateList.valueOf(selected?appearance.paper:Color.WHITE));
        if(!collection&&star.getVisibility()==VISIBLE){
            if(plainCloud)star.setImageTintList(ColorStateList.valueOf(appearance.accent));
            else paintCloudBadge(appearance);
        }
    }

    void bind(Book book,Integer rank,String description,int percent,boolean selecting,boolean checked,boolean synced,CoverLoader covers,CatalogRules rules,
              Runnable activate,Runnable select,Consumer<View> menu){
        collection=false;
        boolean remote=book instanceof CloudLibrary.Remote;
        plainCloud=remote&&((CloudLibrary.Remote)book).preview.isEmpty();
        star.setVisibility(remote?VISIBLE:GONE);
        if(remote){
            star.setBackground(null);
            star.setImageResource(((CloudLibrary.Remote)book).downloadable?R.drawable.library_cloud:R.drawable.library_file);
        }
        placeholder.setVisibility(VISIBLE);
        disclosure.setVisibility(GONE);
        if(collectionCovers!=null)collectionCovers.setVisibility(GONE);
        String name=book.displayTitle();
        String progressLabel=percent==100?host.getString(R.string.finished):percent<0?"":percent+"%";
        cover.onCover=loaded->{
            boolean generated=!loaded&&!remote;
            String detail=description.equals(book.author)||description.isEmpty()?book.type():description;
            secondaryHeading=generated&&detail.equals(book.type());
            host.repaint(heading.title);
            if(generated&&percent>0)detail+=", "+progressLabel;
            heading.bind(generated?detail:name,rank);
            byline.setVisibility(generated?GONE:VISIBLE);
            byline.setText(generated?"":shelfText(description));
        };
        if(plainCloud)cover.onCover.accept(false);
        String spokenName=rank==null?name:name+", "+host.getString(R.string.queue_number,rank);
        byline.setMaxLines(2);
        copyBadge.setVisibility(synced?VISIBLE:GONE);
        clothColor=CLOTH[Math.floorMod((book.series.isEmpty()?name:book.seriesKey()).hashCode(),CLOTH.length)];
        imprint.setVisibility(name.length()>24?GONE:VISIBLE);
        coverTitle.bind(name);
        coverAuthor.bind(book.author.isEmpty()?book.type():book.author);
        progress.setProgress(Math.max(0,percent));
        progress.setVisibility(percent>0?VISIBLE:GONE);
        selected=selecting&&checked;
        setActivated(selected);
        String spoken=spokenName+", "+description+(progressLabel.isEmpty()?"":", "+progressLabel);
        setContentDescription(synced?spoken+", "+host.getString(R.string.sync_copy):spoken);
        if(Build.VERSION.SDK_INT>=30)setStateDescription(selecting?host.getString(checked?R.string.book_selected:R.string.book_not_selected):null);
        actions.setVisibility(menu==null?GONE:VISIBLE);
        if(menu!=null){
            String label=host.getString(R.string.actions_for_book,name);
            actions.setContentDescription(label);
            actions.setTooltipText(label);
            actions.setOnClickListener(menu::accept);
        }else actions.setOnClickListener(null);
        selection.setVisibility(selecting?VISIBLE:GONE);
        selection.setImageResource(checked?R.drawable.library_checked:R.drawable.library_unchecked);
        setOnClickListener(view->activate.run());
        setOnLongClickListener(view->{select.run();return true;});
        paint(host.appearance);
        if(plainCloud){
            cover.setTag(null);
            cover.setImageDrawable(null);
            cover.setVisibility(GONE);
            return;
        }
        covers.bind(cover,book,rules);
    }

    private void paintCloudBadge(ReadingAppearance a){
        GradientDrawable label=new GradientDrawable();
        label.setCornerRadius(host.dp(6));
        label.setColor(a.paper);
        star.setBackground(new InsetDrawable(label,host.dp(9)));
        star.setImageTintList(ColorStateList.valueOf(a.accent));
    }

    // A non-interactive status mark, kept separate from the download action.
    static ImageView addCopyBadge(Surface host,FrameLayout parent,boolean grid){
        ImageView mark=new ImageView(host);
        mark.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        mark.setImageResource(R.drawable.library_cloud_copy);
        mark.setImageTintList(ColorStateList.valueOf(0xeaffffff));
        GradientDrawable plate=new GradientDrawable();
        plate.setCornerRadius(host.dp(5));
        plate.setColor(0x92202529);
        mark.setBackground(plate);
        int padding=host.dp(2),size=host.dp(grid?21:18);
        mark.setPadding(padding,padding,padding,padding);
        FrameLayout.LayoutParams params=new FrameLayout.LayoutParams(size,size,
            grid?Gravity.TOP|Gravity.START:Gravity.BOTTOM|Gravity.END);
        if(grid){params.topMargin=host.dp(7);params.setMarginStart(host.dp(7));}
        mark.setVisibility(GONE);
        parent.addView(mark,params);
        return mark;
    }
    static CharSequence withCopy(Surface host,String label){
        return cloudIcon(host,label,R.drawable.library_cloud_copy,host.appearance.muted,15);
    }
    static CharSequence withCloudCount(Surface host,String label,int missing){
        if(missing==0)return label;
        return cloudIcon(host,label,R.drawable.library_cloud,host.appearance.accent,16)
            .append("\u00a0").append(Integer.toString(missing));
    }
    private static android.text.SpannableStringBuilder cloudIcon(Surface host,String label,int drawable,int color,int size){
        Drawable icon=host.getDrawable(drawable).mutate();
        icon.setTint(color);
        icon.setBounds(0,0,host.dp(size),host.dp(size));
        android.text.SpannableStringBuilder out=new android.text.SpannableStringBuilder(label).append("   ");
        out.append("\uFFFC",new android.text.style.ImageSpan(icon,Build.VERSION.SDK_INT>=29?
            android.text.style.DynamicDrawableSpan.ALIGN_CENTER:android.text.style.DynamicDrawableSpan.ALIGN_BOTTOM),
            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return out;
    }

    void bindCollection(String name,boolean group,String specialKey,List<Book> books,boolean selecting,int selectedCount,CoverLoader covers,CatalogRules rules,
                        Runnable open,Runnable longOpen){
        collection=true;
        copyBadge.setVisibility(GONE);
        badges.reset();
        boolean special=specialKey!=null;
        int local=0;
        for(Book b:books)if(!(b instanceof CloudLibrary.Remote))local++;
        selected=selecting&&selectedCount>0&&selectedCount==local;
        setActivated(selected);
        cover.onCover=null;
        secondaryHeading=false;
        host.repaint(heading.title);
        byline.setVisibility(VISIBLE);
        heading.bind(name,null);
        String kind=host.getString(group?R.string.group:R.string.series);
        String count=host.getString(group?R.string.books_count:R.string.volumes_count,books.size());
        String summary=selectedCount>0?host.getString(R.string.collection_selected_count,count,selectedCount):count;
        int missing=books.size()-local;
        byline.setMaxLines(missing>0||getResources().getConfiguration().fontScale>=1.4f?2:1);
        byline.setText(selectedCount>0&&!selected?selectedCount+"/"+local:
            special?count:withCloudCount(host,host.getString(R.string.library_cover_collection,kind,books.size()),missing));
        if(missing>0)summary+=", "+host.getString(R.string.cloud_volumes,missing);
        setContentDescription(name+", "+(special?"":kind+", ")+summary);
        if(Build.VERSION.SDK_INT>=30)setStateDescription(selecting?host.getString(selected?R.string.book_selected:R.string.book_not_selected):null);
        placeholder.setVisibility(GONE);
        cover.setTag(null);
        cover.setImageDrawable(null);
        cover.setVisibility(GONE);
        progress.setVisibility(GONE);
        selection.setVisibility(selecting&&local>0?VISIBLE:GONE);
        selection.setImageResource(selected?R.drawable.library_checked:R.drawable.library_unchecked);
        actions.setVisibility(GONE);
        actions.setOnClickListener(null);
        if(collectionCovers==null){
            collectionCovers=new CoverStack(host);
            jacket.addView(collectionCovers,new FrameLayout.LayoutParams(-1,-1));
        }
        collectionCovers.setVisibility(books.isEmpty()?GONE:VISIBLE);
        if(!books.isEmpty())collectionCovers.bind(books,covers,rules);
        else{
            clothColor=CLOTH[Math.floorMod(name.hashCode(),CLOTH.length)];
            imprint.setVisibility(name.length()>24?GONE:VISIBLE);
            placeholder.setVisibility(VISIBLE);
            coverTitle.bind(name);
            coverAuthor.bind(count);
        }
        disclosure.setVisibility(selecting?GONE:VISIBLE);
        boolean smart=SmartShelves.isSmart(specialKey);
        star.setBackground(cornerControl(0xe2232926));
        star.setImageResource(smart?R.drawable.library_search:R.drawable.library_star);
        star.setImageTintList(smart?android.content.res.ColorStateList.valueOf(android.graphics.Color.WHITE):null);
        star.setVisibility(smart||LibraryShelves.FAVORITES.equals(specialKey)?VISIBLE:GONE);
        star.bringToFront();
        disclosure.bringToFront();
        selection.bringToFront();
        setOnClickListener(view->open.run());
        setOnLongClickListener(view->{longOpen.run();return true;});
        paint(host.appearance);
    }

    // Never let autosize enlarge a short, single word by splitting it
    // across several lines. Long filenames may still need the full space.
    private static final class CoverLabel extends TextView {
        private final int lines;
        CoverLabel(Surface host,int small,int large,int lines){
            super(host);
            this.lines=lines;
            setAutoSizeTextTypeUniformWithConfiguration(small,large,1,android.util.TypedValue.COMPLEX_UNIT_DIP);
            setGravity(Gravity.CENTER);
            setEllipsize(TextUtils.TruncateAt.END);
        }
        void bind(String text){
            setMaxLines(text.length()<=14&&!text.contains(" ")?1:lines);
            setText(text);
        }
    }

    private static final class WidthCropCover extends ImageView {
        java.util.function.Consumer<Boolean> onCover;
        WidthCropCover(Surface host){
            super(host);
            setScaleType(ScaleType.MATRIX);
            setCropToPadding(true);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override public void setImageBitmap(Bitmap bitmap){
            super.setImageBitmap(bitmap);
            if(onCover!=null)onCover.accept(bitmap!=null);
            fitCoverWidth();
        }

        @Override protected void onSizeChanged(int width,int height,int oldWidth,int oldHeight){
            super.onSizeChanged(width,height,oldWidth,oldHeight);
            fitCoverWidth();
        }

        private void fitCoverWidth(){
            Drawable drawable=getDrawable();
            if(drawable==null||getWidth()==0||drawable.getIntrinsicWidth()<=0||drawable.getIntrinsicHeight()<=0)return;
            float scale=(float)getWidth()/drawable.getIntrinsicWidth();
            float top=(getHeight()-drawable.getIntrinsicHeight()*scale)/2;
            Matrix fit=new Matrix();
            fit.setScale(scale,scale);
            fit.postTranslate(0,top);
            setImageMatrix(fit);
        }
    }

    @android.annotation.SuppressLint("ViewConstructor") // Created in code with its host, never inflated from XML.
    static final class MiniCover extends ImageView {
        MiniCover(Surface host){
            super(host);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            setScaleType(ScaleType.FIT_XY);
            setImageResource(R.drawable.cover_placeholder);
            host.bindAppearance(this,a->{
                setBackgroundColor(a.control);
                setImageTintList(ColorStateList.valueOf(a.ink));
            });
        }
    }

    @android.annotation.SuppressLint("ViewConstructor") // Created in code with its host, never inflated from XML.
    static final class CoverStack extends ViewGroup {
        private final boolean small,diagonal;
        private final ImageView front,back;
        private final MiniCover fallback;

        CoverStack(Surface host){this(host,false);}
        CoverStack(Surface host,boolean small){this(host,small,false);}
        static CoverStack forReview(Surface host){return new CoverStack(host,true,true);}
        private CoverStack(Surface host,boolean small,boolean diagonal){
            super(host);
            this.small=small;
            this.diagonal=diagonal;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            back=new ImageView(host);
            front=new ImageView(host){
                @Override public void setImageBitmap(Bitmap bitmap){
                    super.setImageBitmap(bitmap);
                    fallback.setVisibility(bitmap==null?VISIBLE:GONE);
                }
            };
            addCard(host,back);
            FrameLayout jacket=addCard(host,front);
            fallback=new MiniCover(host);
            jacket.addView(fallback,new FrameLayout.LayoutParams(-1,-1));
        }

        private FrameLayout addCard(Surface host,ImageView image){
            FrameLayout frame=new FrameLayout(host);
            GradientDrawable edge=new GradientDrawable();
            edge.setCornerRadius(host.dp(small?3:5));
            frame.setBackground(edge);
            frame.setClipToOutline(true);
            host.bindAppearance(frame,a->edge.setColor(ReadingAppearance.mix(a.paper,a.accent,image==back?.28f:.11f)));
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            if(image==back){
                image.setColorFilter(0x33000000,android.graphics.PorterDuff.Mode.SRC_ATOP);
            }
            frame.addView(image,new FrameLayout.LayoutParams(-1,-1));
            addView(frame);
            return frame;
        }

        void bind(List<Book> books,CoverLoader covers,CatalogRules rules){
            getChildAt(0).setVisibility(books.size()>1?VISIBLE:GONE);
            if(books.size()>1)covers.bind(back,books.get(1),rules);
            else{
                back.setTag(null);
                back.setImageBitmap(null);
                back.setVisibility(INVISIBLE);
            }
            covers.bind(front,books.get(0),rules);
        }

        @Override protected void onMeasure(int widthSpec,int heightSpec){
            int width=MeasureSpec.getSize(widthSpec),height=MeasureSpec.getSize(heightSpec);
            // The review offsets two equal covers. Library stacks still
            // peek out at the side, inset at both ends.
            int cardWidth=Math.round(width*(small?.80f:.76f));
            int cardHeight=Math.round(height*(small?.85f:.76f));
            measureCard(getChildAt(1),cardWidth,cardHeight);
            measureCard(getChildAt(0),diagonal?cardWidth:Math.round(cardWidth*.87f),
                diagonal?cardHeight:Math.round(cardHeight*.87f));
            setMeasuredDimension(width,height);
        }

        private void measureCard(View card,int width,int height){
            card.measure(MeasureSpec.makeMeasureSpec(width,MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height,MeasureSpec.EXACTLY));
        }

        @Override protected void onLayout(boolean changed,int left,int top,int right,int bottom){
            int width=right-left,height=bottom-top;
            View rear=getChildAt(0),first=getChildAt(1);
            if(diagonal&&rear.getVisibility()==VISIBLE){
                int inset=Math.round(height*.02f);
                place(rear,width-rear.getMeasuredWidth(),inset);
                place(first,0,height-inset-first.getMeasuredHeight());
                return;
            }
            int inset=small?0:Math.round(width*.035f);
            place(rear,width-inset-rear.getMeasuredWidth(),(height-rear.getMeasuredHeight())/2);
            place(first,rear.getVisibility()==GONE?(width-first.getMeasuredWidth())/2:inset,
                (height-first.getMeasuredHeight())/2);
        }

        private void place(View card,int x,int y){
            card.layout(x,y,x+card.getMeasuredWidth(),y+card.getMeasuredHeight());
        }
    }
}
