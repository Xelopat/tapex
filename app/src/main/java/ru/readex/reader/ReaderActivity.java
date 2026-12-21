package ru.readex.reader;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.graphics.*;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.*;
import android.view.ActionMode;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.PixelCopy;
import android.view.View;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.*;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

public class ReaderActivity extends Surface {
    static final String NEXT_VOLUME_ID="next-volume-id",NEXT_VOLUME_IDS="next-volume-ids",
        NEXT_VOLUME_TITLES="next-volume-titles",QUEUED_TITLE="queued-title";
    static final String OPEN_NOTE="open-note";
    static final int NEXT_VOLUME_RESULT=RESULT_FIRST_USER;
    static final int RECENT_BOOK_RESULT=RESULT_FIRST_USER+1;
    static final String RECENT_BOOK_ID="recent-book-id",RECENT_BOOKS="recent-books",
        RECENT_PATHS="recent-paths";
    private static final String STATE_DENSITY="reader-density";
    private static final String STATE_DISPLAY_SETTLE_UNTIL="reader-display-settle-until";
    private static final long DISPLAY_SETTLE_MS=250;
    static final String HOST="appassets.androidplatform.net";
    static final String ROOT="https://"+HOST;
    private Book book;
    private WebView web;
    private View readerSurface;
    private LaunchScreen openingBook;
    private long openingGeneration;
    private long openedAt;
    private final Runnable openingTimeout=this::showOpeningError;
    private final Handler frameChecks=new Handler(Looper.getMainLooper());
    private long frameCheckGeneration;
    private boolean checkFrameOnFocus,webPaused;
    private int windowDensity;
    private long displaySettleUntil;
    private Runnable pendingWebView;
    private ReadAloudBridge readAloud;
    private PdfRenderer pdf;
    private File pdfCopy, chmCopy;
    private String pdfEntry;
    private long chm;
    private boolean closed;
    private boolean dialogOpen;
    private boolean openingSettings;
    private ReadingStyles styles;
    private volatile String styleKey;

