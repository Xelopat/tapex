package ru.readex.reader;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.TypefaceSpan;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.Window;
import android.view.WindowManager;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.AbsListView;
import android.widget.CheckedTextView;
import android.widget.FrameLayout;
import android.widget.Switch;
import android.widget.TextView;

import org.json.JSONException;
import org.json.JSONObject;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;

class Surface extends Activity {
    static final int PAPER = Color.rgb(245,248,249), INK = Color.rgb(25,36,44),
        MUTED = Color.rgb(77,92,102), GREEN = Color.rgb(36,86,113);
    ReadingAppearance appearance;
    private static final int PICK_CARD_PHOTO=0x5ca1;
    private static final int SAVE_QUOTE_IMAGE=0x5ca2;
    private static final int TRANSLATE_WORD=0x5ca3;
    private static final int PICK_DICTIONARY=0x5ca4;
    private Consumer<android.net.Uri> dictionaryTarget;
    private Consumer<String> translationTarget;
    private Consumer<Boolean> legacyGalleryRequest;

    void requestQuoteGallery(Consumer<Boolean> result){
        if(Build.VERSION.SDK_INT>=29||checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                ==android.content.pm.PackageManager.PERMISSION_GRANTED){
            result.accept(true);
            return;
        }
        legacyGalleryRequest=result;
        requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE},SAVE_QUOTE_IMAGE);
    }

    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] grants){
        super.onRequestPermissionsResult(code,permissions,grants);
        if(code!=SAVE_QUOTE_IMAGE||legacyGalleryRequest==null)return;
        Consumer<Boolean> result=legacyGalleryRequest;
        legacyGalleryRequest=null;
        result.accept(grants.length>0&&grants[0]==android.content.pm.PackageManager.PERMISSION_GRANTED);
    }
    private IllustratedCard photoTarget;

    void pickCardPhoto(IllustratedCard card){
        photoTarget=card;
        try{
            Intent open=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("image/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if(Build.VERSION.SDK_INT>=33){
                Intent picker=new Intent(android.provider.MediaStore.ACTION_PICK_IMAGES).setType("image/*");
                if(picker.resolveActivity(getPackageManager())!=null)open=picker;
            }
            startActivityForResult(open,PICK_CARD_PHOTO);
        }catch(android.content.ActivityNotFoundException|SecurityException failure){
            photoTarget=null;
            android.widget.Toast.makeText(this,R.string.read_image_failed,android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    void pickDictionary(Consumer<android.net.Uri> target){
        try{
            Intent picker=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/zip").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(picker,PICK_DICTIONARY);
            dictionaryTarget=target;
        }catch(android.content.ActivityNotFoundException|SecurityException failure){
            android.widget.Toast.makeText(this,R.string.pack_invalid,android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    void translateWord(Intent intent,Consumer<String> target){
        try{
            startActivityForResult(intent,TRANSLATE_WORD);
            translationTarget=target;
        }catch(android.content.ActivityNotFoundException|SecurityException failure){
            android.widget.Toast.makeText(this,R.string.text_selection_unavailable,android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data){
        super.onActivityResult(requestCode,resultCode,data);
        if(requestCode==PICK_DICTIONARY){
            Consumer<android.net.Uri> target=dictionaryTarget;
            dictionaryTarget=null;
            if(target!=null&&resultCode==RESULT_OK&&data!=null&&data.getData()!=null&&
                "content".equals(data.getData().getScheme()))target.accept(data.getData());
            return;
        }
        if(requestCode==TRANSLATE_WORD){
            Consumer<String> target=translationTarget;
            translationTarget=null;
            if(target==null||resultCode!=RESULT_OK||data==null)return;
            CharSequence text=data.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT);
            if(text==null)text=data.getCharSequenceExtra(Intent.EXTRA_TEXT);
            if(text!=null&&text.length()<=100000)target.accept(text.toString());
            return;
        }
        if(requestCode!=PICK_CARD_PHOTO)return;
        IllustratedCard target=photoTarget;
        photoTarget=null;
        if(resultCode==RESULT_OK&&data!=null&&data.getData()!=null)
            CardGallery.importPhoto(this,target,data.getData());
    }
    private View surfaceRoot;
    private static int resumedSurfaces;
    private static long accumulatedForeground=-1,foregroundStarted;
    private final BroadcastReceiver themeClock=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){onThemeClockChanged();}
    };

    @Override protected void onCreate(Bundle state){
        refreshAppearance();
        setTheme(appearance.dark?android.R.style.Theme_Material_NoActionBar:android.R.style.Theme_Material_Light_NoActionBar);
        getTheme().applyStyle(R.style.TapexContentBars,true);
        super.onCreate(state);
    }

    long activeAppMillis(){
        if(accumulatedForeground<0)accumulatedForeground=getSharedPreferences("app-foreground",MODE_PRIVATE).getLong("active-millis",0);
        return accumulatedForeground+(resumedSurfaces==0?0:SystemClock.elapsedRealtime()-foregroundStarted);
    }

    @Override protected void onResume(){
        super.onResume();
        activeAppMillis();
        if(resumedSurfaces++==0){
            foregroundStarted=SystemClock.elapsedRealtime();
            AppUpdates.checkWhenDue(this);
        }
        IntentFilter clock=new IntentFilter(Intent.ACTION_TIME_TICK);
        clock.addAction(Intent.ACTION_TIME_CHANGED);
        clock.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        if(Build.VERSION.SDK_INT>=33)registerReceiver(themeClock,clock,Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(themeClock,clock);
    }

    @Override protected void onPause(){
        unregisterReceiver(themeClock);
        if(resumedSurfaces==1){
            accumulatedForeground=activeAppMillis();
            getSharedPreferences("app-foreground",MODE_PRIVATE).edit().putLong("active-millis",accumulatedForeground).apply();
        }
        resumedSurfaces--;
        super.onPause();
    }

    void refreshAppearance(){
        String saved=ReadingSettingsActivity.activeOptions(this);
        try{applyAppearance(new JSONObject(saved.isEmpty()?"{}":saved));}
        catch(JSONException e){applyAppearance(new JSONObject());}
    }

    void onThemeClockChanged(){refreshAppearance();}

    void applyAppearance(JSONObject options){
        ReadingAppearance next=ReadingAppearance.read(this,options,appearance);
        if(next==appearance)return;
        appearance=next;
        if(opening!=null)opening.refresh();
        if(opening!=null&&hasWindowFocus())LaunchScreen.remember(this);
        if(surfaceRoot!=null){
            paintSurface();
            paintTree(surfaceRoot,false);
        }
    }

    @SuppressWarnings("unchecked")
    void bindAppearance(View view,Consumer<ReadingAppearance> update){
        Consumer<ReadingAppearance> old=(Consumer<ReadingAppearance>)view.getTag(R.id.reading_appearance_binding);
        view.setTag(R.id.reading_appearance_binding,old==null?update:old.andThen(update));
        update.accept(appearance);
    }

    void themedText(TextView text,int role,int weight){
        bindAppearance(text,a->{
            text.setTypeface(a.typeface,weight);
            text.setTextColor(role==MUTED?a.muted:role==GREEN?a.accent:a.ink);
            text.setHintTextColor(a.muted);
        });
    }

    private LaunchScreen opening;
    LaunchScreen openingBookScreen(){
        opening=new LaunchScreen(this);
        return opening;
    }

    @Override protected void onPostResume(){
        super.onPostResume();
        if(opening!=null)opening.refresh();
        LaunchScreen.remember(this);
    }

    void themedSwitch(Switch toggle){
        themedText(toggle,INK,Typeface.NORMAL);
        bindAppearance(toggle,a->{
            int[][] states={new int[]{android.R.attr.state_checked},new int[]{}};
            toggle.setThumbTintList(new ColorStateList(states,new int[]{a.accent,a.muted}));
            toggle.setTrackTintList(new ColorStateList(states,new int[]{a.pressed,a.line}));
        });
    }

    void repaint(View view){paintTree(view,false);}

    @SuppressWarnings("unchecked")
    private void paintTree(View view,boolean dialog){
        Consumer<ReadingAppearance> bind=(Consumer<ReadingAppearance>)view.getTag(R.id.reading_appearance_binding);
        if(bind!=null)bind.accept(appearance);
        else if(dialog&&view instanceof TextView){
            TextView text=(TextView)view;
            Typeface face=text.getTypeface();
            text.setTypeface(appearance.typeface,face==null?Typeface.NORMAL:face.getStyle());
            text.setTextColor(text.isEnabled()?appearance.ink:appearance.muted);
            text.setHintTextColor(appearance.muted);
        }
        if(dialog&&view instanceof CheckedTextView)
            ((CheckedTextView)view).setCheckMarkTintList(ColorStateList.valueOf(appearance.accent));
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++)paintTree(group.getChildAt(i),dialog);
        }
    }

    Context menuContext(){
        return new ContextThemeWrapper(this,appearance.dark?android.R.style.Theme_Material:android.R.style.Theme_Material_Light);
    }

    CharSequence menuLabel(String title){
        if(Build.VERSION.SDK_INT<28||title.isEmpty())return title;
        SpannableString label=new SpannableString(title);
        label.setSpan(new TypefaceSpan(appearance.typeface),0,label.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return label;
    }

    // Keep the original editor attached until a dirty draft has been dealt with.
    // Key handling is the fallback before API 33. Modern dialogs use their own dispatcher.
    @android.annotation.SuppressLint("GestureBackNavigation")
    void protectEdits(AlertDialog editor,java.util.function.BooleanSupplier dirty,boolean cancelButton){
        Runnable leave=()->{
            if(!dirty.getAsBoolean()){editor.dismiss();return;}
            dialog().setTitle(R.string.discard_changes)
                .setNegativeButton(R.string.keep_editing,null)
                .setPositiveButton(R.string.discard,(d,w)->editor.dismiss()).show();
        };
        editor.setCanceledOnTouchOutside(false);
        if(cancelButton)editor.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v->leave.run());
        if(Build.VERSION.SDK_INT>=33){
            editor.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,leave::run);
        }else editor.setOnKeyListener((d,key,event)->{
            if(key!=android.view.KeyEvent.KEYCODE_BACK)return false;
            if(event.getAction()==android.view.KeyEvent.ACTION_UP&&!event.isCanceled())leave.run();
            return true;
        });
    }

    float panelDim(float normal){
        // A dimmed taskbar must still contrast with the system's dark keys.
        return buttonBacking&&appearance.dark?Math.min(normal,.18f):normal;
    }

    void showBottomDialog(AlertDialog dialog){
        dialog.show();
        Window window=dialog.getWindow();
        window.setGravity(Gravity.BOTTOM);
        GradientDrawable background=new GradientDrawable();
        background.setColor(appearance.paper);
        background.setCornerRadius(dp(20));
        window.setBackgroundDrawable(background);
        window.setDimAmount(panelDim(.32f));
        WindowManager.LayoutParams params=window.getAttributes();
        params.y=dp(10);
        params.width=dp(Math.min(480,getResources().getConfiguration().screenWidthDp-20));
        window.setAttributes(params);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }

    AlertDialog.Builder dialog(){
        return new AlertDialog.Builder(this,appearance.dark?android.R.style.Theme_Material_Dialog_Alert:
                android.R.style.Theme_Material_Light_Dialog_Alert){
            @Override public AlertDialog create(){
                AlertDialog alert=super.create();
                if(alert.getWindow()==null)return alert;
                GradientDrawable panel=new GradientDrawable();
                panel.setColor(appearance.paper);
                panel.setCornerRadius(dp(12));
                alert.getWindow().setBackgroundDrawable(panel);
                if(buttonBacking&&appearance.dark)alert.getWindow().setDimAmount(panelDim(.32f));
                View decor=alert.getWindow().getDecorView();
                decor.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener(){
                    @Override public boolean onPreDraw(){
                        decor.getViewTreeObserver().removeOnPreDrawListener(this);
                        paintDialog(alert,decor);
                        return false;
                    }
                });
                return alert;
            }
        };
    }

    private void paintDialog(AlertDialog alert,View decor){
        paintTree(decor,true);
        // Some Android themes wrap stacked actions in a ScrollView with a
        // one-button minimum. Reserve their measured height before the first
        // frame so that the content scrolls instead of hiding the last action.
        for(int id:new int[]{AlertDialog.BUTTON_POSITIVE,AlertDialog.BUTTON_NEGATIVE,AlertDialog.BUTTON_NEUTRAL}){
            View action=alert.getButton(id);
            if(action==null||action.getVisibility()!=View.VISIBLE)continue;
            for(android.view.ViewParent parent=action.getParent();parent instanceof View&&parent!=decor;parent=parent.getParent()){
                if(!(parent instanceof android.widget.ScrollView))continue;
                android.widget.ScrollView actions=(android.widget.ScrollView)parent;
                int wanted=actions.getChildAt(0).getMeasuredHeight()+actions.getPaddingTop()+actions.getPaddingBottom();
                if(wanted>actions.getHeight())actions.setMinimumHeight(Math.min(wanted,decor.getHeight()/3));
                break;
            }
            break;
        }
        if(alert.getListView()!=null)alert.getListView().setOnScrollListener(new AbsListView.OnScrollListener(){
            @Override public void onScrollStateChanged(AbsListView view,int state){}
            @Override public void onScroll(AbsListView view,int first,int visible,int total){paintTree(view,true);}
        });
    }

    void setBarVisibility(boolean hideStatusBar,boolean hideNavigationBar){
        if(Build.VERSION.SDK_INT<30){
            View decor=getWindow().getDecorView();
            int mask=View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
            int flags=(hideStatusBar?View.SYSTEM_UI_FLAG_FULLSCREEN:0)|
                (hideNavigationBar?View.SYSTEM_UI_FLAG_HIDE_NAVIGATION:0)|
                (hideStatusBar||hideNavigationBar?View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY:0);
            decor.setSystemUiVisibility((decor.getSystemUiVisibility()&~mask)|flags);
            return;
        }
        WindowInsetsController controller=getWindow().getInsetsController();
        if(controller==null)return;
        controller.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        int status=WindowInsets.Type.statusBars(),navigation=WindowInsets.Type.navigationBars();
        if(hideStatusBar)controller.hide(status);else controller.show(status);
        if(hideNavigationBar)controller.hide(navigation);else controller.show(navigation);
    }

    private void paintSurface(){
        surfaceRoot.setBackground(appearance.background(getResources()));
        paintSurfaceBars();
    }
    @Override public void onWindowFocusChanged(boolean focused){
        super.onWindowFocusChanged(focused);
        if(focused&&surfaceRoot!=null)paintSurfaceBars();
        if(focused&&surfaceRoot!=null&&(this instanceof LibraryActivity||this instanceof ReaderActivity)
            &&getApplication() instanceof TapexApplication)((TapexApplication)getApplication()).offer(this);
    }
    // On Android 15+ the three-button taskbar can keep the system theme's
    // icons even when the window requests the opposite tint. Match both the
    // requested icons and their backing to that theme, only in its tappable area.
    private final android.graphics.drawable.ColorDrawable buttonBar=new android.graphics.drawable.ColorDrawable();
    private final android.graphics.Rect buttonInsets=new android.graphics.Rect();
    private View buttonRoot;
    private boolean buttonBacking;
    private int windowPaper;

    boolean observeButtons(View root,WindowInsets insets){
        if(Build.VERSION.SDK_INT<35)return false;
        if(buttonRoot!=root){
            buttonRoot=root;
            root.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->sizeButtonBar());
        }
        android.graphics.Insets nav=insets.getInsets(WindowInsets.Type.navigationBars());
        android.graphics.Insets taps=insets.getInsets(WindowInsets.Type.tappableElement());
        boolean hadButtons=hasButtons();
        buttonInsets.set(Math.min(nav.left,taps.left),0,Math.min(nav.right,taps.right),Math.min(nav.bottom,taps.bottom));
        sizeButtonBar();
        return hadButtons!=hasButtons();
    }

    private boolean hasButtons(){
        return buttonInsets.bottom>0||buttonInsets.left>0||buttonInsets.right>0;
    }

    private void sizeButtonBar(){
        if(buttonRoot==null)return;
        int w=buttonRoot.getWidth(),h=buttonRoot.getHeight();
        if(buttonInsets.bottom>0)buttonBar.setBounds(0,h-buttonInsets.bottom,w,h);
        else if(buttonInsets.left>0)buttonBar.setBounds(0,0,buttonInsets.left,h);
        else buttonBar.setBounds(w-buttonInsets.right,0,w,h);
    }

    boolean navigationIcons(View root,int paper,boolean light){
        // The window shows through on API 26-29. Android 15 also uses its
        // background as the default three-button tint when drawing edge to edge.
        if(windowPaper!=paper){
            windowPaper=paper;
            getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(paper));
        }
        if(Build.VERSION.SDK_INT<35)return light;
        boolean buttons=hasButtons();
        boolean systemLight=!getResources().getConfiguration().isNightModeActive();
        boolean backing=buttons&&light!=systemLight;
        if(backing)buttonBar.setColor(ReadingAppearance.mix(paper,systemLight?Color.WHITE:Color.BLACK,.72f));
        if(backing!=buttonBacking){
            buttonBacking=backing;
            if(backing)root.getOverlay().add(buttonBar);
            else root.getOverlay().remove(buttonBar);
        }
        return buttons?systemLight:light;
    }

    private void paintSurfaceBars(){
        boolean lightNavigation=navigationIcons(surfaceRoot,appearance.paper,!appearance.dark);
        if(Build.VERSION.SDK_INT>=30){
            WindowInsetsController bars=getWindow().getInsetsController();
            int flags=WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS|WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            int icons=(appearance.dark?0:WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS)|
                (lightNavigation?WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS:0);
            if(bars!=null)bars.setSystemBarsAppearance(icons,flags);
        }else getWindow().getDecorView().setSystemUiVisibility(appearance.dark?0:
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
    }

    int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    // Keep the background and system insets full size while grouping related controls.
    FrameLayout settingsFrame(View column,BooleanSupplier fullWidth) {
        FrameLayout frame=new FrameLayout(this){
            @Override protected void onMeasure(int widthSpec,int heightSpec){
                int available=MeasureSpec.getSize(widthSpec)-getPaddingLeft()-getPaddingRight();
                boolean wide=getResources().getConfiguration().smallestScreenWidthDp>=600&&available>dp(640);
                column.getLayoutParams().width=wide&&!fullWidth.getAsBoolean()?dp(640):LayoutParams.MATCH_PARENT;
                super.onMeasure(widthSpec,heightSpec);
            }
        };
        frame.addView(column,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER_HORIZONTAL));
        return frame;
    }

    void mount(View root) { mount(root,true); }
    void mount(View root,boolean keyboardInsets) {
        if (Build.VERSION.SDK_INT >= 30) {
            // API 35+ already lays out edge to edge for our target SDK.
            if(Build.VERSION.SDK_INT<35)getWindow().setDecorFitsSystemWindows(false);
            root.setOnApplyWindowInsetsListener((v, insets) -> {
                int types=WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout();
                if(keyboardInsets)types|=WindowInsets.Type.ime();
                android.graphics.Insets bars = insets.getInsets(types);
                v.setPadding(bars.left,bars.top,bars.right,bars.bottom);
                if(keyboardInsets&&observeButtons(v,insets)&&surfaceRoot!=null)paintSurfaceBars();
                return insets;
            });
        }
        setContentView(root);
        // Apply after decor creation, which reads contrast defaults from the theme.
        if(Build.VERSION.SDK_INT>=29){
            getWindow().setNavigationBarContrastEnforced(false);
            if(Build.VERSION.SDK_INT<35)getWindow().setStatusBarContrastEnforced(false);
        }
        if(keyboardInsets){surfaceRoot=root;paintSurface();}
    }
}
