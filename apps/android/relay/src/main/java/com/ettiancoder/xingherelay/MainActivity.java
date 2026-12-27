package com.ettiancoder.xingherelay;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.IOException;
import java.security.GeneralSecurityException;

public final class MainActivity extends Activity {
    private static final int INK = 0xff0c1830, MINT = 0xff8bf5d6, LIGHT = 0xffebf2ff, GREY = 0xffb3c6e5;
    private final Handler timer = new Handler(Looper.getMainLooper());
    private LinearLayout column;
    private TextView tag, pin, hint;
    private Button action;
    private boolean paired;
    private boolean unavailable;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        ScrollView page = new ScrollView(this);
        page.setBackgroundColor(INK);
        column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        page.addView(column);
        page.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets system = insets.getInsets(WindowInsets.Type.systemBars() |
                    WindowInsets.Type.displayCutout());
            column.setPadding(dp(24)+system.left, dp(26)+system.top, dp(24)+system.right, dp(32)+system.bottom);
            return insets;
        });
        setContentView(page);
        label("星河  /  设备连接", 14, MINT, 0);
        label("星河配对", 32, LIGHT, 8).setTypeface(Typeface.DEFAULT_BOLD);
        label("只需配对一次。之后可直接从眼镜查询电量。", 16, GREY, 8);
        tag = label("", 16, MINT, 30);
        pin = label("", 30, LIGHT, 12);
        pin.setGravity(Gravity.CENTER);
        pin.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        pin.setPadding(0, dp(24), 0, dp(24));
        pin.setBackground(box(0xff1c3050));
        pin.setSaveEnabled(false);
        hint = label("", 16, LIGHT, 16);
        action = new Button(this);
        action.setTextSize(17);
        action.setFilterTouchesWhenObscured(true);
        action.setOnClickListener(v -> handle());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(54));
        lp.topMargin = dp(20);
        column.addView(action, lp);
        label("初次设置", 19, LIGHT, 34).setTypeface(Typeface.DEFAULT_BOLD);
        label("1   在这里生成配对码，记住三组数字。", 16, GREY, 14);
        label("2   在雷鸟的「星河电量」输入 12 位数字。切换应用时请保持亮屏。", 16, GREY, 12);
        label("3   打开「星河助手」导入授权并开启待命。", 16, GREY, 12);
        label("配对码仅限本机使用，请勿转发。这里不接收门锁钥匙。", 14, GREY, 30);
    }

    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }
    private GradientDrawable box(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color); d.setCornerRadius(dp(17));
        return d;
    }

    private TextView label(String text, int size, int color, int top) {
        TextView t = new TextView(this);
        t.setText(text); t.setTextColor(color); t.setTextSize(size); t.setLineSpacing(dp(2), 1.08f);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(top); column.addView(t, p);
        return t;
    }

    private void handle() {
        if (unavailable) { refresh(); return; }
        PairService s = PairService.current;
        if (s != null) { s.cancel(); refresh(); return; }
        if (paired) {
            new AlertDialog.Builder(this).setTitle("解除眼镜配对？")
                    .setMessage("将立即停止接收眼镜请求。「星河助手」中已导入的授权需在该应用单独清除。")
                    .setNegativeButton("取消", null).setPositiveButton("解除配对", (d, w) -> {
                        BatteryRelayService.disconnect();
                        try { PairKey.revoke(); PairService.message = "已解除配对"; }
                        catch (GeneralSecurityException | IOException | RuntimeException fail) {
                            PairService.message = "解除失败，请重试或清除本应用数据";
                        }
                        refresh();
                    }).show();
        } else {
            action.setEnabled(false);
            try {
                startForegroundService(new Intent(this, PairService.class).setAction(Intent.ACTION_RUN));
            } catch (RuntimeException err) { PairService.message = "系统未允许配对服务，请重试"; }
            timer.postDelayed(this::refresh, 400);
        }
    }

    @Override protected void onResume() { super.onResume(); refresh(); }
    @Override protected void onPause() {
        timer.removeCallbacksAndMessages(null);
        pin.setText("");
        super.onPause();
    }

    private void refresh() {
        timer.removeCallbacksAndMessages(null);
        try { paired = PairKey.load() != null; unavailable = false; }
        catch (GeneralSecurityException | IOException | RuntimeException e) { unavailable = true; }
        tick();
    }

    private void tick() {
        PairService window = PairService.current;
        boolean active = window != null;
        String value = active ? window.pin : null;
        pin.setVisibility(value == null ? View.GONE : View.VISIBLE);
        pin.setText(value == null ? "" : value.substring(0,4)+" "+value.substring(4,8)+" "+value.substring(8));
        String msg = PairService.message;
        if (msg.isEmpty()) msg = paired ? "在「星河助手」中管理待命和授权。" : "生成后有 90 秒可完成配对，锁屏会取消。";
        hint.setText(unavailable ? "安全存储暂不可用，请解锁手机后重试。" : msg);
        tag.setText(unavailable ? "无法读取状态" : active ? "本机配对  ·  剩余 " +
                Math.max(0,(window.end - SystemClock.elapsedRealtime() + 999)/1000) + " 秒"
                : paired ? "已配对  ·  仅限查询电量" : "尚未配对");
        action.setEnabled(true);
        action.setText(unavailable ? "刷新" : active ? "取消配对" : paired ? "解除配对" : "生成配对码");
        action.setTextColor(paired ? LIGHT : INK);
        action.setBackground(box(paired ? 0xff314765 : MINT));
        if (active) timer.postDelayed(() -> {
            if (PairService.current == window) tick();
            else refresh();
        }, 500);
    }
}
