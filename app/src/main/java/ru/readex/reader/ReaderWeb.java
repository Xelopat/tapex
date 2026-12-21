package ru.readex.reader;

import android.webkit.WebSettings;
import android.webkit.WebView;

/** Settings shared by the reader, preview and local data migration pages. */
final class ReaderWeb {
    private ReaderWeb(){}
    private static final java.util.regex.Pattern CHROMIUM=java.util.regex.Pattern.compile("\\bChrome/([0-9]{1,6})\\.");

    static boolean supports(String agent){
        java.util.regex.Matcher version=CHROMIUM.matcher(agent==null?"":agent);
        // Reader and backup both rely on Array.at and Object.hasOwn.
        return !version.find()||Integer.parseInt(version.group(1))>=93;
    }

    static boolean available(android.content.Context context){
        try{
            return WebView.getCurrentWebViewPackage()!=null && supports(WebSettings.getDefaultUserAgent(context));
        }catch(RuntimeException|LinkageError failure){
            return false;
        }
    }

    static int dataError(android.content.Context context,int fallback){
        return available(context)?fallback:R.string.webview_data_unavailable;
    }

    // A provider can be absent, disabled or mid-update. A package lookup alone
    // cannot guarantee that Chromium will actually load in this process.
    static WebView create(java.util.function.Supplier<WebView> constructor){
        try{
            WebView web=constructor.get();
            if(!supports(web.getSettings().getUserAgentString())){
                web.destroy();
                return null;
            }
            return web;
        }
        catch(RuntimeException|LinkageError failure){
            android.util.Log.e("Tapex","Could not initialize WebView",failure);
            return null;
        }
    }

    // Each caller installs a client before loadUrl that serves bundled scripts
    // and local data under ReaderActivity.ROOT and rejects external navigation.
    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    static WebSettings configure(WebView view,boolean storage){
        WebSettings settings=view.getSettings();
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setSupportMultipleWindows(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setDomStorageEnabled(storage);
        settings.setJavaScriptEnabled(true);
        return settings;
    }
}
