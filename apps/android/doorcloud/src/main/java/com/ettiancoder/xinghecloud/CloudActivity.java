package com.ettiancoder.xinghecloud;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.*;

/** Launcher entry for phones that block a newly installed package until first launch. */
public final class CloudActivity extends Activity {
    private static final String OWNER = "com.ettiancoder.xinghe";
    private LinearLayout body;
    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView screen = new ScrollView(this);
        screen.setBackgroundColor(0xff081524);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(24),dp(76),dp(24),dp(64));
        screen.addView(body);
        ImageView image = new ImageView(this);
        image.setImageResource(R.drawable.cloud);
        body.addView(image,dp(64),dp(64));
        label("星河续期",26,0xffeef6ff);
        label("已完成首次启动",18,0xff75ecd6);
        label("请回到「星河助手」设置自动续期。如果显示「重试清除同步凭据」，先点它清除上一次未完成的设置。",16,0xffcde0f4);
        label("本组件只在星河助手要求时联网核验钥匙。无需停留在此页面。请在系统设置中允许本应用联网和后台运行。",15,0xffafc6da);
        button("打开星河助手",true, v -> {
            try {
                if (getPackageManager().checkSignatures(getPackageName(),OWNER) == PackageManager.SIGNATURE_MATCH) {
                    startActivity(new Intent().setClassName(OWNER,OWNER+".DoorActivity")
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
                    return;
                }
            } catch (RuntimeException denied) { /* Generic error below */ }
            Toast.makeText(this,"请确认星河助手已安装且签名一致",Toast.LENGTH_LONG).show();
        });
        button("查看续期组件的系统设置",false,v -> startActivity(new Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:"+getPackageName()))));
        setContentView(screen);
    }

    private void label(String text, int size, int color) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(size);
        t.setTextColor(color);
        if (size >= 18) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLineSpacing(dp(3),1);
        t.setPadding(0,dp(16),0,0);
        body.addView(t,-1,-2);
    }

    private void button(String text, boolean primary, View.OnClickListener click) {
        Button b = new Button(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(15));
        bg.setColor(primary ? 0xff75ecd6 : 0xff152b41);
        b.setBackground(bg);
        b.setText(text);
        b.setTextSize(16);
        b.setTextColor(primary ? 0xff081524 : 0xffeef6ff);
        b.setOnClickListener(click);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1,dp(52));
        p.topMargin = dp(primary ? 30 : 12);
        body.addView(b,p);
    }
}
