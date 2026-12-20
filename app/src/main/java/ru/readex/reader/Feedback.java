package ru.readex.reader;

import android.app.AlertDialog;
import android.graphics.Typeface;
import android.text.InputFilter;
import android.text.InputType;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONObject;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import javax.net.ssl.HttpsURLConnection;

final class Feedback {
    private Feedback(){}
    private static final String ENDPOINT="https://xelopat.ru/tapex-feedback";

    private static TextView label(Surface host,LinearLayout form,CharSequence value){
        TextView text=new TextView(host);
        text.setText(value);
        host.themedText(text,Surface.INK,Typeface.NORMAL);
        text.setTextSize(15);
        text.setPadding(0,host.dp(8),0,host.dp(8));
        form.addView(text);
        return text;
    }

    static void show(Surface host,String report){
        boolean crash=report!=null;
        ScrollView scroll=new ScrollView(host);
        LinearLayout form=new LinearLayout(host);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(host.dp(20),0,host.dp(20),0);
        scroll.addView(form);
        if(crash){
            label(host,form,host.getText(R.string.feedback_crash_hint));
            TextView preview=label(host,form,report);
            preview.setTypeface(Typeface.MONOSPACE);
            preview.setTextSize(13);
            preview.setTextIsSelectable(true);
        }
        EditText message=new EditText(host);
        message.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        message.setMinLines(crash?2:4);
        message.setMaxLines(6);
        message.setGravity(android.view.Gravity.TOP|android.view.Gravity.START);
        message.setFilters(new InputFilter[]{new InputFilter.LengthFilter(1500)});
        message.setHint(crash?R.string.feedback_crash_message:R.string.feedback_message);
        host.themedText(message,Surface.INK,Typeface.NORMAL);
        form.addView(message);
        label(host,form,host.getText(R.string.feedback_info));
        CheckBox consent=new CheckBox(host);
        consent.setText(crash?R.string.feedback_agree_crash:R.string.feedback_agree);
        host.themedText(consent,Surface.INK,Typeface.NORMAL);
        consent.setButtonTintList(android.content.res.ColorStateList.valueOf(host.appearance.accent));
        consent.setMinHeight(host.dp(48));
        form.addView(consent);
        TextView status=label(host,form,"");
        status.setVisibility(android.view.View.GONE);
        status.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        AlertDialog dialog=host.dialog().setTitle(crash?R.string.feedback_crash:R.string.app_feedback)
            .setView(scroll).setNegativeButton(crash?R.string.feedback_discard:R.string.cancel,null)
            .setPositiveButton(R.string.feedback_send,null).create();
        dialog.show();
        Button send=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        Button cancel=dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        send.setEnabled(false);
        consent.setOnCheckedChangeListener((v,checked)->send.setEnabled(checked));
        send.setOnClickListener(v->{
            if(!consent.isChecked()||!send.isEnabled())return;
            String body=message.getText().toString().trim();
            if(!crash && body.isEmpty()){
                message.setError(host.getString(R.string.feedback_required));
                message.requestFocus();
                return;
            }
            send.setEnabled(false);
            cancel.setEnabled(false);
            dialog.setCancelable(false);
            message.setEnabled(false);
            consent.setEnabled(false);
            status.setVisibility(android.view.View.VISIBLE);
            status.setText(R.string.feedback_sending);
            new Thread(()->{
                int code=submit(body,report);
                host.runOnUiThread(()->{
                    if(host.isFinishing()||host.isDestroyed()||!dialog.isShowing())return;
                    if(code==201){
                        dialog.dismiss();
                        Toast.makeText(host,R.string.feedback_sent,Toast.LENGTH_SHORT).show();
                    }else{
                        status.setText(code==429?R.string.feedback_later:R.string.feedback_retry);
                        dialog.setCancelable(true);
                        message.setEnabled(true);
                        consent.setEnabled(true);
                        cancel.setEnabled(true);
                        send.setEnabled(true);
                        scroll.post(()->scroll.fullScroll(android.view.View.FOCUS_DOWN));
                    }
                });
            },"Tapex feedback").start();
        });
    }

    private static int submit(String text,String report){
        HttpsURLConnection http=null;
        try{
            byte[] data=new JSONObject().put("kind",report==null?"feedback":"crash")
                .put("message",text).put("details",report).put("consent",true)
                .toString().getBytes(StandardCharsets.UTF_8);
            http=(HttpsURLConnection)new URL(ENDPOINT).openConnection();
            http.setInstanceFollowRedirects(false);
            http.setConnectTimeout(7000);
            http.setReadTimeout(10000);
            http.setRequestMethod("POST");
            http.setDoOutput(true);
            http.setRequestProperty("Content-Type","application/json; charset=utf-8");
            http.setRequestProperty("User-Agent","TapexReader");
            http.setFixedLengthStreamingMode(data.length);
            try(OutputStream stream=http.getOutputStream()){stream.write(data);}
            return http.getResponseCode();
        }catch(IOException|org.json.JSONException failure){
            return 0;
        }finally{
            if(http!=null)http.disconnect();
        }
    }
}
