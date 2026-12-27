package com.ettiancoder.xinghe;

import android.Manifest;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.CancellationSignal;
import static com.ettiancoder.xinghe.DoorPermit.*;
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

public final class DoorActivity extends Activity {
    private static final int INK = 0xff081524, TILE = 0xff152b41, PALE = 0xffeef6ff, MUTED = 0xffafc6da;
    private static final int MINT = 0xff75ecd6, SLATE = 0xff253c52, PEACH = 0xffffcea8, RED = 0xff4b2631;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable update = this::render;
    private TextView mode, headline, hint, record, lock;
    private Button demo, live, stop, transfer, clear, day, week;
    private TextView cloudStatus;
    private CheckBox boot;
    private Button sync, unlink, pair;
    private DoorLogin login;
    private ScrollView page;
    private int hours = 24;
    private UsbImport receiver;
    private String pin;
    private boolean asking, test;
    private CancellationSignal challenge;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setHideOverlayWindows(true);
        DoorNotifications.create(this);
        if (DoorJournal.mode == DoorJournal.NONE) DoorJournal.interrupted(this);
        page = new ScrollView(this);
        page.setBackgroundColor(INK);
        LinearLayout body = layout(false);
        page.addView(body);
        page.setOnApplyWindowInsetsListener((view, window) -> {
            Insets pad = window.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            body.setPadding(dp(20)+pad.left,dp(24)+pad.top,dp(20)+pad.right,dp(36)+pad.bottom);
            return window;
        });
        LinearLayout top = layout(true);
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.mipmap.ic_launcher);
        icon.setBackground(box(INK,14));
        icon.setClipToOutline(true);
        top.addView(icon,dp(48),dp(48));
        LinearLayout brand = layout(false);
        brand.setPadding(dp(14),0,0,0);
        text(brand,getString(R.string.title),22,PALE,true,0);
        text(brand,"眼镜开门    /    本机蓝牙",13,MUTED,false,2);
        top.addView(brand);
        add(body,top,0);
        LinearLayout card = layout(false);
        card.setBackground(box(TILE,21));
        card.setPadding(dp(18),dp(18),dp(18),dp(18));
        mode = text(card,"",14,MINT,true,0);
        headline = text(card,"",23,PALE,true,8);
        headline.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        headline.setSaveEnabled(false);
        hint = text(card,"",15,MUTED,false,9);
        add(body,card,20);

        stop = button(body,"停止待命",v -> {
            if (receiver != null) cancelImport(); else DoorService.stop(this);
        });
        paint(stop,RED,PEACH);
        if (DoorEdition.UNIFIED) {
            pair = button(body,"眼镜配对",v -> startActivity(new Intent().setClassName(
                    getPackageName(),"com.ettiancoder.xingherelay.MainActivity")));
            paint(pair,TILE,MINT);
        }
        demo = button(body,"开始演练 · 不开门",v -> prepare(true));
        paint(demo,MINT,INK);
        live = button(body,DoorEdition.UNIFIED ? "启用真实蓝牙开锁" : "启用真实语音开锁",v -> prepare(false));
        paint(live,SLATE,PEACH);
        Button settings = button(body,"开锁通知与悬浮提醒设置",v -> startActivity(
                new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName())
                    .putExtra(Settings.EXTRA_CHANNEL_ID,DoorNotifications.ALERTS)));
        paint(settings,TILE,PALE);
        text(body,"日常使用",18,PALE,true,22);
        boot = new CheckBox(this);
        boot.setText("手机重启，首次解锁后恢复待命");
        boot.setTextColor(PALE);
        boot.setFilterTouchesWhenObscured(true);
        boot.setChecked(DoorJournal.prefs(this).getBoolean("bootEnabled",true));
        boot.setOnCheckedChangeListener((v,checked) ->
                DoorJournal.prefs(this).edit().putBoolean("bootEnabled",checked).commit());
        add(body,boot,6);
        text(body,"仅恢复上次已启用的开锁待命。停止待命后不会自动开启。",13,MUTED,false,2);
        cloudStatus = text(body,"",15,MINT,true,16);
        sync = button(body,"设置电子钥匙自动续期",v -> {
            if (DoorSync.configured(this)) {
                if (DoorSync.deleting(this)) DoorSync.disable(this);
                else DoorSync.manual(this);
                return;
            }
            KeyVault.Info target = KeyVault.renewalTarget(this);
            if (target == null) { tell("请先核对原钥匙的有效期和手机时间"); return; }
            login = new DoorLogin(this);
            login.show(target);
        });
        paint(sync,TILE,MINT);
        unlink = button(body,"关闭续期并移除同步授权",v -> new AlertDialog.Builder(this)
                .setTitle("停止自动续期？")
                .setMessage("清除续期服务保存的应用凭据和令牌。已缓存的钥匙仍可使用至本机到期时间。如需停用开门，请另点停止待命。")
                .setNegativeButton("取消",null)
                .setPositiveButton("移除", (d,w) -> DoorSync.disable(this)).show());
        paint(unlink,SLATE,PEACH);
        text(body,"操作记录",18,PALE,true,23);
        text(body,"仅存手机最近 50 条 · 新记录在上方",13,MUTED,false,4);
        record = text(body,"",14,PALE,false,10);
        record.setBackground(box(TILE,16));
        record.setPadding(dp(14),dp(12),dp(14),dp(12));
        record.setLineSpacing(dp(6),1);
        record.setMaxLines(8);
        record.setOnClickListener(v -> record.setMaxLines(record.getMaxLines()==8 ? Integer.MAX_VALUE : 8));
        text(body,"点记录展开或收起",12,MUTED,false,6);
        text(body,"本机电子钥匙",18,PALE,true,24);
        lock = text(body,"",14,MINT,false,8);
        text(body,"离线无法实时获知原管理员撤权。授权变化时立即停止并清除。以下期限只在下次导入时生效。",14,MUTED,false,6);
        LinearLayout durations = layout(true);
        day = duration(durations,"24 小时",24);
        week = duration(durations,"7 天",168);
        add(body,durations,12);
        transfer = button(body,"通过 USB 导入限期钥匙",v -> confirmImport());
        paint(transfer,SLATE,PALE);
        clear = button(body,"停止并清除本机钥匙",v -> confirmClear());
        paint(clear,RED,PEACH);
        setContentView(page);
    }

    @Override protected void onStart() {
        super.onStart();
        DoorJournal.changed = update;
        DoorSyncJob.reconcile(this);
        render();
    }

    @Override protected void onDestroy() {
        if (login != null) login.close();
        super.onDestroy();
    }

    @Override protected void onStop() {
        DoorJournal.changed = null;
        ui.removeCallbacksAndMessages(null);
        if (challenge != null) { challenge.cancel(); challenge = null; }
        if (receiver != null) cancelImport();
        super.onStop();
    }

    private void render() {
        ui.removeCallbacks(update);
        boolean active = DoorJournal.mode != DoorJournal.NONE;
        boolean dry = DoorJournal.mode == TEST;
        boolean importing = receiver != null;
        KeyVault.Info grant = KeyVault.info(this);
        boolean valid = grant != null && grant.cached;
        long left = KeyVault.expiresAt(this) - System.currentTimeMillis();
        if (left > 0) ui.postDelayed(update,grant == null ? Math.min(10_000,left) : left);
        mode.setText(importing ? "本机导入 · 90 秒" : !active ? (DoorEdition.UNIFIED ? "蓝牙开锁已关闭" : "语音开锁已关闭")
                : getString(dry ? R.string.test : R.string.active));
        mode.setTextColor(active && !dry ? PEACH : MINT);
        headline.setText(importing ? pin : !DoorJournal.phase.isEmpty() ? DoorJournal.phase :
                valid ? "可以开始演练" : "请先完成配对");
        hint.setText(importing ? R.string.import_help : !active ? R.string.idle : dry ? R.string.demo : R.string.live);
        stop.setVisibility(importing || active ? View.VISIBLE : View.GONE);
        stop.setText(importing ? "取消本次导入" : DoorJournal.busy ? "停止后续请求" : "停止待命");
        boolean idle = !active && !importing && !asking && challenge == null;
        boolean linked = DoorSync.configured(this), removing = DoorSync.deleting(this);
        boolean syncing = DoorSync.busy();
        if (pair != null) enabled(pair,idle && !syncing);
        boolean saved = KeyVault.hasRecord(this);
        boolean target = saved && (valid || KeyVault.renewalTarget(this) != null);
        long last = DoorSync.last(this);
        String info = DoorSync.status(this);
        if (last > 0 && linked && !removing) info += "\n最近同步 " + date(last);
        if (valid) info += "\n本机钥匙至 " + date(grant.expiresAt);
        cloudStatus.setText(info);
        enabled(boot,idle);
        sync.setText(removing ? "重试清除同步凭据" : linked ? "立即同步电子钥匙" : "设置电子钥匙自动续期");
        enabled(sync,!syncing && !importing && !asking && challenge == null && !DoorJournal.busy
                && (linked || target));
        unlink.setVisibility(linked && !removing ? View.VISIBLE : View.GONE);
        enabled(unlink,!importing && !asking && challenge == null);
        demo.setVisibility(!active && !importing ? View.VISIBLE : View.GONE);
        live.setVisibility(!active && !importing && valid ? View.VISIBLE : View.GONE);
        for (View v : new View[]{demo,live,transfer,day,week}) enabled(v,idle);
        for (View v : new View[]{transfer,day,week}) v.setVisibility(linked ? View.GONE : View.VISIBLE);
        clear.setVisibility(!importing && (saved || linked) ? View.VISIBLE : View.GONE);
        enabled(clear,!asking && challenge == null);
        paint(day,hours == 24 ? MINT : SLATE,hours == 24 ? INK : PALE);
        paint(week,hours == 168 ? MINT : SLATE,hours == 168 ? INK : PALE);
        lock.setText(valid ? getString(R.string.info,tail(grant),date(grant.expiresAt))
                : grant != null ? "原有广播授权不能开门，请重新导入钥匙"
                : target ? "本机缓存已过期，请联网同步" : saved ? "请联网校准系统时间" : "无有效钥匙，仍可演练");
        String lines = DoorJournal.history(this);
        record.setText(lines.isEmpty() ? "尚无操作记录" : lines);
        if (login != null) login.updated();
    }

    private static String tail(KeyVault.Info grant) {
        String hex = grant.mac.replace(":","");
        return hex.substring(hex.length()-4);
    }

    private void prepare(boolean rehearsal) {
        if (DoorJournal.mode != DoorJournal.NONE || receiver != null || asking || challenge != null) return;
        test = rehearsal;
        ArrayList<String> permissions = new ArrayList<>();
        if (!test && !DoorOperation.permitted(this)) {
            permissions.add(Manifest.permission.BLUETOOTH_SCAN);
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT);
        }
        if (Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            permissions.add(Manifest.permission.POST_NOTIFICATIONS);
        if (permissions.isEmpty()) confirm();
        else {
            asking = true;
            render();
            requestPermissions(permissions.toArray(new String[0]),71);
        }
    }

    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] results) {
        super.onRequestPermissionsResult(code,permissions,results);
        if (code != 71 || !asking) return;
        asking = false;
        render();
        if (results.length > 0) confirm();
    }

    private void confirm() {
        if (!DoorNotifications.enabled(this)) {
            new AlertDialog.Builder(this).setTitle("请允许开锁通知")
                    .setMessage("通知未开启时不会开锁。希望看到弹窗时，还需允许悬浮通知。")
                    .setNegativeButton("取消",null).setPositiveButton("通知设置",(d,w) ->
                            startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName()))).show();
            return;
        }
        if (test) { DoorService.start(this,true,""); return; }
        if (!DoorOperation.permitted(this)) { tell("请允许附近设备权限"); return; }
        KeyVault.Info grant = KeyVault.info(this);
        if (grant == null || !grant.cached) { tell("请导入有效电子钥匙"); return; }
        new AlertDialog.Builder(this).setTitle("允许眼镜直接开锁？")
                .setMessage("目标锁蓝牙地址尾号 " + tail(grant) + "，本机钥匙截止 " + date(grant.expiresAt)
                    + "。\n同步成功可连续待命，最晚至原授权 " + date(grant.keyEnd) + "。\n"
                    + (boot.isChecked() ? "重启后首次解锁会自动恢复待命。" : "重启后不恢复待命。")
                    + (DoorEdition.UNIFIED
                    ? "\n\n授权涵盖语音口令和打开即开锁。可在雷鸟手机页切换，手机锁屏时也会执行，无需再次确认。自动模式下误启动应用也可能开门。语音模式可能被录音或旁人触发。"
                    : "\n\n手机锁屏时也会执行。听到「开锁」后会立即尝试开门，无需再次确认。录音和旁人声音也可能触发，通知无法拦截。")
                    + "\n\n请确认本人有权限，已退出调试，并已核对门锁。")
                .setNegativeButton("取消",null).setPositiveButton("验证并启用",(d,w) -> authenticate(grant)).show();
    }

    private void authenticate(KeyVault.Info grant) {
        if (!getSystemService(KeyguardManager.class).isDeviceSecure() || challenge != null) return;
        CancellationSignal current = new CancellationSignal();
        challenge = current;
        render();
        try {
            new BiometricPrompt.Builder(this).setTitle("启用星河开门 · 尾号 " + tail(grant))
                    .setSubtitle(DoorEdition.UNIFIED ? "允许语音或打开应用直接开锁，手机锁屏时也生效"
                            : "允许已配对眼镜在手机锁屏时直接开锁")
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG
                            | BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                    .build().authenticate(current,getMainExecutor(),new BiometricPrompt.AuthenticationCallback() {
                        @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                            if (challenge != current || current.isCanceled()) return;
                            challenge = null;
                            KeyVault.Info now = KeyVault.info(DoorActivity.this);
                            if (now != null && now.cached && grant.tag.equals(now.tag) && receiver == null
                                    && DoorJournal.prefs(DoorActivity.this).edit()
                                            .putBoolean("bootEnabled",boot.isChecked()).commit())
                                DoorService.start(DoorActivity.this,false,grant.tag);
                            render();
                        }
                        @Override public void onAuthenticationError(int code,CharSequence message) {
                            if (challenge == current) { challenge = null; render(); }
                        }
                    });
        } catch (RuntimeException denied) {
            challenge = null;
            render();
            tell("系统验证不可用，未开启开锁待命");
        }
    }

    private void confirmImport() {
        if (DoorJournal.mode != DoorJournal.NONE || receiver != null) return;
        new AlertDialog.Builder(this).setTitle("导入本人获准使用的电子钥匙？")
                .setMessage("在 Mac 选择缓存模式 2，期限选择 " + (hours == 24 ? "1（24 小时）" : "7（7 天）")
                        + "。仅更新本机副本，导入后仍需在本机明确启用真实开锁。")
                .setNegativeButton("取消",null).setPositiveButton("开始接收",(d,w) -> beginImport()).show();
    }

    private void beginImport() {
        DoorService.stop(this);
        receiver = new UsbImport(this,true,hours,message -> {
            receiver = null;
            pin = null;
            DoorJournal.phase = "";
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            DoorJournal.note(this,message);
            tell(message);
        });
        try {
            pin = receiver.start();
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            render();
            page.scrollTo(0,0);
        } catch (KeyVault.Failure denied) { cancelImport(); tell(denied.getMessage()); }
    }

    private void cancelImport() {
        if (receiver != null) receiver.close();
        receiver = null;
        pin = null;
        headline.setText("");
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        render();
    }

    private void confirmClear() {
        new AlertDialog.Builder(this).setTitle("删除本机电子钥匙？")
                .setMessage("停止待命和自动续期，清除本机钥匙及同步凭据。已发出的指令无法撤回。不会删除通通锁中的电子钥匙。")
                .setNegativeButton("取消",null).setPositiveButton("清除",(d,w) -> {
                    DoorService.stop(this);
                    DoorSync.disable(this);
                    KeyVault.clear(this);
                    DoorJournal.phase = "";
                    DoorJournal.note(this,"已清除本机钥匙");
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
        button.setFilterTouchesWhenObscured(true);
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
