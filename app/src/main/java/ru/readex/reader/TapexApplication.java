package ru.readex.reader;

import android.app.Application;
import android.os.Build;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Keep only one minimal crash summary in private storage. The handler never starts a network request. */
public final class TapexApplication extends Application {
    private String pending;

    @Override public void onCreate() {
        super.onCreate();
        File file=new File(getNoBackupFilesDir(),"last-error.txt");
        if(file.isFile()){
            try{
                if(file.length()<=2048 && System.currentTimeMillis()-file.lastModified()<7*86400000L){
                    String report=new String(Files.readAllBytes(file.toPath()),StandardCharsets.UTF_8);
                    if(report.startsWith("Tapex ")&&report.contains("\n"))pending=report;
                }
            }catch(Exception ignored){
                // A failed read must never prevent startup.
            }finally{file.delete();}
        }
        Thread.UncaughtExceptionHandler previous=Thread.getDefaultUncaughtExceptionHandler();
        if(previous==null)return;
        Thread.setDefaultUncaughtExceptionHandler((thread,error)->{
            try(FileOutputStream output=new FileOutputStream(file)){
                output.write(summary(error).getBytes(StandardCharsets.UTF_8));
            }catch(Throwable ignored){
                // Preserve Android's normal handling even if out of memory or disk space.
            }finally{
                previous.uncaughtException(thread,error);
            }
        });
    }

    static String summary(Throwable error){
        // No Throwable.toString(), localized message, file name, thread name, or logs.
        for(int i=0;i<5 && error.getCause()!=null && error.getCause()!=error;i++)error=error.getCause();
        String type=error.getClass().getName();
        if(!type.matches("[a-zA-Z0-9_$.]{1,128}"))type="Throwable";
        StringBuilder text=new StringBuilder("Tapex ").append(BuildConfig.VERSION_NAME)
            .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n").append(type);
        int count=0;
        String prefix="ru.readex.reader.";
        for(StackTraceElement frame:error.getStackTrace()){
            if(!frame.getClassName().startsWith(prefix))continue;
            String symbol=frame.getClassName().substring(prefix.length())+"."+frame.getMethodName();
            if(!symbol.matches("[a-zA-Z0-9_$.]{1,150}"))continue;
            text.append('\n').append(symbol).append(':').append(Math.max(0,frame.getLineNumber()));
            if(++count==6)break;
        }
        return text.toString();
    }

    void offer(Surface host){
        if(pending==null || host.isFinishing() || host.isDestroyed() || !host.hasWindowFocus())return;
        String report=pending;
        pending=null;
        Feedback.show(host,report);
    }
}