    @Override void refreshAppearance(){
        if(styles==null){super.refreshAppearance();return;}
        String active=styles.active(this,styleKey);
        try{applyAppearance(new JSONObject(active.isEmpty()?"{}":active));}
        catch(org.json.JSONException invalid){super.refreshAppearance();}
    }
    private ReadingBrightness brightness;
    private ReadingPen readingPen;
    private ReadingButtons readingButtons;
    private ReadingStatus readingStatus;
    private ReadingPageTurn pageTurn;
    private static final int PANEL_COLOR=0xff20272e;
    private static final int BOOKMARK_SELECTION_ACTION=0x52444558;
    private int pageTone=PAPER,coverColor=PANEL_COLOR,statusInset,navigationInset,keyboardInset;
    private boolean flowPages;
    private boolean menuExpanded,readerLaunched,readerReady,readerCanScroll,hideStatusBar,hideNavigationBar,leaving;
    private boolean imageFullscreen,configuredStatus,configuredNavigation;
    private SelectionToolbar selectionToolbar;
    private ActionMode readingSelection;
    private boolean readerForeground;
    private boolean sampleWarningPending,hintPending;
    private TextView readingHint;
    private Thread sampleCheck;
    private String readingBackupRevision;
    private ActionMode selectionOnTouchDown;
    private float selectionStartX,selectionStartY;
    private int selectionSlop;
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        openedAt=SystemClock.uptimeMillis();
        windowDensity=getResources().getConfiguration().densityDpi;
        if(state!=null){
            displaySettleUntil=Math.min(state.getLong(STATE_DISPLAY_SETTLE_UNTIL),openedAt+DISPLAY_SETTLE_MS);
            if(state.getInt(STATE_DENSITY,windowDensity)!=windowDensity)
                displaySettleUntil=openedAt+DISPLAY_SETTLE_MS;
        }
        pageTone=appearance.paper;
        Intent intent=getIntent();
        book=new Book(intent.getStringExtra("name"),intent.getStringExtra("location"),"","",
            intent.getLongExtra("modified",-1),intent.getLongExtra("size",-1));
        styles=new ReadingStyles(this);
        styleKey=ReadingStyles.key(book,"");
        if(styles.local(styleKey)){
            refreshAppearance();
            pageTone=appearance.paper;
        }
        readingStatus=new ReadingStatus(this);
        readingBackupRevision=ReadingBackup.lastRestore();
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        FrameLayout root=new FrameLayout(this);readerSurface=root;mount(root,false);
        openingBook=openingBookScreen();
        root.addView(openingBook,new FrameLayout.LayoutParams(-1,-1));
        showOpeningBook();
        if(Build.VERSION.SDK_INT>=33)getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
            android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,this::backFromReader);
        applyOrientation(savedOrientation());
        if(displaySettleUntil>openedAt){
            // Android can relaunch the activity between the size and density changes.
            // Wait before attaching Chromium to avoid drawing into the previous surface.
            pendingWebView=()->{
                if(!readerForeground||isFinishing()||isDestroyed())return;
                pendingWebView=null;
                createReaderWebView(root,true);
                if(web==null)return;
                readingPen.setActive(true);
                readingButtons.resume();
            };
        }else createReaderWebView(root,state!=null);
    }

    @Override protected void onSaveInstanceState(Bundle state){
        state.putInt(STATE_DENSITY,windowDensity);
        state.putLong(STATE_DISPLAY_SETTLE_UNTIL,displaySettleUntil);
        super.onSaveInstanceState(state);
    }

    private void createReaderWebView(FrameLayout root,boolean recreated){
        Intent intent=getIntent();
        web=ReaderWeb.create(()->new WebView(this){
            @Override public ActionMode startActionMode(ActionMode.Callback callback,int type){
                HitTestResult hit=getHitTestResult();
                boolean readerSelection=type==ActionMode.TYPE_FLOATING&&(hit==null||hit.getType()!=HitTestResult.EDIT_TEXT_TYPE);
                return super.startActionMode(readerSelection?withBookmarkAction(callback):callback,type);
            }
        });
        if(web==null){
            openingBook.removeCallbacks(openingTimeout);
            showOpeningError();
            openingBook.setText(R.string.webview_unavailable);
            return;
        }
        web.setBackgroundColor(pageTone);root.addView(web,0);
        if(Build.VERSION.SDK_INT>=29)web.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            if(menuExpanded)updateSliderGestures();
        });
        web.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        readAloud=new ReadAloudBridge(this,web,book.identity,intent.getStringExtra("title"));
        readAloud.setVisible(readerForeground);
        brightness=new ReadingBrightness(this,root,web);
        readingPen=new ReadingPen(this,web,()->readerReady&&readerCanScroll&&!leaving&&!dialogOpen&&readingSelection==null&&hasWindowFocus());
        readingButtons=new ReadingButtons(web,()->readerReady&&readerForeground&&hasWindowFocus()&&
            !leaving&&!openingSettings&&!dialogOpen&&readingSelection==null,()->readerCanScroll,
            ()->!ReadAloudService.reads(book.identity));
        pageTurn=new ReadingPageTurn(this,root,web);
        selectionToolbar=new SelectionToolbar(this,root,web);
        selectionSlop=ViewConfiguration.get(this).getScaledTouchSlop();
        loadCoverColor();
        WebSettings cfg=ReaderWeb.configure(web,true);
        cfg.setTextZoom(100);
        cfg.setOffscreenPreRaster(true);
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView w,WebResourceRequest r) {
                Uri uri=r.getUrl();
                if(r.isForMainFrame() && "https".equals(uri.getScheme()) && HOST.equals(uri.getHost())){
                    if("/reader-ready".equals(uri.getPath())){
                        if(!readerReady){
                            checkFirstSampleOpen();
                            hintPending="1".equals(uri.getQueryParameter("text"))
                                &&!getSharedPreferences("reader-hints",MODE_PRIVATE).getBoolean("controls",false);
                        }
                        readingStatus.opened(book.identity,"1".equals(uri.getQueryParameter("known")));
                        flowPages="1".equals(uri.getQueryParameter("flow"));
                        readerCanScroll="1".equals(uri.getQueryParameter("scrollable"));
                        android.util.Log.d("pochitay","Reader ready in "+(SystemClock.uptimeMillis()-openedAt)+" ms"+
                            ("1".equals(uri.getQueryParameter("prepared"))?" (prepared FB2)":"")+
                            ("1".equals(uri.getQueryParameter("pageLayout"))?" (cached page layout)":""));
                        readerReady=true;
                        if(readerForeground&&surveyStart==0)surveyStart=SystemClock.uptimeMillis();
                        showReadingNotice();
                        if(getIntent().hasExtra(RECENT_BOOKS))
                            web.evaluateJavascript("document.getElementById('recent-books').hidden=false",null);
                        readAloud.refresh();
                        syncReadingClock();
                        showBookFrame();
                    }
                    if(readerReady&&Objects.equals(readingBackupRevision,ReadingBackup.lastRestore())){
                        if("/reader-cycle".equals(uri.getPath())){
                            String event=uri.getQueryParameter("event");
                            if("reread".equals(event)||"reread-finish".equals(event))readingStatus.reread(book.identity);
                            if("finish".equals(event)||"reread-finish".equals(event))
                                readingStatus.markFinished(Collections.singleton(book.identity));
                        }
                        if("/reader-dates".equals(uri.getPath())&&r.hasGesture())
                            ReadingDatesDialog.show(ReaderActivity.this,readingStatus.dates(book.identity));
                    }
                    if("/reader-display".equals(uri.getPath()))showBookFrame();
                    if("/reader-opening".equals(uri.getPath())&&r.hasGesture())showOpeningBook();
                    if("/back".equals(uri.getPath()))exitToLibrary();
                    if("/reader-read".equals(uri.getPath())&&r.hasGesture()){
                        dialogOpen=false;
                        readingStatus.markFinished(Collections.singleton(book.identity));
                    }
                    if("/reader-next-volume".equals(uri.getPath())&&r.hasGesture()){
                        ArrayList<String> choices=getIntent().getStringArrayListExtra(NEXT_VOLUME_IDS);
                        String choice=uri.getQueryParameter("choice");
                        int index=-1;
                        try{index=Integer.parseInt(choice);}catch(NumberFormatException ignored){}
                        if(choices!=null&&index>=0&&index<choices.size()){
                            if("1".equals(uri.getQueryParameter("finished")))readingStatus.markFinished(Collections.singleton(book.identity));
                            leaveReader(NEXT_VOLUME_RESULT,new Intent().putExtra(NEXT_VOLUME_ID,choices.get(index)));
                        }
                    }
                    if("/reader-bars".equals(uri.getPath())){
                        boolean fullscreen="1".equals(uri.getQueryParameter("fullscreen"));
                        if(imageFullscreen!=fullscreen){
                            imageFullscreen=fullscreen;
                            hideStatusBar=configuredStatus||fullscreen;
                            hideNavigationBar=configuredNavigation||fullscreen;
                            applySystemBars();
                            readerSurface.requestApplyInsets();
                        }
                        String paper=uri.getQueryParameter("paper");
                        if(paper!=null&&paper.matches("#[0-9a-f]{6}"))pageTone=Color.parseColor(paper);
                        String auto=uri.getQueryParameter("auto");
                        boolean scrolling=readerForeground&&"scroll".equals(auto);
                        readerSurface.setKeepScreenOn(scrolling||readerForeground&&"1".equals(auto));
                        boolean expanded="1".equals(uri.getQueryParameter("menu"));
                        if(menuExpanded!=expanded){
                            menuExpanded=expanded;
                            updateSliderGestures();
                            pageTurn.clear();
                        }
                        paintStatusIcons();
                        if("1".equals(uri.getQueryParameter("save"))&&r.hasGesture())saveReadingOptions();
                        if("1".equals(uri.getQueryParameter("font"))&&readerReady&&r.hasGesture())
                            web.evaluateJavascript("globalThis.readingOptions?.().options",result->{
                                try{styles.store(styleKey,new JSONObject(result));}
                                catch(org.json.JSONException ignored){}
                            });
                    }
                    if("/reader-selection".equals(uri.getPath())&&readerReady){
                        dialogOpen=true;
                        readingButtons.cancel();
                        selectionToolbar.position(uri);
                    }
                    if("/reader-overlay".equals(uri.getPath())){
                        selectionToolbar.hide();
                        dialogOpen="1".equals(uri.getQueryParameter("open"));
                        if(dialogOpen){
                            readerSurface.setKeepScreenOn(false);
                            readingButtons.cancel();
                            if("1".equals(uri.getQueryParameter("image")))pageTurn.clear();
                        }
                    }
                    if("/reader-settings".equals(uri.getPath())&&r.hasGesture()){
                        dialogOpen=false;
                        openReadingSettings(false,"1".equals(uri.getQueryParameter("text")));
                    }
                    if("/reader-share".equals(uri.getPath())&&r.hasGesture())BookShare.openChooser(ReaderActivity.this,book);
                    if("/reader-tts".equals(uri.getPath())&&r.hasGesture()&&readerReady)readAloud.toggle();
                    if("/reader-speech".equals(uri.getPath())&&r.hasGesture()&&readerReady)
                        readAloud.transport(uri.getQueryParameter("action"));
                    if("/reader-sleep".equals(uri.getPath())&&r.hasGesture()&&readerReady)readAloud.chooseSleepTimer();
                    if("/reader-recent".equals(uri.getPath())&&r.hasGesture()&&readerReady)chooseRecentBook();
                    if("/reader-orientation".equals(uri.getPath())&&r.hasGesture())chooseOrientation(uri.getQueryParameter("mode"));
                    if("/reader-turn".equals(uri.getPath()))beginPageTurn(uri);
                    if("/reader-swipe".equals(uri.getPath())&&readerReady){
                        try{
                            int id=Integer.parseInt(uri.getQueryParameter("id"));
                            String edge=uri.getQueryParameter("edge");
                            if(edge!=null)pageTurn.swipe(id,Integer.parseInt(edge));
                            else pageTurn.release(id,"1".equals(uri.getQueryParameter("commit")));
                        }catch(NumberFormatException ignored){}
                    }
                    if("/reader-turn-interrupt".equals(uri.getPath()))pageTurn.clear();
                    if("/reader-turn-ready".equals(uri.getPath()))finishPageTurn(uri);
                    if("/open-external".equals(uri.getPath())&&r.hasGesture())openExternal(uri.getQueryParameter("url"));
                }
                if(!r.isForMainFrame() && uri.toString().startsWith("blob:"+ROOT+"/")) return false;
                return true;
            }
            @Override public void onReceivedError(WebView view,WebResourceRequest request,WebResourceError error){
                if(request.isForMainFrame())showOpeningError();
            }
            @Override public void onPageFinished(WebView view,String url){
                if(url.startsWith(ROOT+"/reader.html")){
                    syncReadingInsets();
                    paintCoverTheme();
                    syncReadingOptions();
                }
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView w,WebResourceRequest r) {
                Uri u=r.getUrl();
                if(!"https".equals(u.getScheme()) || !HOST.equals(u.getHost()) || !"GET".equals(r.getMethod()))return fail(403);
                String path=u.getPath();
                try {
                    if("/favicon.ico".equals(path))return fail(404);
                    if("/reader-spoken-position-applied".equals(path)){
                        String session=u.getQueryParameter("session");
                        runOnUiThread(()->readAloud.positionApplied(session));
                        return response("text/plain",new ByteArrayInputStream(new byte[0]));
                    }
                    if("/book".equals(path))return response("application/octet-stream",stream());
                    if("/reader-entry-style".equals(path)){
                        String entry=u.getQueryParameter("entry");
                        if(entry==null||entry.isEmpty())return fail(404);
                        String key=ReadingStyles.key(book,entry);
                        styleKey=key;
                        String value=styles.active(ReaderActivity.this,key);
                        return response("application/json",new ByteArrayInputStream(
                            (value.isEmpty()?"{}":value).getBytes(StandardCharsets.UTF_8)));
                    }
                    if("/reader-sync-scope".equals(path)){
                        String hash=u.getQueryParameter("hash");
                        String container=u.getBooleanQueryParameter("member",false)?
                            BookContent.hashForOpening(ReaderActivity.this,book,""):hash;
                        java.util.Set<String> blocked=CloudPrivacy.excluded(ReaderActivity.this);
                        JSONObject roots=CatalogState.read(CloudSync.prefs(ReaderActivity.this),CatalogState.ROOTS);
                        String base=roots.optString(hash,hash);
                        String answer=container+" "+(blocked.contains(hash)||blocked.contains(container)||blocked.contains(base)?"1":"0")+" "+base;
                        return response("text/plain",new ByteArrayInputStream(answer.getBytes(StandardCharsets.US_ASCII)));
                    }
                    if("/reader-content-hash".equals(path)){
                        String entry=u.getQueryParameter("entry");
                        String hash=BookContent.hashForOpening(ReaderActivity.this,book,entry==null?"":entry);
                        return response("text/plain",new ByteArrayInputStream(hash.getBytes(StandardCharsets.US_ASCII)));
                    }
                    if("/pdf/meta".equals(path))return pdfMeta(u.getQueryParameter("entry"));
                    if("/pdf/chunk".equals(path))return pdfChunk(u);
                    if(path!=null && path.startsWith("/pdf/page/"))return pdfPage(Integer.parseInt(path.substring(10)),u.getQueryParameter("entry"));
                    if("/chm/index".equals(path))return chmIndex();
                    if("/chm/file".equals(path))return chmFile(u.getQueryParameter("entry"));
                    if(path==null||path.contains("..")||path.contains("\\"))return fail(404);
                    WebResourceResponse media=ReadingMedia.response(ReaderActivity.this,path);
                    if(media!=null)return media;
                    String mime=path.endsWith(".js")?"application/javascript":path.endsWith(".css")?"text/css":
                        path.endsWith(".html")?"text/html":path.endsWith(".png")?"image/png":
                        path.endsWith(".svg")?"image/svg+xml":path.endsWith(".json")?"application/json":"text/plain";
                    return response(mime,getAssets().open(path.substring(1)));
                } catch(Exception e){android.util.Log.w("Readex","Cannot read book resource",e);return fail(404);}
            }
        });
        // Measure the first page with the saved insets, even before WebView is ready.
        String savedOptions=ReadingSettingsActivity.savedOptions(this);
        if(!savedOptions.isEmpty())try{readBarOptions(new JSONObject(savedOptions));}
        catch(org.json.JSONException ignored){}
        configureReaderInsets(root,recreated,savedOrientation());
    }
    private void showOpeningBook(){
        openingGeneration++;
        openingBook.loading();
        openingBook.setVisibility(View.VISIBLE);
        if(web!=null)web.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        openingBook.removeCallbacks(openingTimeout);
        openingBook.postDelayed(openingTimeout,45000);
    }
    private void showBookFrame(){
        if(openingBook.getVisibility()!=View.VISIBLE)return;
        long generation=openingGeneration;
        web.postVisualStateCallback(generation,new WebView.VisualStateCallback(){
            @Override public void onComplete(long requestId){
                web.postInvalidateOnAnimation();
                web.postOnAnimation(()->{
                    if(openingGeneration==requestId)revealBookFrame();
                });
            }
        });
    }
    private void checkFirstSampleOpen(){
        Boolean known=BookBadges.cached(this,book,readingStatus);
        BookBadges.opened(this,book);
        if(known!=null){
            if(known){sampleWarningPending=true;showReadingNotice();}
            return;
        }
        // ACTION_VIEW and shortcuts can bypass library binding entirely.
        Context context=getApplicationContext();
        Book source=book;
        sampleCheck=new Thread(()->{
            try{
                if(BookSample.detect(context,source,CatalogRules.load(context)))runOnUiThread(()->{
                    sampleWarningPending=true;
                    showReadingNotice();
                });
            }catch(Exception unavailable){ /* Never block reading on the sample check. */ }
        },"book-sample");
        sampleCheck.start();
    }
    private void dismissHint(){
        if(readingHint==null)return;
        ((FrameLayout)readerSurface).removeView(readingHint);
        readingHint=null;
    }
    private void showReadingNotice(){
        if((!sampleWarningPending&&!hintPending)||!readerForeground||leaving||isFinishing()||isDestroyed()||
                openingBook.getVisibility()==View.VISIBLE)return;
        boolean demo=sampleWarningPending;
        sampleWarningPending=hintPending=false;
        dismissHint();
        FrameLayout root=(FrameLayout)readerSurface;
        TextView warning=new TextView(this);
        if(!demo){
            readingHint=warning;
            getSharedPreferences("reader-hints",MODE_PRIVATE).edit().putBoolean("controls",true).apply();
        }
        warning.setText(demo?R.string.demo_warning:R.string.reading_tip);
        warning.setTextSize(15);
        warning.setTypeface(appearance.typeface,demo?Typeface.BOLD:Typeface.NORMAL);
        warning.setGravity(android.view.Gravity.CENTER);
        warning.setTextColor(Color.WHITE);
        warning.setPadding(dp(16),dp(10),dp(16),dp(10));
        android.graphics.drawable.GradientDrawable pill=new android.graphics.drawable.GradientDrawable();
        pill.setColor(demo?0xffb52c32:0xf02a3338);
        pill.setCornerRadius(dp(14));
        warning.setBackground(pill);
        warning.setElevation(dp(4));
        warning.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        FrameLayout.LayoutParams params=new FrameLayout.LayoutParams(-2,-2,
            android.view.Gravity.BOTTOM|android.view.Gravity.CENTER_HORIZONTAL);
        params.setMargins(dp(16),0,dp(16),navigationInset+dp(32));
        root.addView(warning,params);
        warning.postDelayed(()->{
            if(warning.getParent()==root)warning.animate().alpha(0).setDuration(150)
                .withEndAction(()->{
                    root.removeView(warning);
                    if(warning==readingHint)readingHint=null;
                }).start();
        },demo?2350:5200);
    }
    private void revealBookFrame(){
        if(isDestroyed()||isFinishing()||openingBook.getVisibility()!=View.VISIBLE)return;
        openingBook.removeCallbacks(openingTimeout);
        if(readerForeground)brightness.restore();
        web.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        web.postInvalidateOnAnimation();
        openingBook.reveal(()->{
            if(isDestroyed()||isFinishing())return;
            showReadingNotice();
            requestFrameCheck();
        });
    }
    private void requestFrameCheck(){
        checkFrameOnFocus=true;
        checkFrameWhenFocused();
    }
    private void checkFrameWhenFocused(){
        if(!checkFrameOnFocus||!readerReady||!readerForeground||!hasWindowFocus()||
            openingBook.getVisibility()==View.VISIBLE)return;
        checkFrameOnFocus=false;
        long generation=++frameCheckGeneration;
        web.postInvalidateOnAnimation();
        frameChecks.postAtTime(()->copyReaderFrame(generation,false),this,SystemClock.uptimeMillis()+160);
    }
    private boolean canCheckFrame(long generation){
        return generation==frameCheckGeneration&&readerForeground&&hasWindowFocus()&&!leaving&&
            !isFinishing()&&!isDestroyed()&&openingBook.getVisibility()!=View.VISIBLE;
    }
    private void copyReaderFrame(long generation,boolean confirm){
        if(!canCheckFrame(generation)||web.getWidth()<=0||web.getHeight()<=statusInset+navigationInset)return;
        int[] location=new int[2];
        web.getLocationInWindow(location);
        Rect bounds=new Rect(location[0],location[1]+statusInset,
            location[0]+web.getWidth(),location[1]+web.getHeight()-navigationInset);
        Bitmap sample=Bitmap.createBitmap(32,64,Bitmap.Config.ARGB_8888);
        try{
            PixelCopy.request(getWindow(),bounds,sample,result->{
                boolean copied=result==PixelCopy.SUCCESS;
                boolean blank=copied&&isPaperFrame(sample);
                sample.recycle();
                if(!canCheckFrame(generation))return;
                if(blank&&confirm){
                    // Nudge the compositor without discarding the DOM or scrolling to an anchor.
                    if(web.getLayerType()!=View.LAYER_TYPE_SOFTWARE){
                        android.util.Log.d("pochitay","Repainting the live reader after a blank frame");
                        web.setLayerType(View.LAYER_TYPE_SOFTWARE,null);
                    }
                    web.evaluateJavascript("globalThis.repaintReadingViewport?.()",null);
                    web.postInvalidateOnAnimation();
                }else if(blank){
                    web.postVisualStateCallback(generation,new WebView.VisualStateCallback(){
                        @Override public void onComplete(long requestId){
                            if(canCheckFrame(requestId))web.postInvalidateOnAnimation();
                        }
                    });
                    web.postInvalidateOnAnimation();
                    frameChecks.postAtTime(()->copyReaderFrame(generation,true),this,SystemClock.uptimeMillis()+250);
                }
            },frameChecks);
        }catch(IllegalArgumentException notDrawn){
            sample.recycle();
        }
    }
    private boolean isPaperFrame(Bitmap sample){
        int paper=sample.getPixel(0,0);
        if(paper!=pageTone&&paper!=appearance.paper)return false;
        for(int y=0;y<sample.getHeight();y++)
            for(int x=0;x<sample.getWidth();x++)
                if(sample.getPixel(x,y)!=paper)return false;
        return true;
    }
    private void showOpeningError(){
        if(isDestroyed()||isFinishing()||openingBook.getVisibility()!=View.VISIBLE)return;
        openingBook.failed();
        openingBook.setOnClickListener(v->exitToLibrary());
    }
    private ActionMode.Callback2 withBookmarkAction(ActionMode.Callback original){
        return new ActionMode.Callback2(){
            private MenuItem promotedCopy;

            private boolean arrangeActions(Menu menu){
                MenuItem copy=menu.findItem(android.R.id.copy);
                boolean promoted=copy!=null&&copy!=promotedCopy;
                if(promoted){
                    copy.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
                    promotedCopy=copy;
                }
                return addBookmarkItem(menu)||promoted;
            }
            @Override public boolean onCreateActionMode(ActionMode mode,Menu menu){
                if(!original.onCreateActionMode(mode,menu))return false;
                readingSelection=mode;
                readingButtons.cancel();
                arrangeActions(menu);
                return true;
            }
            @Override public boolean onPrepareActionMode(ActionMode mode,Menu menu){
                boolean changed=original.onPrepareActionMode(mode,menu);
                return arrangeActions(menu)||changed;
            }
            @Override public boolean onActionItemClicked(ActionMode mode,MenuItem item){
                if(item.getItemId()==android.R.id.shareText){
                    web.evaluateJavascript("globalThis.sharedPassage?.()",json->{
                        if(readingSelection!=mode||isFinishing()||isDestroyed())return;
                        try{
                            Object value=new org.json.JSONTokener(json).nextValue();
                            if(value instanceof String&&!((String)value).isEmpty()){
                                TextActions.share(ReaderActivity.this,(String)value);
                                mode.finish();
                                return;
                            }
                        }catch(org.json.JSONException ignored){}
                        original.onActionItemClicked(mode,item);
                    });
                    return true;
                }
                if(item.getItemId()!=BOOKMARK_SELECTION_ACTION)return original.onActionItemClicked(mode,item);
                web.evaluateJavascript("globalThis.bookmarkSelectedText?.() ?? false",saved->{
                    if("true".equals(saved)){
                        mode.finish();
                    }
                });
                return true;
            }
            @Override public void onDestroyActionMode(ActionMode mode){
                if(readingSelection==mode)readingSelection=null;
                original.onDestroyActionMode(mode);
            }
            @Override public void onGetContentRect(ActionMode mode,View view,Rect outRect){
                if(original instanceof ActionMode.Callback2)
                    ((ActionMode.Callback2)original).onGetContentRect(mode,view,outRect);
                else super.onGetContentRect(mode,view,outRect);
            }
        };
    }
    private boolean addBookmarkItem(Menu menu){
        if(menu.findItem(BOOKMARK_SELECTION_ACTION)!=null)return false;
        menu.add(Menu.NONE,BOOKMARK_SELECTION_ACTION,Menu.NONE,getString(R.string.add_bookmark))
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_NEVER);
        return true;
    }
    private void configureReaderInsets(View root,boolean recreated,String orientation){
        root.setBackgroundColor(pageTone);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        if(Build.VERSION.SDK_INT>=29){
            getWindow().setStatusBarContrastEnforced(false);
            getWindow().setNavigationBarContrastEnforced(false);
        }
        applySystemBars();
        paintStatusIcons();
        // The reader deliberately uses ADJUST_NOTHING to keep pagination stable.
        // On older versions IME insets are not dispatched separately.
        if(Build.VERSION.SDK_INT<30){
            Rect frame=new Rect();
            int[] xy=new int[2];
            root.getViewTreeObserver().addOnGlobalLayoutListener(()->{
                root.getWindowVisibleDisplayFrame(frame);
                root.getLocationOnScreen(xy);
                int covered=xy[1]+root.getHeight()-frame.bottom;
                setKeyboardInset(covered>navigationInset+dp(48)?covered:0);
            });
        }
        root.setOnApplyWindowInsetsListener((view,insets)->{
            int top,bottom;
            if(Build.VERSION.SDK_INT>=30){
                if(observeButtons(view,insets))paintStatusIcons();
                setKeyboardInset(insets.getInsets(WindowInsets.Type.ime()).bottom);
                int cutout=WindowInsets.Type.displayCutout();
                Insets padding=insets.getInsetsIgnoringVisibility(hideNavigationBar?cutout:cutout|WindowInsets.Type.navigationBars());
                view.setPadding(padding.left,0,padding.right,0);
                bottom=padding.bottom;
                top=insets.getInsetsIgnoringVisibility(hideStatusBar?cutout:cutout|WindowInsets.Type.statusBars()).top;
            }else{
                int left=0,right=0;
                top=bottom=0;
                if(Build.VERSION.SDK_INT>=28&&insets.getDisplayCutout()!=null){
                    android.view.DisplayCutout cutout=insets.getDisplayCutout();
                    left=cutout.getSafeInsetLeft();
                    right=cutout.getSafeInsetRight();
                    bottom=cutout.getSafeInsetBottom();
                    top=cutout.getSafeInsetTop();
                }
                view.setPadding(hideNavigationBar?left:insets.getStableInsetLeft(),0,
                    hideNavigationBar?right:insets.getStableInsetRight(),0);
                if(!hideNavigationBar)bottom=insets.getStableInsetBottom();
                if(!hideStatusBar)top=insets.getStableInsetTop();
            }
            // Paper extends under the bars. Only text and controls need safe insets.
            if(top!=statusInset||bottom!=navigationInset){
                statusInset=top;
                navigationInset=bottom;
                pageTurn.clear();
                if(readerLaunched)syncReadingInsets();
            }
            startReader(recreated,orientation);
            return insets;
        });
        root.addOnLayoutChangeListener(new View.OnLayoutChangeListener(){
            @Override public void onLayoutChange(View view,int l,int t,int r,int b,int oldL,int oldT,int oldR,int oldB){
                if(r<=l||b<=t)return;
                view.removeOnLayoutChangeListener(this);
                startReader(recreated,orientation);
            }
        });
        root.requestApplyInsets();
    }
    private void startReader(boolean recreated,String orientation){
        if(readerLaunched)return;
        readerLaunched=true;
        loadReader(recreated,orientation);
    }
    private void setKeyboardInset(int pixels){
        if(pixels==keyboardInset)return;
        keyboardInset=pixels;
        if(readerLaunched&&web!=null&&!isDestroyed())
            web.evaluateJavascript("globalThis.setKeyboardInset?.("+keyboardInset+")",null);
    }
    private void syncReadingInsets(){
        web.evaluateJavascript("globalThis.setReadingInset?.("+statusInset+","+navigationInset+")",null);
    }
    private void loadReader(boolean recreated,String orientation){
        styleKey=ReadingStyles.key(book,"");
        String id=book.readerId();
        String revision=fileRevision();
        String extension=Book.extension(book.name);
        String preparedKey=!revision.isEmpty()&&("fb2".equals(extension)||"fbz".equals(extension))?id+":"+revision:"";
        ArrayList<String> nextTitles=getIntent().getStringArrayListExtra(NEXT_VOLUME_TITLES);
        String queued=getIntent().getStringExtra(QUEUED_TITLE);
        String note=getIntent().getStringExtra(OPEN_NOTE);
        getIntent().removeExtra(OPEN_NOTE);
        // A changed fragment alone keeps the existing reader document and its in-memory position.
        String backup=readingBackupRevision==null?"":"&backup="+Uri.encode(readingBackupRevision);
        String anchor=note==null?"":"&note="+Uri.encode(note);
        web.loadUrl(ROOT+"/reader.html?lang="+getString(R.string.ui_language_tag)+"&hold="+ViewConfiguration.getLongPressTimeout()+backup+anchor+"#"+Uri.encode(book.name)+"&"+id+"&"+
            Uri.encode(getIntent().getStringExtra("title")==null?book.name:getIntent().getStringExtra("title"))+"&"+
            Uri.encode(getIntent().getStringExtra("author")==null?"":getIntent().getStringExtra("author"))+"&"+
            (recreated||getIntent().getBooleanExtra("resume",false)?"1":"0")+"&"+
            Uri.encode(styles.active(this,styleKey))+"&"+Uri.encode(orientation)+"&"+statusInset+"&"+
            (getIntent().getBooleanExtra("metadataEdited",false)?"1":"0")+"&"+
            Uri.encode(new JSONArray(nextTitles==null?Collections.emptyList():nextTitles).toString())+"&"+
            (readingStatus.isRead(book.identity)?"1":"0")+"&"+preparedKey+"&"+revision+"&"+
            (getIntent().getBooleanExtra("hasBookTitle",false)?"1":"0")+"&"+
            (ReadingDates.complete(readingStatus.dates(book.identity))?"1":"0")+"&"+Uri.encode(queued==null?"":queued)+"&"+navigationInset+"&"+
            Uri.encode(getIntent().getStringExtra("seriesKey")==null?"":getIntent().getStringExtra("seriesKey")));
    }
    private String fileRevision(){
        if(book.isDocument())return "";
        File file=new File(book.location);
        long modified=file.lastModified(),size=file.length();
        return modified>0&&size>0?modified+":"+size:"";
    }
    private void chooseOrientation(String mode){
        dialogOpen=false;
        if(!"portrait".equals(mode)&&!"landscape".equals(mode)&&!"system".equals(mode))return;
        storeOrientation(this,mode);
        applyOrientation(mode);
    }
    private String savedOrientation(){return savedOrientation(this);}
    static String savedOrientation(Context context){
        return context.getSharedPreferences("ReaderActivity",MODE_PRIVATE).getString("orientation","system");
    }
    static void storeOrientation(Context context,String mode){
        context.getSharedPreferences("ReaderActivity",MODE_PRIVATE).edit().putString("orientation",mode).apply();
    }
    static void resetOrientation(Context context){
        context.getSharedPreferences("ReaderActivity",MODE_PRIVATE).edit().remove("orientation").apply();
    }
    private void applyOrientation(String mode){
        int requested="portrait".equals(mode)?ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT:
            "landscape".equals(mode)?ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE:ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED;
        if(getRequestedOrientation()!=requested)setRequestedOrientation(requested);
    }
    private void saveReadingOptions(){
        web.evaluateJavascript("globalThis.readingOptions?.().options",result->{
            if(result==null)return;
            try{
                JSONObject options=new JSONObject(result);
                ReadingThemeSchedule.override(this,options,options.optString("theme").equals(options.optString("nightTheme","night")));
                styles.store(styleKey,options);
                applyAppearance(options);
                applyDeviceOptions(options);
            }
            catch(org.json.JSONException ignored){}
        });
    }
    void openReadingSettings(boolean selectionOnly){openReadingSettings(selectionOnly,false);}
    private void openReadingSettings(boolean selectionOnly,boolean textOnly){
        if(openingSettings)return;
        openingSettings=true;
        readingButtons.cancel();
        web.evaluateJavascript("(globalThis.checkpointReadingPosition?.(),globalThis.readingOptions?.(true))",result->{
            if(isFinishing()||isDestroyed())return;
            try{
                JSONObject request=new JSONObject(result==null?"null":result);
                JSONObject sample=request.optJSONObject("sample");
                startActivity(new Intent(this,ReadingSettingsActivity.class)
                    .putExtra(ReadingSettingsActivity.SELECTION_ONLY,selectionOnly)
                    .putExtra(ReadingSettingsActivity.TEXT_ONLY,textOnly)
                    .putExtra(ReadingStyles.EXTRA,ReadingStyles.key(book,request.optString("entry")))
                    .putExtra("speechText",sample==null?"":sample.optString("text"))
                    .putExtra("speechLanguage",sample==null?"":sample.optString("language"))
                    .putExtra("options",request.getJSONObject("options").toString())
                    .putExtra("defaults",request.getJSONObject("defaults").toString())
                    .putExtra("catalog",request.getJSONObject("catalog").toString())
                    .putExtra(LibraryTransferActivity.BOOK,getIntent().hasExtra(LibraryTransferActivity.BOOK)?
                        getIntent().getStringExtra(LibraryTransferActivity.BOOK):book.json().toString())
                    .putExtra(LibraryTransferActivity.TITLE,request.optString("bookTitle"))
                    .putExtra(LibraryTransferActivity.ENTRY,request.optString("entry"))
                    .putExtra("scrollable",readerCanScroll)
                    .putExtra("penScroll",readerCanScroll&&readingPen.isAvailable())
                    .putExtra("typography",request.optBoolean("typography")));
            }catch(org.json.JSONException e){openingSettings=false;}
        });
    }
    private void syncReadingOptions(){
        String options=styles.active(this,styleKey);
        try{applyDeviceOptions(new JSONObject(options.isEmpty()?"{}":options));}
        catch(org.json.JSONException ignored){applyDeviceOptions(new JSONObject());}
        if(!options.isEmpty())web.evaluateJavascript(
            "globalThis.applyReadingOptions?.(JSON.parse("+JSONObject.quote(options)+"))",null);
    }
    private boolean readBarOptions(JSONObject options){
        boolean both=options.optBoolean("hideSystemBars");
        configuredStatus=options.optBoolean("hideStatusBar",both);
        configuredNavigation=options.optBoolean("hideNavigationBar",both);
        boolean status=configuredStatus||imageFullscreen;
        boolean navigation=configuredNavigation||imageFullscreen;
        boolean changed=status!=hideStatusBar||navigation!=hideNavigationBar;
        hideStatusBar=status;
        hideNavigationBar=navigation;
        return changed;
    }
    private void applyDeviceOptions(JSONObject options){
        readingButtons.configure(options);
        web.setKeepScreenOn(options.optBoolean("keepScreenOn"));
        if(readBarOptions(options)){
            pageTurn.clear();
            applySystemBars();
            readerSurface.requestApplyInsets();
        }
        readingPen.configure(options.optString("penScroll"),
            options.optInt("penHoldSpeed",ReadingPen.DEFAULT_HOLD_SPEED),
            options.optInt("penMotionSensitivity",ReadingPen.DEFAULT_MOTION_SENSITIVITY));
    }
    @Override public boolean dispatchKeyEvent(KeyEvent event){
        if(readingButtons!=null&&readingButtons.dispatch(event))return true;
        return super.dispatchKeyEvent(event);
    }
    private void beginPageTurn(Uri uri){
        try{
            int direction=Integer.parseInt(uri.getQueryParameter("step"));
            int edge=Integer.parseInt(uri.getQueryParameter("edge"));
            String first=uri.getQueryParameter("top"), last=uri.getQueryParameter("bottom");
            if(first==null||last==null)return;
            float top=Float.parseFloat(first),bottom=Float.parseFloat(last);
            if(Math.abs(direction)==1&&Math.abs(edge)==1&&Float.isFinite(top)&&Float.isFinite(bottom))
                pageTurn.start(direction,edge,top,bottom,"1".equals(uri.getQueryParameter("full")));
        }catch(NumberFormatException ignored){}
    }
    private void finishPageTurn(Uri uri){
        try{pageTurn.ready(Integer.parseInt(uri.getQueryParameter("token")),"1".equals(uri.getQueryParameter("changed")));}
        catch(NumberFormatException ignored){}
    }
    private void loadCoverColor(){
        if(!BookCovers.supports(book))return;
        SharedPreferences colors=getSharedPreferences("reader-cover-colors",MODE_PRIVATE);
        String identity=book.identity+"\n"+book.modified+":"+book.size;
        if(Book.extension(book.name).equals("zip"))identity+="\n"+CatalogRules.load(this).extensions;
        String key=UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8)).toString();
        int saved=colors.getInt(key,0);
        if(saved!=0){coverColor=saved;return;}
        new Thread(()->{
            Bitmap cover=BookCovers.load(getApplicationContext(),book,CatalogRules.load(this));
            if(cover==null)return;
            int edge=BookCovers.edgeColor(cover);
            cover.recycle();
            if(edge==0)return;
            colors.edit().putInt(key,edge).apply();
            runOnUiThread(()->{
                if(isDestroyed()||isFinishing())return;
                coverColor=edge;
                paintCoverTheme();
                if(menuExpanded)paintStatusIcons();
            });
        },"readex-cover-color").start();
    }
    private static boolean darkIcons(int color){return Color.luminance(color)>.179f;}
    private void applySystemBars(){
        if(Build.VERSION.SDK_INT<30){paintStatusIcons();return;}
        setBarVisibility(hideStatusBar,hideNavigationBar);
    }
    private void paintCoverTheme(){
        if(coverColor==PANEL_COLOR)return;
        String rgb=String.format(Locale.ROOT,"#%06x",coverColor&0xffffff);
        web.evaluateJavascript("(()=>{const toolbar=document.querySelector('.top-menu');if(!toolbar)return;"+
            "toolbar.style.setProperty('--cover','"+rgb+"')})()",null);
    }
    private void paintStatusIcons(){
        int bar=menuExpanded&&coverColor!=PANEL_COLOR?ReadingAppearance.mix(pageTone,coverColor,.12f):pageTone;
        boolean light=darkIcons(bar),lightNavigation=navigationIcons(readerSurface,pageTone,darkIcons(pageTone));
        readerSurface.setBackgroundColor(pageTone);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        if(Build.VERSION.SDK_INT>=30){
            WindowInsetsController insets=getWindow().getInsetsController();
            int mask=WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS|WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            int flags=(light?WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS:0)|
                (lightNavigation?WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS:0);
            if(insets!=null)insets.setSystemBarsAppearance(flags,mask);
        } else {
            int immersive=(hideStatusBar?View.SYSTEM_UI_FLAG_FULLSCREEN:0)|
                (hideNavigationBar?View.SYSTEM_UI_FLAG_HIDE_NAVIGATION:0)|
                (hideStatusBar||hideNavigationBar?View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY:0);
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION|immersive|
                (light?View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR:0)|(lightNavigation?View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR:0));
        }
    }
    private void openExternal(String address){
        if(address==null)return;
        Uri uri=Uri.parse(address);
        if(uri.getHost()==null||!("https".equalsIgnoreCase(uri.getScheme())||"http".equalsIgnoreCase(uri.getScheme())))return;
        Intent intent=new Intent(Intent.ACTION_VIEW,uri).addCategory(Intent.CATEGORY_BROWSABLE);
        try{startActivity(intent);}catch(ActivityNotFoundException e){Toast.makeText(this,getString(R.string.no_browser),Toast.LENGTH_SHORT).show();}
    }
    private void backFromReader(){
        if(leaving)return;
        if(web==null){exitToLibrary();return;}
        web.evaluateJavascript("globalThis.closeReadingDialog?.()",result->{
            if(!"true".equals(result)&&!isFinishing())exitToLibrary();
        });
    }
    private void chooseRecentBook(){
        ArrayList<String> entries=getIntent().getStringArrayListExtra(RECENT_BOOKS);
        ArrayList<String> paths=getIntent().getStringArrayListExtra(RECENT_PATHS);
        if(leaving||entries==null||paths==null||entries.isEmpty()||entries.size()!=paths.size())return;
        ArrayList<Book> books=new ArrayList<>();
        try{
            for(String entry:entries)books.add(Book.read(new JSONArray(entry)));
        }catch(org.json.JSONException ignored){return;}
        new RecentBooksDialog(this,books,paths,readingStatus,index->leaveReader(RECENT_BOOK_RESULT,
            new Intent().putExtra(RECENT_BOOK_ID,books.get(index).identity))).show();
    }
    private void exitToLibrary(){
        leaveReader(RESULT_CANCELED,null);
    }
    private void leaveReader(int result,Intent next){
        if(leaving)return;
        leaving=true;
        if(next==null)new ReadingSession(this).leave(book.location);
        if(web==null){finish();return;}
        readingPen.setActive(false);
        readingButtons.cancel();
        captureProgress(false,()->{
            if(next!=null)setResult(result,next);
            finish();
        });
    }
    private void captureProgress(boolean paused,Runnable done){
        if(readerReady)CloudSyncJob.enqueue(this);
        String savedRevision=readingBackupRevision;
        String pause=paused?"globalThis.setReaderForeground?.(false);":"";
        web.evaluateJavascript("(()=>{"+pause+"globalThis.checkpointReadingPosition?.();return globalThis.readingProgress?.()})()",result->{
            try{
                int progress=Integer.parseInt(result);
                if(progress>=0&&progress<=100&&Objects.equals(savedRevision,ReadingBackup.lastRestore())){
                    readingStatus.saveProgress(book.identity,progress);
                    ContinueWidget.refresh(this);
                }
            }catch(NumberFormatException ignored){}
            if(done!=null)done.run();
        });
    }
    // The API 33+ callback is registered in onCreate. Older Android calls this override.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Override public void onBackPressed(){backFromReader();}
    private void syncReadingClock(){
        if(web!=null)web.evaluateJavascript("globalThis.setReadingClock?.("+activeAppMillis()+","+readerForeground+")",null);
    }
    private void updateSliderGestures(){
        if(Build.VERSION.SDK_INT<29||web==null)return;
        // The range starts near the left Android Back gesture. Reserve only
        // that end of the visible track, leaving the Home edge to the system.
        int height=web.getHeight();
        web.setSystemGestureExclusionRects(menuExpanded&&height>dp(48)?
            Collections.singletonList(new Rect(dp(16),height-dp(46),dp(64),height-dp(8))):
            Collections.emptyList());
    }

    private boolean systemGesture;
    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN)dismissHint();
        // Keep the entire sequence out of WebView, even before Android claims Home.
        if(action==MotionEvent.ACTION_DOWN){
            View decor=getWindow().getDecorView();
            WindowInsets insets=decor.getRootWindowInsets();
            int bottom=0;
            if(insets!=null&&Build.VERSION.SDK_INT>=30)
                bottom=insets.getInsetsIgnoringVisibility(WindowInsets.Type.mandatorySystemGestures()).bottom;
            else if(insets!=null&&Build.VERSION.SDK_INT>=29)
                bottom=insets.getMandatorySystemGestureInsets().bottom;
            systemGesture=bottom>0&&event.getY()>=decor.getHeight()-bottom;
        }
        if(systemGesture){
            if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL)systemGesture=false;
            return true;
        }
        if(readAloud!=null&&(action==MotionEvent.ACTION_DOWN||action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL))
            readAloud.touch(action==MotionEvent.ACTION_DOWN);
        if(pageTurn!=null)pageTurn.touch(event,flowPages&&readerReady&&!menuExpanded&&
            !dialogOpen&&readingSelection==null);
        if(selectionToolbar!=null)selectionToolbar.touch(event);
        ActionMode selection=selectionTap(event);
        if(selection!=null){
            MotionEvent cancel=MotionEvent.obtain(event);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            dispatchTouchEvent(cancel);
            cancel.recycle();
            if(readingSelection==selection)selection.finish();
            return true;
        }
        if(brightness!=null&&brightness.handle(event,dialogOpen||readingSelection!=null,statusInset,
            cancel->super.dispatchTouchEvent(cancel)))return true;
        return super.dispatchTouchEvent(event);
    }
    private ActionMode selectionTap(MotionEvent event){
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN){
            selectionOnTouchDown=dialogOpen?null:readingSelection;
            selectionStartX=event.getX();
            selectionStartY=event.getY();
        }else if(selectionOnTouchDown!=null){
            float dx=event.getX()-selectionStartX,dy=event.getY()-selectionStartY;
            boolean moved=dx*dx+dy*dy>selectionSlop*selectionSlop;
            if(action==MotionEvent.ACTION_UP){
                ActionMode selection=selectionOnTouchDown;
                selectionOnTouchDown=null;
                if(!moved&&event.getEventTime()-event.getDownTime()<ViewConfiguration.getLongPressTimeout())return selection;
            }else if(moved||action==MotionEvent.ACTION_CANCEL||action==MotionEvent.ACTION_POINTER_DOWN){
                selectionOnTouchDown=null;
            }
        }
        return null;
    }
    private InputStream stream() throws IOException {
        if(!book.isDocument())return new FileInputStream(book.location);
        InputStream input=getContentResolver().openInputStream(Uri.parse(book.location));
        if(input==null)throw new IOException(getString(R.string.file_unavailable));return input;
    }
    private File cache(InputStream source,String suffix) throws IOException {
        File file=File.createTempFile("readex-",suffix,getCacheDir());
        try (InputStream in=source;OutputStream out=new FileOutputStream(file)) {
            byte[] buf=new byte[65536]; int n; long size=0;
            while((n=in.read(buf))!=-1){
                if((size+=n)>512L*1024*1024)throw new IOException(getString(R.string.file_too_large));
                out.write(buf,0,n);
            }
        } catch(IOException e){file.delete();throw e;}
        return file;
    }
    private void preparePdf(String entry) throws IOException {
        if(closed || !book.type().equals(entry==null?"PDF":"ZIP"))throw new IOException();
        if(pdf!=null && Objects.equals(pdfEntry,entry))return;
        if(pdf!=null){pdf.close();pdf=null;}
        if(pdfCopy!=null){pdfCopy.delete();pdfCopy=null;}
        File file=new File(book.location);
        if(entry!=null){
            try(java.util.zip.ZipInputStream zip=new java.util.zip.ZipInputStream(stream())){
                java.util.zip.ZipEntry member;
                while((member=zip.getNextEntry())!=null)
                    if(!member.isDirectory() && member.getName().equals(entry)){
                        pdfCopy=cache(zip,".pdf");break;
                    }
                if(pdfCopy==null)throw new IOException(getString(R.string.archive_pdf_missing));
            }
            file=pdfCopy;
        }else if(book.isDocument())file=pdfCopy=cache(stream(),".pdf");
        ParcelFileDescriptor fd=ParcelFileDescriptor.open(file,ParcelFileDescriptor.MODE_READ_ONLY);
        try {pdf=new PdfRenderer(fd);}catch(IOException|RuntimeException e){fd.close();throw e;}
        pdfEntry=entry;
    }
    private synchronized WebResourceResponse pdfMeta(String entry) throws Exception {
        preparePdf(entry);
        JSONObject meta=new JSONObject().put("count",pdf.getPageCount())
            .put("length",(pdfCopy==null?new File(book.location):pdfCopy).length());
        try(PdfRenderer.Page page=pdf.openPage(0)){meta.put("ratio",(double)page.getHeight()/page.getWidth());}
        return response("application/json",new ByteArrayInputStream(meta.toString().getBytes(StandardCharsets.UTF_8)));
    }
    // Serve only the already opened PDF. The text reader fetches bounded ranges,
    // including for SAF documents and PDFs extracted from an archive.
    private synchronized WebResourceResponse pdfChunk(Uri uri) throws IOException {
        if(closed||pdf==null||!Objects.equals(pdfEntry,uri.getQueryParameter("entry")))return fail(404);
        long start=Long.parseLong(uri.getQueryParameter("start"));
        int size=Integer.parseInt(uri.getQueryParameter("size"));
        if(start<0||size<=0||size>512*1024)return fail(400);
        File file=pdfCopy==null?new File(book.location):pdfCopy;
        try(RandomAccessFile source=new RandomAccessFile(file,"r")){
            if(start>source.length()-size)return fail(400);
            byte[] data=new byte[size];
            source.seek(start);
            source.readFully(data);
            return response("application/octet-stream",new ByteArrayInputStream(data));
        }
    }

    private synchronized WebResourceResponse pdfPage(int index,String entry) throws IOException {
        preparePdf(entry);
        try(PdfRenderer.Page page=pdf.openPage(index)){
            double scale=Math.min(1500.0/page.getWidth(),2000.0/page.getHeight());
            Bitmap bmp=Bitmap.createBitmap(Math.max(1,(int)Math.round(page.getWidth()*scale)),Math.max(1,(int)Math.round(page.getHeight()*scale)),Bitmap.Config.ARGB_8888);
            try {
                bmp.eraseColor(Color.WHITE);
                page.render(bmp,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                ByteArrayOutputStream bytes=new ByteArrayOutputStream();
                bmp.compress(Bitmap.CompressFormat.PNG,100,bytes);
                return response("image/png",new ByteArrayInputStream(bytes.toByteArray()));
            } finally {bmp.recycle();}
        }
    }
    private void prepareChm() throws IOException {
        if(closed||!book.type().equals("CHM"))throw new IOException();
        if(chm!=0)return;
        if(chmCopy!=null)chmCopy.delete();
        File file=chmCopy=cache(stream(),".chm");
        chm=ChmArchive.open(file.getAbsolutePath());
        if(chm==0)throw new IOException(getString(R.string.chm_corrupt));
    }
    private synchronized WebResourceResponse chmIndex() throws IOException {
        prepareChm();
        List<String> files=ChmArchive.entries(chm);
        if(files==null)throw new IOException(getString(R.string.chm_sections_unavailable));
        return response("application/json",new ByteArrayInputStream(new org.json.JSONArray(files).toString().getBytes(StandardCharsets.UTF_8)));
    }
    private synchronized WebResourceResponse chmFile(String entry) throws IOException {
        prepareChm();
        byte[] bytes=entry==null?null:ChmArchive.read(chm,entry);
        return bytes==null?fail(404):response("application/octet-stream",new ByteArrayInputStream(bytes));
    }
    private WebResourceResponse response(String mime,InputStream data){
        WebResourceResponse r=new WebResourceResponse(mime,mime.startsWith("text/")||mime.contains("javascript")?"UTF-8":null,data);
        r.setResponseHeaders(Collections.singletonMap("Cache-Control","no-store"));return r;
    }
    private WebResourceResponse fail(int code){return new WebResourceResponse("text/plain","utf-8",code,"Unavailable",Collections.emptyMap(),new ByteArrayInputStream(new byte[0]));}
    private long surveyStart;
    @Override protected void onPause(){
        if(surveyStart!=0){
            FeedbackSchedule.read(this,SystemClock.uptimeMillis()-surveyStart);
            surveyStart=0;
        }
        CloudSyncJob.readerVisible(false);
        readerForeground=false;
        if(brightness!=null)brightness.cancelTransition();
        if(readAloud!=null)readAloud.setVisible(false);
        if(readerSurface!=null)readerSurface.setKeepScreenOn(false);
        if(selectionToolbar!=null){
            selectionToolbar.invalidate();
            web.evaluateJavascript("globalThis.dismissPassage?.()",null);
        }
        frameCheckGeneration++;
        frameChecks.removeCallbacksAndMessages(this);
        syncReadingClock();
        if(web!=null){
            readingPen.setActive(false);
            readingButtons.pause();
            pageTurn.clear();
            if(!leaving)captureProgress(true,null);
        }
        super.onPause();
    }
    @Override protected void onResume(){
        super.onResume();
        CloudSyncJob.readerVisible(true);
        refreshAppearance();
        readerForeground=true;
        if(readerReady)surveyStart=SystemClock.uptimeMillis();
        showReadingNotice();
        syncReadingClock();
        openingSettings=false;
        if(brightness!=null&&openingBook.getVisibility()!=View.VISIBLE)brightness.restore();
        if(pendingWebView!=null){
            readerSurface.removeCallbacks(pendingWebView);
            readerSurface.postDelayed(pendingWebView,Math.max(0,displaySettleUntil-SystemClock.uptimeMillis()));
        }
        if(web!=null){
            if(webPaused){
                web.onResume();
                webPaused=false;
                requestFrameCheck();
            }
            readAloud.setVisible(true);
            String orientation=savedOrientation();
            applyOrientation(orientation);
            String restored=ReadingBackup.lastRestore();
            if(!Objects.equals(restored,readingBackupRevision)){
                web.evaluateJavascript("globalThis.prepareReadingBackupReload?.()",ignored->{
                    if(!readerForeground||isFinishing()||isDestroyed())return;
                    readingBackupRevision=restored;
                    readerReady=false;
                    showOpeningBook();
                    loadReader(true,orientation);
                });
            }else{
                web.evaluateJavascript("globalThis.setReaderForeground?.(true);globalThis.setReadingOrientation?.("+
                    JSONObject.quote(orientation)+")",ignored->{
                        if(!isFinishing()&&!isDestroyed())readAloud.refresh();
                    });
                syncReadingOptions();
            }
            readingPen.setActive(true);
            readingButtons.resume();
        }
        checkFrameWhenFocused();
    }
    @Override protected void onStop(){
        if(brightness!=null)brightness.stopped();
        if(web!=null){
            web.onPause();
            webPaused=true;
        }
        super.onStop();
    }
    @Override void onThemeClockChanged(){
        ReadingAppearance previous=appearance;
        super.onThemeClockChanged();
        if(web!=null&&previous!=appearance)syncReadingOptions();
    }
    @Override public void onWindowFocusChanged(boolean hasFocus){
        super.onWindowFocusChanged(hasFocus);
        if(!hasFocus){
            if(readingPen!=null)readingPen.stopScroll();
            if(readingButtons!=null)readingButtons.loseFocus();
        }else if(web!=null){
            if(readerReady){paintStatusIcons();web.postInvalidateOnAnimation();}
            checkFrameWhenFocused();
        }
    }
    @Override protected void onDestroy(){
        if(sampleCheck!=null)sampleCheck.interrupt();
        frameCheckGeneration++;
        frameChecks.removeCallbacksAndMessages(this);
        openingBook.removeCallbacks(openingTimeout);
        openingBook.animate().cancel();
        if(pendingWebView!=null)readerSurface.removeCallbacks(pendingWebView);
        if(web!=null){
            pageTurn.clear();
            brightness.close();
            readAloud.close();
            web.destroy();
        }
        synchronized(this){
            closed=true;
            if(pdf!=null)pdf.close();
            if(pdfCopy!=null)pdfCopy.delete();
            if(chm!=0)ChmArchive.close(chm);
            if(chmCopy!=null)chmCopy.delete();
        }
        super.onDestroy();
    }
}
