package ru.readex.reader;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

/** Same silhouette throughout process startup, session restoration and first book paint. */
// This in-activity placeholder also covers slow chapter loads after launch. No separate splash Activity.
@android.annotation.SuppressLint({"CustomSplashScreen","ViewConstructor"})
final class LaunchScreen extends TextView {
    private final Surface host;
    private ReadingAppearance palette;
    private LauncherIcon icon;
    private Drawable mark;
    private boolean revealing;

    LaunchScreen(Surface host){
        super(host);
        this.host=host;
        setGravity(Gravity.CENTER);
        setPadding(host.dp(24),host.dp(24),host.dp(24),host.dp(24));
        setTextSize(16);
        loading();
    }

    void loading(){
        animate().cancel();
        revealing=false;
        setAlpha(1f);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        setText(null);
        setContentDescription(getContext().getString(R.string.opening_book));
        setClickable(true);
        setOnClickListener(null);
        refresh();
    }

    void reveal(Runnable ready){
        if(revealing)return;
        revealing=true;
        setClickable(false);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        Runnable finish=()->{
            setVisibility(GONE);
            setAlpha(1f);
            ready.run();
        };
        if(!isShown()||!ValueAnimator.areAnimatorsEnabled())finish.run();
        else animate().alpha(0f).setDuration(160).withEndAction(finish).start();
    }

    void failed(){
        setContentDescription(null);
        setText(R.string.reader_start_failed);
    }

    void refresh(){
        ReadingAppearance next=host.appearance;
        LauncherIcon selected=LauncherIcon.current(host);
        if(next==palette&&selected==icon)return;
        icon=selected;
        palette=next;
        setBackground(next.background(getResources()));
        setTypeface(next.typeface);
        setTextColor(next.ink);
        mark=host.getDrawable(icon.choose(R.drawable.pochitay_bookshelf_foreground,
            R.drawable.pochitay_stack_monochrome,R.drawable.pochitay_open_book_monochrome)).mutate();
        mark.setTint(next.dark?0x50ffffff:0x40000000);
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas){
        if(length()!=0){super.onDraw(canvas);return;}
        int size=Math.min(host.dp(288),Math.min(getWidth(),getHeight()));
        int left=(getWidth()-size)/2,top=(getHeight()-size)/2;
        mark.setBounds(left,top,left+size,top+size);
        mark.draw(canvas);
    }

    // Only the launch transition uses this view. Book loading has its own readiness signal.
    static void enterLibrary(Surface host,FrameLayout root,View book){
        if(!ValueAnimator.areAnimatorsEnabled())return;
        Runnable fade=()->{
            if(host.isFinishing()||host.isDestroyed()||book.getVisibility()==VISIBLE)return;
            LaunchScreen layer=new LaunchScreen(host);
            layer.setClickable(false);
            layer.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            root.addView(layer,new FrameLayout.LayoutParams(-1,-1));
            layer.animate().alpha(0f).setDuration(150).withEndAction(()->root.removeView(layer)).start();
        };
        if(Build.VERSION.SDK_INT>=31){
            host.getSplashScreen().setOnExitAnimationListener(splash->{
                fade.run();
                splash.remove();
                host.getSplashScreen().clearOnExitAnimationListener();
            });
        }else root.post(fade);
    }

    // Before the process starts Android accepts only a resource theme. The first
    // app frame replaces its solid base with the actual texture or custom photo.
    private static int lastTheme;
    static void remember(Surface host){
        if(Build.VERSION.SDK_INT<31||host.appearance==null)return;
        int theme=style(host.appearance,LauncherIcon.current(host));
        if(lastTheme==theme)return;
        try{
            host.getSplashScreen().setSplashScreenTheme(theme);
            lastTheme=theme;
        }catch(RuntimeException unavailable){
            android.util.Log.w("Tapex","Could not update launch theme",unavailable);
        }
    }

    private static int style(ReadingAppearance a,LauncherIcon icon){
        switch(a.theme){
            case "white":return icon.choose(R.style.TapexLaunch_white_bookshelf,R.style.TapexLaunch_white_stack,R.style.TapexLaunch_white_open_book);
            case "cream":return icon.choose(R.style.TapexLaunch_cream_bookshelf,R.style.TapexLaunch_cream_stack,R.style.TapexLaunch_cream_open_book);
            case "sepia":return icon.choose(R.style.TapexLaunch_sepia_bookshelf,R.style.TapexLaunch_sepia_stack,R.style.TapexLaunch_sepia_open_book);
            case "gray":return icon.choose(R.style.TapexLaunch_gray_bookshelf,R.style.TapexLaunch_gray_stack,R.style.TapexLaunch_gray_open_book);
            case "paper":return icon.choose(R.style.TapexLaunch_paper_bookshelf,R.style.TapexLaunch_paper_stack,R.style.TapexLaunch_paper_open_book);
            case "linen":return icon.choose(R.style.TapexLaunch_linen_bookshelf,R.style.TapexLaunch_linen_stack,R.style.TapexLaunch_linen_open_book);
            case "sage":return icon.choose(R.style.TapexLaunch_sage_bookshelf,R.style.TapexLaunch_sage_stack,R.style.TapexLaunch_sage_open_book);
            case "mist":return icon.choose(R.style.TapexLaunch_mist_bookshelf,R.style.TapexLaunch_mist_stack,R.style.TapexLaunch_mist_open_book);
            case "night":return icon.choose(R.style.TapexLaunch_night_bookshelf,R.style.TapexLaunch_night_stack,R.style.TapexLaunch_night_open_book);
            case "dusk":return icon.choose(R.style.TapexLaunch_dusk_bookshelf,R.style.TapexLaunch_dusk_stack,R.style.TapexLaunch_dusk_open_book);
            case "black":return icon.choose(R.style.TapexLaunch_black_bookshelf,R.style.TapexLaunch_black_stack,R.style.TapexLaunch_black_open_book);
            case "console":return icon.choose(R.style.TapexLaunch_console_bookshelf,R.style.TapexLaunch_console_stack,R.style.TapexLaunch_console_open_book);
            default:return a.dark?
                icon.choose(R.style.TapexLaunch_night_bookshelf,R.style.TapexLaunch_night_stack,R.style.TapexLaunch_night_open_book):
                icon.choose(R.style.TapexLaunch_paper_bookshelf,R.style.TapexLaunch_paper_stack,R.style.TapexLaunch_paper_open_book);
        }
    }
}
