package ru.readex.reader;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.RemoteViews;
import java.text.NumberFormat;
import org.json.JSONArray;
import org.json.JSONException;

/** Event-driven. Keep the last reading target even if a scan drops its old path. */
public final class ContinueWidget extends AppWidgetProvider {
    private static final String OPEN=BuildConfig.APPLICATION_ID+".CONTINUE", TOGGLE=BuildConfig.APPLICATION_ID+".WIDGET_PRIVACY";
    private static final String LAST="last", ACTIVE="active", HIDDEN="hidden.";
    private static final int FLAGS=PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT;

    private static SharedPreferences prefs(Context context){
        return context.getSharedPreferences("continue-widget",Context.MODE_PRIVATE);
    }
    static boolean requested(Intent intent){
        ComponentName target=intent.getComponent();
        return OPEN.equals(intent.getAction())&&target!=null&&
            LibraryHomeActivity.class.getName().equals(target.getClassName());
    }
    static Intent openIntent(Context context){
        return new Intent(context,LibraryHomeActivity.class).setAction(OPEN)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK|Intent.FLAG_ACTIVITY_CLEAR_TOP);
    }
    static Book last(Context context){
        String saved=prefs(context).getString(LAST,null);
        try{
            if(saved!=null)return Book.read(new JSONArray(saved));
            JSONArray recent=new JSONArray(context.getSharedPreferences(LibraryActivity.PREFERENCES,0)
                .getString("opened","[]"));
            return recent.length()==0?null:Book.read(recent.getJSONArray(0));
        }catch(JSONException invalid){return null;}
    }
    static void opened(Context context,Book book){
        if(!prefs(context).getBoolean(ACTIVE,false))return;
        prefs(context).edit().putString(LAST,book.json().toString()).apply();
        refresh(context);
    }
    static void removed(Context context,java.util.Set<String> removed){
        if(!prefs(context).getBoolean(ACTIVE,false))return;
        Book book=last(context);
        if(book!=null&&removed.contains(book.identity))prefs(context).edit().remove(LAST).apply();
        refresh(context);
    }
    static void refresh(Context context){
        if(!prefs(context).getBoolean(ACTIVE,false))return;
        AppWidgetManager manager=AppWidgetManager.getInstance(context);
        if(manager==null)return;
        int[] ids=manager.getAppWidgetIds(new ComponentName(context,ContinueWidget.class));
        if(ids.length!=0)update(context,manager,ids);
    }
    @Override public void onUpdate(Context context,AppWidgetManager manager,int[] ids){
        prefs(context).edit().putBoolean(ACTIVE,true).apply();
        update(context,manager,ids);
    }
    @Override public void onDeleted(Context context,int[] ids){
        SharedPreferences.Editor edit=prefs(context).edit();
        for(int id:ids)edit.remove(HIDDEN+id);
        edit.apply();
    }
    @Override public void onDisabled(Context context){prefs(context).edit().clear().apply();}
    @Override public void onReceive(Context context,Intent intent){
        if(Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())){
            BookTreeSources.retireScheduledBackup(context);
            refresh(context);
            return;
        }
        if(!TOGGLE.equals(intent.getAction())){super.onReceive(context,intent);return;}
        int id=intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,AppWidgetManager.INVALID_APPWIDGET_ID);
        if(id==AppWidgetManager.INVALID_APPWIDGET_ID)return;
        SharedPreferences storage=prefs(context);
        storage.edit().putBoolean(HIDDEN+id,!storage.getBoolean(HIDDEN+id,false)).apply();
        update(context,AppWidgetManager.getInstance(context),new int[]{id});
    }
    static String title(Context context,Book book,boolean hidden){
        if(book==null)return context.getString(R.string.library);
        return hidden?context.getString(R.string.widget_continue):new BookEdits(context).apply(book).displayTitle();
    }
    private static void update(Context context,AppWidgetManager manager,int[] ids){
        Book book=last(context);
        if(book!=null&&!prefs(context).contains(LAST))prefs(context).edit().putString(LAST,book.json().toString()).apply();
        ReadingStatus status=new ReadingStatus(context);
        int percent=book==null?-1:status.isRead(book.identity)?100:status.progress(book.identity);
        PendingIntent open=PendingIntent.getActivity(context,0,openIntent(context),FLAGS);
        int icon=LauncherIcon.current(context).drawable;
        for(int id:ids){
            boolean hidden=prefs(context).getBoolean(HIDDEN+id,false);
            RemoteViews view=new RemoteViews(context.getPackageName(),R.layout.continue_widget);
            view.setImageViewResource(R.id.widget_icon,icon);
            view.setTextViewText(R.id.widget_title,title(context,book,hidden));
            view.setTextViewText(R.id.widget_caption,context.getString(hidden||book==null?R.string.app_name:R.string.widget_continue));
            view.setTextViewText(R.id.widget_progress,percent<0?"":NumberFormat.getPercentInstance().format(percent/100.0));
            view.setViewVisibility(R.id.widget_privacy,book==null?View.GONE:View.VISIBLE);
            view.setImageViewResource(R.id.widget_privacy,hidden?R.drawable.widget_show:R.drawable.widget_hide);
            view.setContentDescription(R.id.widget_privacy,context.getString(hidden?R.string.widget_show:R.string.widget_hide));
            view.setOnClickPendingIntent(R.id.widget_root,open);
            Intent toggle=new Intent(context,ContinueWidget.class).setAction(TOGGLE)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID,id);
            view.setOnClickPendingIntent(R.id.widget_privacy,PendingIntent.getBroadcast(context,id,toggle,FLAGS));
            manager.updateAppWidget(id,view);
        }
    }
}
