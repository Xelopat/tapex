package ru.readex.reader;

import android.content.ClipData;
import android.graphics.Typeface;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

final class AuthorSupport {
    static final boolean OPENS_SITE=false;
    private AuthorSupport(){}

    private static void paymentIcon(LibraryActivity host,TextView row,int icon){
        android.graphics.drawable.Drawable mark=host.getDrawable(icon).mutate();
        mark.setBounds(0,0,host.dp(28),host.dp(28));
        row.setCompoundDrawablePadding(host.dp(13));
        android.graphics.drawable.Drawable arrow=row instanceof Button?host.getDrawable(R.drawable.support_external).mutate():null;
        if(arrow!=null){
            arrow.setBounds(0,0,host.dp(20),host.dp(20));
            host.bindAppearance(row,a->arrow.setTint(a.accent));
        }
        row.setCompoundDrawablesRelative(mark,null,arrow,null);
        row.setMinHeight(host.dp(54));
    }

    static void open(LibraryActivity host,LibraryActivity.LibrarySettings menu){
        menu.openPage(R.string.support_tapex);
        menu.detail().setText(R.string.support_intro);
        paymentIcon(host,menu.row(R.string.support_cloudtips,()->menu.openExternalPage("https://pay.cloudtips.ru/p/83e11370")),R.drawable.support_cloudtips);
        paymentIcon(host,menu.row(R.string.support_lava,()->menu.openExternalPage("https://app.lava.top/xelopat?tabId=donate")),R.drawable.support_lava);
        menu.divider();
        TextView network=menu.detail();
        network.setText(R.string.support_solana);
        network.setTextSize(16);
        host.themedText(network,Surface.INK,Typeface.NORMAL);
        network.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);
        paymentIcon(host,network,R.drawable.support_solana);
        String address="E5bu6aFiQDbVSPHeATmMb3n17dTSFqs3pfNiyCt8YGsU";
        TextView wallet=menu.detail();
        wallet.setText(address);
        host.bindAppearance(wallet,a->wallet.setTypeface(Typeface.MONOSPACE));
        wallet.setPadding(host.dp(12),0,host.dp(12),host.dp(4));
        if(Build.VERSION.SDK_INT>=29)wallet.setBreakStrategy(android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED);
        wallet.setTextDirection(View.TEXT_DIRECTION_LTR);
        wallet.setTextIsSelectable(true);
        wallet.setHyphenationFrequency(android.text.Layout.HYPHENATION_FREQUENCY_NONE);
        menu.link(R.string.support_copy,R.drawable.selection_copy,()->{
            try{
                host.getSystemService(android.content.ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Solana",address));
                if(Build.VERSION.SDK_INT<33)Toast.makeText(host,
                    R.string.text_selection_copied,Toast.LENGTH_SHORT).show();
            }catch(SecurityException unavailable){
                Toast.makeText(host,R.string.support_manual_copy,Toast.LENGTH_LONG).show();
            }
        });
    }
}
