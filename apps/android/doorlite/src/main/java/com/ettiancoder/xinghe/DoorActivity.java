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
    private TextView mode, headline, hint, record;
    private Button demo, live, stop, pair, clear;
    private CheckBox boot;
    private boolean asking, test, cleaning;
    private CancellationSignal challenge;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().setHideOverlayWindows(true);
        DoorNotifications.create(this);
        if (DoorJournal.mode == DoorJournal.NONE) DoorJournal.interrupted(this);
        ScrollView page = new ScrollView(this);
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
        text(brand,"星河助手",22,PALE,true,0);
        text(brand,"配合雷鸟「星河开门」使用",13,MUTED,false,2);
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

        clear = button(body,"清理旧版本机凭据",v -> confirmCleanup());
        paint(clear,RED,PEACH);
        stop = button(body,"停止待命",v -> DoorService.stop(this));
        paint(stop,RED,PEACH);
        pair = button(body,"眼镜配对",v -> startActivity(new Intent().setClassName(
                getPackageName(),"com.ettiancoder.xingherelay.MainActivity")));
        paint(pair,TILE,MINT);
        demo = button(body,"开始演练 · 不开门",v -> prepare(true));
        paint(demo,MINT,INK);
        live = button(body,"启用真实蓝牙开锁",v -> prepare(false));
        paint(live,SLATE,PEACH);
        Button settings = button(body,"开锁通知与悬浮提醒设置",v -> startActivity(
                new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName())
                    .putExtra(Settings.EXTRA_CHANNEL_ID,DoorNotifications.ALERTS)));
        paint(settings,TILE,PALE);
        text(body,"日常使用",18,PALE,true,22);
        boot = new CheckBox(this);
        boot.setText("手机重启后，首次解锁时恢复待命");
        boot.setTextColor(PALE);
        boot.setFilterTouchesWhenObscured(true);
        boot.setChecked(DoorJournal.prefs(this).getBoolean("bootEnabled",true));
        boot.setOnCheckedChangeListener((v,checked) ->
                DoorJournal.prefs(this).edit().putBoolean("bootEnabled",checked).commit());
        add(body,boot,6);
        text(body,"仅 Android 13 及以上支持。请允许后台自启动，解锁后检查待命通知。演练或手动停止的待命不会恢复。",13,MUTED,false,2);
        text(body,"操作记录",18,PALE,true,23);
        text(body,"仅在本机保留最近 50 条，最新记录在上方",13,MUTED,false,4);
        record = text(body,"",14,PALE,false,10);
        record.setBackground(box(TILE,16));
        record.setPadding(dp(14),dp(12),dp(14),dp(12));
        record.setLineSpacing(dp(6),1);
        record.setMaxLines(8);
        record.setOnClickListener(v -> record.setMaxLines(record.getMaxLines()==8 ? Integer.MAX_VALUE : 8));
        text(body,"点记录展开或收起",12,MUTED,false,6);
        setContentView(page);
    }

    @Override protected void onStart() {
        super.onStart();
        DoorJournal.changed = update;
        render();
    }

    @Override protected void onStop() {
        DoorJournal.changed = null;
        ui.removeCallbacksAndMessages(null);
        if (challenge != null) { challenge.cancel(); challenge = null; }
        super.onStop();
    }

    private void render() {
        ui.removeCallbacks(update);
        boolean active = DoorJournal.mode != DoorJournal.NONE;
        boolean dry = DoorJournal.mode == TEST;
        boolean clean = Legacy.ready();
        Target target = clean ? Target.load(this) : null;
        if (target != null) ui.postDelayed(update, target.remaining());
        String state, title, details;
        if (!clean) {
            state = "升级准备";
            title = "蓝牙开锁已停用";
            details = "请先在雷鸟 App 的「星河开门」中保存蓝牙钥匙，再清理旧版凭据。若系统存储暂不可用，请解锁手机后重试。";
        } else if (active) {
            state = dry ? "蓝牙演练中 · 不连接门锁" : "蓝牙开锁已启用";
            title = DoorJournal.phase;
            details = dry ? "确认「星河开门」首页显示「蓝牙」。网络模式会真实开锁，无法演练。将手机页面切到后台，5 分钟内从眼镜主页打开应用。演练成功后自动停止。"
                    : "带手机靠近门锁，从眼镜主页打开「星河开门」。若选了「打开即开锁」，误启动也可能开门。停止待命只会拦截后续蓝牙请求。";
        } else {
            state = "蓝牙未待命";
            title = target == null ? "先配对，再演练" : "已演练 · 尾号 " + target.tail;
            details = target == null ? "先在雷鸟 App 打开「星河开门 → 蓝牙 · 星河助手」，登录通通锁并保存钥匙。回到这里点「眼镜配对」。已配对可直接开始演练。助手不保存电子钥匙。"
                    : "请与「星河开门」蓝牙页核对门锁地址末 4 位。演练时的钥匙授权最晚至 " + date(target.end) + "。换锁、换钥匙或重新配对后请再演练。";
            if (!DoorJournal.phase.isEmpty()) details += "\n" + DoorJournal.phase;
        }
        mode.setText(state);
        mode.setTextColor(active && !dry ? PEACH : MINT);
        headline.setText(title);
        hint.setText(details);
        boolean idle = !active && !asking && challenge == null && !cleaning;
        clear.setVisibility(clean ? View.GONE : View.VISIBLE);
        enabled(clear,idle);
        stop.setVisibility(active ? View.VISIBLE : View.GONE);
        stop.setText(DoorJournal.busy ? "停止后续请求" : "停止待命");
        for (View control : new View[]{demo,live,pair}) {
            control.setVisibility(!clean || active || (control == live && target == null) ? View.GONE : View.VISIBLE);
            enabled(control,idle);
        }
        enabled(boot,idle && clean);
        String log = DoorJournal.history(this);
        record.setText(log.isEmpty() ? "暂无操作记录" : log);
    }

    private void confirmCleanup() {
        if (Legacy.ready() || cleaning || DoorService.running()) return;
        new AlertDialog.Builder(this).setTitle("清理旧版星河助手凭据？")
                .setMessage("将永久移除本应用内旧版的电子钥匙、续期令牌和应用凭据。保留眼镜配对和操作记录。不会删除通通锁账号下的钥匙，也不会清理其他独立应用。")
                .setNegativeButton("取消",null).setPositiveButton("确认清理",(d,w) -> {
                    if (cleaning || DoorService.running() || isFinishing() || isDestroyed()) return;
                    cleaning = true;
                    render();
                    boolean ok = Legacy.removeAfterConfirmation(this);
                    cleaning = false;
                    DoorJournal.note(this,ok ? "已清理旧版本机凭据" : "清理未完成，蓝牙开锁保持停用");
                    if (!ok) tell("请解锁手机后重试，清理完成前无法开启蓝牙待命。");
                }).show();
    }

    private void prepare(boolean rehearsal) {
        if (DoorJournal.mode != DoorJournal.NONE || !Legacy.ready() || asking || challenge != null) return;
        test = rehearsal;
        ArrayList<String> permissions = new ArrayList<>();
        if (!DoorOperation.permitted(this)) {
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
                    .setMessage("请开启「开门待命」和「开锁请求与结果」两类通知，才能使用蓝牙待命。需要弹窗提醒时，请同时允许悬浮通知。")
                    .setNegativeButton("取消",null).setPositiveButton("通知设置",(d,w) ->
                            startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName()))).show();
            return;
        }
        if (!Legacy.ready() || DoorService.running()) return;
        if (!DoorOperation.permitted(this)) { tell("请允许附近设备权限"); return; }
        if (test) { DoorService.start(this,true,null); return; }
        Target target = Target.load(this);
        if (target == null) { tell("请先完成蓝牙演练"); return; }
        if (!getSystemService(KeyguardManager.class).isDeviceSecure()) { tell("请先为手机设置锁屏密码或图案"); return; }
        new AlertDialog.Builder(this).setTitle("启用真实蓝牙开锁？")
                .setMessage("仅限已演练的门锁，蓝牙地址尾号 " + target.tail + "。授权最晚至 " + date(target.end)
                        + "，每次开锁都需有效钥匙。\n"
                        + (boot.isChecked() ? "Android 13 及以上会在重启后首次解锁时尝试恢复待命。" : "重启后不恢复待命。")
                        + "\n\n手机锁屏时也能开锁。语音模式下，旁人或录音说出口令也可能开门。「打开即开锁」模式下，误启动也会发出开锁请求。"
                        + "\n\n请核对门锁，确认有权开锁并断开调试连接。")
                .setNegativeButton("取消",null).setPositiveButton("验证并启用",(d,w) -> authenticate(target)).show();
    }

    private void authenticate(Target target) {
        if (challenge != null || DoorService.running() || !Legacy.ready()) return;
        CancellationSignal current = new CancellationSignal();
        challenge = current;
        render();
        try {
            new BiometricPrompt.Builder(this).setTitle("启用星河开门 · 尾号 " + target.tail)
                    .setSubtitle("允许语音或打开应用直接开锁，手机锁屏时也生效")
                    .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG
                            | BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                    .build().authenticate(current,getMainExecutor(),new BiometricPrompt.AuthenticationCallback() {
                        @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                            if (challenge != current || current.isCanceled()) return;
                            challenge = null;
                            Target now = Target.load(DoorActivity.this);
                            if (now != null && now.matches(target.digest,target.pair) && now.end == target.end
                                    && DoorJournal.prefs(DoorActivity.this).edit()
                                            .putBoolean("bootEnabled",boot.isChecked()).commit())
                                DoorService.start(DoorActivity.this,false,now);
                            else tell("演练目标或有效期已变更，请重新演练");
                            render();
                        }
                        @Override public void onAuthenticationError(int code,CharSequence message) {
                            if (challenge == current) { challenge = null; render(); }
                        }
                    });
        } catch (RuntimeException unavailable) {
            challenge = null;
            render();
            tell("系统验证不可用，未开启开锁待命");
        }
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
