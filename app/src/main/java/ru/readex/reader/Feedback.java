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
        show(host,report,false);
    }

    static void show(Surface host,String report,boolean survey){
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
        int[] rating={0};
        Button[] stars=new Button[5];
        LinearLayout scores=new LinearLayout(host);
        if(!crash){
            if(!survey)label(host,form,host.getText(R.string.feedback_rate));
            for(int i=0;i<stars.length;i++){
                Button star=new Button(host,null,android.R.attr.borderlessButtonStyle);
                star.setText("☆");
                star.setContentDescription(host.getString(R.string.feedback_stars,i+1));
                star.setTextSize(30);
                star.setSingleLine();
                star.setPadding(0,0,0,0);
                star.setMinHeight(host.dp(48));
                host.bindAppearance(star,a->{
                    star.setTextColor(new android.content.res.ColorStateList(
                        new int[][]{new int[]{android.R.attr.state_activated},new int[]{}},
                        new int[]{a.dark?0xffffc262:0xffa3540c,a.muted}));
                    star.setBackground(null);
                });
                star.setStateListAnimator(null);
                stars[i]=star;
                scores.addView(star,new LinearLayout.LayoutParams(0,-2,1));
            }
            form.addView(scores,new LinearLayout.LayoutParams(-1,-2));
        }
        EditText message=new EditText(host);
        message.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        message.setMinLines(crash?2:3);
        message.setMaxLines(6);
        message.setGravity(android.view.Gravity.TOP|android.view.Gravity.START);
        message.setFilters(new InputFilter[]{new InputFilter.LengthFilter(1500)});
        message.setHint(crash?R.string.feedback_crash_message:R.string.feedback_message);
        host.themedText(message,Surface.INK,Typeface.NORMAL);
        form.addView(message);
        label(host,form,host.getText(R.string.feedback_info));
        CheckBox consent=new CheckBox(host);
        consent.setText(R.string.feedback_agree_crash);
        host.themedText(consent,Surface.INK,Typeface.NORMAL);
        consent.setButtonTintList(android.content.res.ColorStateList.valueOf(host.appearance.accent));
        consent.setMinHeight(host.dp(48));
        if(crash)form.addView(consent);
        TextView status=label(host,form,"");
        status.setVisibility(android.view.View.GONE);
        status.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        AlertDialog dialog=host.dialog().setTitle(crash?R.string.feedback_crash:survey?R.string.feedback_rate:R.string.app_feedback)
            .setView(scroll).setNegativeButton(crash?R.string.feedback_discard:survey?R.string.feedback_skip:R.string.cancel,null)
            .setPositiveButton(R.string.feedback_send,null).create();
        dialog.show();
        Button send=dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        Button cancel=dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        host.bindAppearance(send,a->send.setTextColor(new android.content.res.ColorStateList(
            new int[][]{new int[]{android.R.attr.state_enabled},new int[]{}},
            new int[]{a.accent,a.muted})));
        send.setEnabled(false);
        Runnable update=()->send.setEnabled(crash?consent.isChecked():
            rating[0]>0||!message.getText().toString().trim().isEmpty());
        if(crash)consent.setOnCheckedChangeListener((v,checked)->update.run());
        else{
            message.addTextChangedListener(new android.text.TextWatcher(){
                public void beforeTextChanged(CharSequence value,int start,int count,int after){}
                public void onTextChanged(CharSequence value,int start,int before,int count){}
                public void afterTextChanged(android.text.Editable value){update.run();}
            });
            for(int i=0;i<stars.length;i++){
                int score=i+1;
                stars[i].setOnClickListener(v->{
                    rating[0]=rating[0]==score?0:score;
                    for(int k=0;k<stars.length;k++){
                        stars[k].setText(k<rating[0]?"★":"☆");
                        stars[k].setSelected(k+1==rating[0]);
                        stars[k].setActivated(k<rating[0]);
                    }
                    update.run();
                });
            }
        }
        send.setOnClickListener(v->{
            if(!send.isEnabled()||(crash&&!consent.isChecked()))return;
            String body=message.getText().toString().trim();
            int score=rating[0];
            if(!crash&&body.isEmpty()&&score==0)return;
            if(!crash)for(Button star:stars)star.setEnabled(false);
            send.setEnabled(false);
            cancel.setEnabled(false);
            dialog.setCancelable(false);
            message.setEnabled(false);
            consent.setEnabled(false);
            status.setVisibility(android.view.View.VISIBLE);
            status.setText(R.string.feedback_sending);
            new Thread(()->{
                int code=submit(body,report,score);
                if(code==201&&!crash&&!survey)FeedbackSchedule.sent(host.getApplicationContext());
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
                        if(!crash)for(Button star:stars)star.setEnabled(true);
                        update.run();
                        scroll.post(()->scroll.fullScroll(android.view.View.FOCUS_DOWN));
                    }
                });
            },"Tapex feedback").start();
        });
    }

    private static int submit(String text,String report,int rating){
        HttpsURLConnection http=null;
        try{
            byte[] data=new JSONObject().put("kind",report==null?"feedback":"crash")
                .put("rating",rating==0?null:rating).put("message",text).put("details",report).put("consent",true).put("retentionDays",90)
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
