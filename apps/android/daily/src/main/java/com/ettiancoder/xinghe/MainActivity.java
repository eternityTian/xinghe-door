package com.ettiancoder.xinghe;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;

public final class MainActivity extends Activity {
    private static final int INK = 0xff070e1d, TILE = 0xff111f34, PALE = 0xfff3f8ff;
    private static final int MUTED = 0xffb7c8df, MINT = 0xff76eed6, SLATE = 0xff233650;
    private static final int PEACH = 0xffffc1b6, RED = 0xff432638;
    private static final int REQUEST = 508;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable refresh = this::render;
    private TextView mode, title, detail, log, hint, prompt;
    private CheckBox cached, boot;
    private Button primary, test, transfer, day, week, clear;
    private ScrollView page;
    private UsbImport receiver;
    private String pin;
    private int hours = 24;
    private boolean checking, asking;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        page = new ScrollView(this);
        page.setBackgroundColor(INK);
        page.setOnApplyWindowInsetsListener((view, insets) -> {
            Insets edges = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(edges.left, edges.top, edges.right, edges.bottom);
            return insets;
        });
        LinearLayout body = layout(false);
        body.setPadding(dp(20), dp(20), dp(20), dp(36));
        page.addView(body);
        LinearLayout top = layout(true);
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.mipmap.ic_launcher);
        icon.setBackground(box(INK, 14));
        icon.setClipToOutline(true);
        top.addView(icon, dp(48), dp(48));
        LinearLayout headings = layout(false);
        headings.setPadding(dp(13), 0, 0, 0);
        text(headings, "星河助手", 22, PALE, true, 0);
        text(headings, "眼镜查询   /   门锁电量", 13, MUTED, false, 2);
        top.addView(headings);
        add(body, top, 0);

        LinearLayout card = layout(false);
        GradientDrawable gradient = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xff10394b, 0xff132238, 0xff17203c});
        gradient.setCornerRadius(dp(22));
        card.setBackground(gradient);
        card.setPadding(dp(18), dp(18), dp(18), dp(20));
        mode = text(card, "", 13, MINT, true, 0);
        title = text(card, "", 23, PALE, true, 8);
        title.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        detail = text(card, "", 14, MUTED, false, 8);
        add(body, card, 22);
        primary = button(body, "开启待命", v -> {
            if (receiver != null) cancelImport();
            else if (DailyState.running) BatteryService.stop(this);
            else prepare(false);
        });
        test = button(body, "无钥匙自检 · 5 分钟", v -> prepare(true));
        prompt = text(body, "", 14, MUTED, false, 10);
        boot = choice(body, "重启后首次解锁时恢复已开启的待命");
        boot.setChecked(DailyState.boot(this));
        boot.setOnCheckedChangeListener((v, selected) -> DailyState.setBoot(this, selected));
        if (Build.VERSION.SDK_INT < 33) boot.setVisibility(View.GONE);
        else text(body, "需系统联网校时。手动停止后不会恢复，也不会自动查询电量。", 12, MUTED, false, 0);

        text(body, "本机授权", 17, PALE, true, 22);
        cached = choice(body, "允许限期缓存电子钥匙，用于蓝牙实测");
        cached.setOnCheckedChangeListener((v, selected) -> render());
        hint = text(body, "", 13, MUTED, false, 2);
        LinearLayout options = layout(true);
        day = duration(options, "24 小时", 24);
        week = duration(options, "7 天", 168);
        add(body, options, 14);
        transfer = button(body, "", v -> confirmImport());
        clear = button(body, "停止并清除本机授权", v -> confirmClear());
        paint(clear, RED, PEACH);
        text(body, "最近记录", 17, PALE, true, 24);
        log = text(body, "", 13, MUTED, false, 10);
        log.setBackground(box(TILE, 18));
        log.setPadding(dp(14), dp(14), dp(14), dp(14));
        log.setLineSpacing(dp(5), 1f);
        text(body, "仅保留最近 8 条本机记录。助手无联网权限，仅查询电量。系统省电或强停可能中断待命。", 12, MUTED, false, 12);
        setContentView(page);
    }

    @Override protected void onStart() {
        super.onStart();
        DailyState.changed = refresh;
        render();
    }

    @Override protected void onStop() {
        DailyState.changed = null;
        ui.removeCallbacksAndMessages(null);
        if (receiver != null) cancelImport();
        super.onStop();
    }

    private void render() {
        ui.removeCallbacks(refresh);
        KeyVault.Info grant = KeyVault.info(this);
        long expiration = KeyVault.expiresAt(this);
        long left = expiration - System.currentTimeMillis();
        boolean waiting = grant == null && left > 0;
        boolean active = DailyState.running;
        boolean importing = receiver != null;
        boolean idle = !active && !importing && !asking;
        if (left > 0) ui.postDelayed(refresh, waiting ? Math.min(left, 10_000) : left);
        if (importing) {
            mode.setText(R.string.import_window);
            title.setText(pin);
            detail.setText(R.string.import_help);
        } else {
            mode.setText(DailyState.checking ? "通信自检   /   不使用蓝牙"
                    : grant == null ? "本机授权" : grant.cached ? "蓝牙实测   /   限期钥匙" : "广播参考   /   未验证");
            title.setText(active ? DailyState.phase : waiting ? "等待系统校时"
                    : grant != null ? "待命已关闭" : expiration > 0 ? "授权已到期" : "尚未导入授权");
            if (grant != null) {
                detail.setText(getString(R.string.grant_info, date(grant.expiresAt), date(grant.keyEnd),
                        getString(grant.cached ? R.string.offline_risk : R.string.broadcast_risk)));
            } else if (DailyState.checking) {
                detail.setText(R.string.check_help);
            } else if (waiting) {
                detail.setText(getString(R.string.sync_clock, date(expiration)));
            } else {
                detail.setText(expiration > 0
                        ? getString(R.string.expiry, date(expiration)) : getString(R.string.setup));
            }
        }
        primary.setText(importing ? "取消本次导入" : active ? "停止待命" : "开启待命");
        paint(primary, active || importing ? RED : MINT, active || importing ? PEACH : INK);
        primary.setVisibility(importing || active || grant != null ? View.VISIBLE : View.GONE);
        enabled(primary, !asking);
        test.setVisibility(!active && !importing && grant == null && !waiting ? View.VISIBLE : View.GONE);
        enabled(test, idle);
        paint(test, SLATE, PALE);
        prompt.setText(importing ? "只在信任的电脑上操作，请勿分享口令。"
                : active ? "可从通知停止。仅响应已配对眼镜发来的请求。"
                : !DailyState.phase.isEmpty() ? DailyState.phase
                : grant != null ? "开启后无需逐次确认，锁屏也可请求。待命期间不持续扫描。"
                : "自检只确认请求能否到达，不会读取门锁。");
        enabled(boot, !importing && !DailyState.checking);
        enabled(cached, idle);
        hint.setTextColor(cached.isChecked() ? PEACH : MUTED);
        hint.setText(cached.isChecked()
                ? "新导入的钥匙将保存在本机。离线期间无法实时获知云端撤权，需在近 12 小时内用锁屏密码或强生物识别解锁。"
                : "默认只导入门锁蓝牙地址和限期信息，不保存钥匙。若门锁没有可用广播，将提示未取得。");
        paint(day, hours == 24 ? MINT : SLATE, hours == 24 ? INK : PALE);
        paint(week, hours == 168 ? MINT : SLATE, hours == 168 ? INK : PALE);
        transfer.setText(cached.isChecked() ? "通过 USB 导入限期钥匙" : "通过 USB 导入广播授权");
        paint(transfer, grant == null ? MINT : SLATE, grant == null ? INK : PALE);
        for (View v : new View[]{day, week, transfer}) enabled(v, idle && !waiting);
        clear.setVisibility(expiration > 0 && !importing ? View.VISIBLE : View.GONE);
        String history = DailyState.history(this);
        log.setText(history.isEmpty() ? "尚无记录" : history);
    }

    private void prepare(boolean check) {
        if (asking || receiver != null || DailyState.running) return;
        checking = check;
        ArrayList<String> needed = new ArrayList<>();
        if (!check && !BatteryReader.permitted(this)) {
            needed.add(Manifest.permission.BLUETOOTH_SCAN);
            needed.add(Manifest.permission.BLUETOOTH_CONNECT);
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (needed.isEmpty()) launch();
        else {
            asking = true;
            render();
            requestPermissions(needed.toArray(new String[0]), REQUEST);
        }
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != REQUEST || !asking) return;
        asking = false;
        render();
        if (results.length != 0) launch();
    }

    private void launch() {
        if (!BatteryService.notifications(this)) {
            new AlertDialog.Builder(this).setTitle("请开启待命通知")
                    .setMessage("待命期间需要显示工作状态与停止入口。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("通知设置", (d, w) -> startActivity(
                            new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName()))).show();
        } else if (!checking && !BatteryReader.permitted(this)) {
            tell("请允许「附近设备」权限，以便收到请求时读取电量。");
        } else if (!DailyState.running && receiver == null) {
            BatteryService.start(this, checking);
        }
    }

    private void confirmImport() {
        if (DailyState.running || receiver != null || asking) return;
        if (!getSystemService(KeyguardManager.class).isDeviceSecure()) {
            tell("导入前请先为手机设置锁屏密码。");
            return;
        }
        String duration = hours == 24 ? "24 小时" : "7 天";
        String message = cached.isChecked()
                ? "电子钥匙可能具有其他门锁权限。本应用只读电量，但离线无法实时获知撤权。手机丢失或授权变化时请及时撤销并清除。"
                : "仅保存指定门锁的地址和授权信息。广播未验证，电量仅供参考。";
        new AlertDialog.Builder(this).setTitle(cached.isChecked() ? "允许本机缓存钥匙？" : "导入广播授权？")
                .setMessage(message + "\n\n有效期最长 " + duration + "，不会超过原钥匙期限。更新同一授权会替换本机副本，换锁前请先清除旧授权。")
                .setNegativeButton("取消", null)
                .setPositiveButton("开始接收", (d, w) -> beginImport()).show();
    }

    private void beginImport() {
        if (DailyState.running || receiver != null || asking) return;
        DailyState.setEnabled(this, false);
        receiver = new UsbImport(this, cached.isChecked(), hours, message -> {
            receiver = null;
            pin = null;
            DailyState.phase = "";
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            cached.setChecked(false);
            DailyState.note(this, message);
            tell(message);
        });
        try {
            pin = receiver.start();
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            render();
            page.scrollTo(0, 0);
        } catch (KeyVault.Failure error) {
            cancelImport();
            tell(error.getMessage());
        }
    }

    private void cancelImport() {
        if (receiver != null) receiver.close();
        receiver = null;
        pin = null;
        title.setText("");
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        DailyState.note(this, "已结束导入窗口");
    }

    private void confirmClear() {
        new AlertDialog.Builder(this).setTitle("清除本机授权？")
                .setMessage("立即停止待命、关闭重启恢复并删除本机授权及钥匙副本。若需撤销原钥匙，请在通通锁中处理。")
                .setNegativeButton("取消", null).setPositiveButton("清除", (d, w) -> {
                    BatteryService.stop(this);
                    boot.setChecked(false);
                    cached.setChecked(false);
                    KeyVault.clear(this);
                    DailyState.phase = "";
                    DailyState.note(this, "已清除本机授权");
                }).show();
    }

    private void tell(String message) {
        new AlertDialog.Builder(this).setMessage(message).setPositiveButton("知道了", null).show();
    }

    private String date(long ms) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(new Date(ms));
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private GradientDrawable box(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }
    private LinearLayout layout(boolean horizontal) {
        LinearLayout view = new LinearLayout(this);
        view.setOrientation(horizontal ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        if (horizontal) view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }
    private void add(LinearLayout parent, View child, int gap) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(gap);
        parent.addView(child, p);
    }
    private TextView text(LinearLayout parent, String value, int size, int color, boolean bold, int gap) {
        TextView label = new TextView(this);
        label.setText(value);
        label.setTextSize(size);
        label.setTextColor(color);
        if (bold) label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setLineSpacing(dp(2), 1);
        add(parent, label, gap);
        return label;
    }
    private CheckBox choice(LinearLayout parent, String value) {
        CheckBox choice = new CheckBox(this);
        choice.setText(value);
        choice.setTextSize(14);
        choice.setTextColor(PALE);
        choice.setMinHeight(dp(48));
        add(parent, choice, 6);
        return choice;
    }
    private Button duration(LinearLayout parent, String name, int value) {
        Button button = button(null, name, v -> { hours = value; render(); });
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1f);
        if (value != 24) p.leftMargin = dp(10);
        parent.addView(button, p);
        return button;
    }
    private Button button(LinearLayout parent, String name, View.OnClickListener listener) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(name);
        button.setTextSize(15);
        button.setMinHeight(dp(50));
        button.setPadding(dp(12), dp(10), dp(12), dp(10));
        button.setOnClickListener(listener);
        if (parent != null) add(parent, button, 12);
        return button;
    }
    private void paint(Button button, int color, int ink) {
        button.setBackground(box(color, 15));
        button.setTextColor(ink);
    }
    private void enabled(View view, boolean enabled) {
        view.setEnabled(enabled);
        view.setAlpha(enabled ? 1f : .48f);
    }
}
