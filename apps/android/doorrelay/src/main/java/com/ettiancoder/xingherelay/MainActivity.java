package com.ettiancoder.xingherelay;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipboardManager;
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
    private Button action, copy;
    private boolean paired;
    private boolean unavailable;
    private boolean foreground;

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
        label(RelayEdition.UNIFIED ? "眼镜配对" : "星河配对", 32, LIGHT, 8).setTypeface(Typeface.DEFAULT_BOLD);
        label(RelayEdition.UNIFIED ? "将助手与本机雷鸟 App 里的「星河开门」配对。已配对可直接返回。"
                : "开门请求需重新配对。配对后的眼镜可发起开门请求，仅在「星河助手」单独授权的范围内执行。", 16, GREY, 8);
        tag = label("", 16, MINT, 30);
        pin = label("", 30, LIGHT, 12);
        pin.setGravity(Gravity.CENTER);
        pin.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        pin.setPadding(0, dp(24), 0, dp(24));
        pin.setBackground(box(0xff1c3050));
        pin.setSaveEnabled(false);
        pin.setFilterTouchesWhenObscured(true);
        pin.setOnLongClickListener(v -> { copyPin(); return true; });
        copy = new Button(this);
        copy.setText("复制配对码");
        copy.setTextColor(INK);
        copy.setTextSize(17);
        copy.setBackground(box(MINT));
        copy.setVisibility(View.GONE);
        copy.setFilterTouchesWhenObscured(true);
        copy.setOnClickListener(v -> copyPin());
        copy.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-1, dp(52));
        cp.topMargin = dp(12);
        column.addView(copy, cp);
        hint = label("", 16, LIGHT, 16);
        action = new Button(this);
        action.setTextSize(17);
        action.setFilterTouchesWhenObscured(true);
        action.setOnClickListener(v -> handle());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(54));
        lp.topMargin = dp(20);
        column.addView(action, lp);
        label("初次设置", 19, LIGHT, 34).setTypeface(Typeface.DEFAULT_BOLD);
        label("1   生成后点「复制配对码」，也可以长按数字复制。", 16, GREY, 14);
        label("2   保持亮屏，在雷鸟「星河开门 → 蓝牙 · 星河助手」粘贴，点「确认配对」。", 16, GREY, 12);
        label("3   返回「星河助手」，先演练，核对门锁后再启用真实开锁。", 16, GREY, 12);
        label(RelayEdition.UNIFIED ? "切勿分享配对码。配对不会开锁，也不会向眼镜发送电子钥匙。"
                : "仅在信任的本机操作，切勿分享配对码。本应用不接收门锁钥匙。", 14, GREY, 30);
        if (RelayEdition.UNIFIED) {
            Button back = new Button(this);
            back.setText("返回星河助手");
            back.setOnClickListener(v -> finish());
            column.addView(back,lp);
        }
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
        if (!foreground) return;
        if (unavailable) { refresh(); return; }
        PairService s = PairService.current;
        if (s != null) { s.cancel(); refresh(); return; }
        if (paired) {
            new AlertDialog.Builder(this).setTitle("解除眼镜配对？")
                    .setMessage(RelayEdition.UNIFIED ? "助手将停止接收蓝牙开锁请求。请同时在「星河开门」中解除本机配对。已保存的电子钥匙和网络授权不会被删除。"
                            : "将立即停止接收眼镜请求。「星河助手」中已导入的授权需在该应用单独清除。")
                    .setNegativeButton("取消", null).setPositiveButton("解除配对", (d, w) -> {
                        DoorRelayService.disconnect();
                        try { PairKey.revoke(this); PairService.message = "已解除配对"; }
                        catch (GeneralSecurityException | IOException | RuntimeException fail) {
                            PairService.message = RelayEdition.UNIFIED ? "解除失败。请保持停止待命，解锁后重试。"
                                    : "解除失败，请重试或清除本应用数据";
                        }
                        refresh();
                    }).show();
        } else {
            new AlertDialog.Builder(this).setTitle("生成开门配对码？")
                    .setMessage("生成仅限本机的 12 位数字码。完成配对后，眼镜可发送开门请求。「星河助手」仍需另行授权，"
                            + (RelayEdition.UNIFIED ? "授权后支持语音口令或打开即开锁。" : "语音模式下已获授权的请求可直接执行。")
                            + "\n\n90 秒内最多尝试 3 次，锁屏即取消。请勿把配对码交给他人。")
                    .setNegativeButton("取消", null).setPositiveButton("生成", (d, w) -> begin()).show();
        }
    }

    private void begin() {
        if (!foreground || paired || unavailable || PairService.current != null) return;
        action.setEnabled(false);
        try {
            startForegroundService(new Intent(this, PairService.class).setAction(Intent.ACTION_RUN));
        } catch (RuntimeException err) { PairService.message = "系统未允许配对服务，请重试"; }
        timer.postDelayed(this::refresh, 400);
    }

    private void copyPin() {
        if (!foreground || !hasWindowFocus()) return;
        PairService window = PairService.current;
        if (window == null || !window.live()) { refresh(); return; }
        // Read the current raw digits at tap time. The displayed text contains spaces.
        String value = window.pin;
        boolean copied = PairClipboard.copy(getSystemService(ClipboardManager.class), window.live(), value);
        copy.setText(copied ? "已复制，去雷鸟粘贴" : "复制失败，点此重试或手动输入");
    }

    private void clearFinishedCopy() {
        if (foreground && hasWindowFocus() && PairService.current == null)
            PairClipboard.clearIfOwned(getSystemService(ClipboardManager.class));
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) clearFinishedCopy();
    }

    @Override protected void onResume() {
        super.onResume();
        foreground = true;
        PairService.onWindowChanged = this::refresh;
        refresh();
    }
    @Override protected void onPause() {
        foreground = false;
        PairService.onWindowChanged = null;
        timer.removeCallbacksAndMessages(null);
        pin.setText("");
        copy.setVisibility(View.GONE);
        copy.setText("复制配对码");
        super.onPause();
    }

    private void refresh() {
        timer.removeCallbacksAndMessages(null);
        if (!foreground) return;
        clearFinishedCopy();
        try { paired = PairKey.load(this) != null; unavailable = false; }
        catch (GeneralSecurityException | IOException | RuntimeException e) { unavailable = true; }
        tick();
    }

    private void tick() {
        if (!foreground) return;
        PairService window = PairService.current;
        boolean active = window != null;
        String value = active && window.live() ? window.pin : null;
        pin.setVisibility(value == null ? View.GONE : View.VISIBLE);
        String digits = value == null ? "" : value.substring(0,4)+" "+value.substring(4,8)+" "+value.substring(8);
        if (!digits.contentEquals(pin.getText())) {
            pin.setText(digits);
            copy.setText("复制配对码");
        }
        copy.setVisibility(value == null ? View.GONE : View.VISIBLE);
        String msg = PairService.message;
        if (msg.isEmpty()) msg = paired ? "在「星河助手」中管理待命和授权。" : "生成后有 90 秒可完成配对，锁屏会取消。";
        hint.setText(unavailable ? "安全存储暂不可用，请解锁手机后重试。" : msg);
        tag.setText(unavailable ? "无法读取状态" : active ? "本机配对  ·  剩余 " +
                Math.max(0,(window.end - SystemClock.elapsedRealtime() + 999)/1000) + " 秒"
                : paired ? "已配对" : "尚未配对");
        action.setEnabled(true);
        action.setText(unavailable ? "刷新" : active ? "取消配对" : paired ? "解除配对" : "生成开门配对码");
        action.setTextColor(paired || active ? LIGHT : INK);
        action.setBackground(box(paired || active ? 0xff314765 : MINT));
        if (active) timer.postDelayed(() -> {
            if (PairService.current == window) tick();
            else refresh();
        }, 500);
    }
}
