package com.ettiancoder.linktest;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

public final class MainActivity extends Activity {
    private static final int BG = 0xff08111e, PANEL = 0xff112034, TEXT = 0xfff5f9ff;
    private static final int MUTED = 0xffb3c6db, MINT = 0xff7af2d3;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            render();
            ui.postDelayed(this, 400);
        }
    };
    private TextView status, time, detail, glasses, checks, history;
    private Button action, notifications;
    private TextView pairTitle, pairNumber, pairHint;
    private Button confirm, reject, forget;
    private LinearLayout decisions;
    private Pairing.Prompt shown;
    private AlertDialog dialog;
    private boolean resumed;
    private boolean stopping;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinkState.init(this);
        ScrollView page = new ScrollView(this);
        page.setBackgroundColor(BG);
        page.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });
        LinearLayout body = column();
        body.setPadding(dp(20), dp(20), dp(20), dp(32));
        page.addView(body);
        label(body, "星河接收", 26, TEXT, true, 0);
        label(body, "本机通信测试    /    127.0.0.1:38761", 14, MUTED, false, 4);

        LinearLayout card = column();
        GradientDrawable surface = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xff103d42, 0xff132839, 0xff132038});
        surface.setCornerRadius(dp(24));
        card.setBackground(surface);
        card.setPadding(dp(22), dp(20), dp(22), dp(22));
        status = label(card, "", 15, MINT, true, 0);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        time = label(card, "", 48, TEXT, true, 2);
        time.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        time.setIncludeFontPadding(false);
        detail = label(card, "", 14, MUTED, false, 10);
        LinearLayout counters = new LinearLayout(this);
        glasses = counter(counters, "眼镜消息");
        checks = counter(counters, "手机和 USB 自检");
        add(card, counters, 20);
        add(body, card, 22);

        action = button();
        action.setTextSize(17);
        action.setOnClickListener(v -> {
            if (LinkState.active()) {
                stopping = true;
                LinkService.stop(this);
                render();
            } else {
                startReceiver();
            }
        });
        add(body, action, 16);
        LinearLayout pairing = column();
        pairing.setBackground(shape(PANEL));
        pairing.setPadding(dp(16), dp(14), dp(16), dp(14));
        pairTitle = label(pairing, "", 16, TEXT, true, 0);
        pairNumber = label(pairing, "", 30, MINT, true, 6);
        pairNumber.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        pairNumber.setLetterSpacing(0.08f);
        pairHint = label(pairing, "", 14, MUTED, false, 6);
        decisions = new LinearLayout(this);
        reject = button();
        reject.setText("拒绝");
        reject.setTextColor(MUTED);
        reject.setBackground(shape(BG));
        reject.setOnClickListener(v -> {
            Pairing.reject(shown);
            render();
        });
        decisions.addView(reject, new LinearLayout.LayoutParams(0, -2, 1f));
        confirm = button();
        confirm.setText("确认配对");
        confirm.setTextColor(BG);
        confirm.setBackground(shape(MINT));
        confirm.setOnClickListener(v -> {
            if (shown != null) review(shown);
        });
        LinearLayout.LayoutParams right = new LinearLayout.LayoutParams(0, -2, 2f);
        right.leftMargin = dp(10);
        decisions.addView(confirm, right);
        add(pairing, decisions, 12);
        forget = button();
        forget.setText("解除配对");
        forget.setTextColor(MUTED);
        forget.setBackground(shape(BG));
        forget.setOnClickListener(v -> review(null));
        add(pairing, forget, 12);
        add(body, pairing, 16);
        notifications = button();
        notifications.setText("允许通知，方便从通知栏停止");
        notifications.setTextSize(14);
        notifications.setTextColor(MUTED);
        notifications.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= 33) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
            }
        });
        add(body, notifications, 4);

        label(body, "最近记录", 18, TEXT, true, 22);
        label(body, "来源按消息编号区分。手机只统计收到的消息，回执请在发送端核对。", 13, MUTED, false, 5);
        history = label(body, "", 14, TEXT, false, 12);
        history.setBackground(shape(PANEL));
        history.setPadding(dp(16), dp(16), dp(16), dp(16));
        label(body, "本机保留最近 12 条记录，只显示编号后 6 位。", 12, MUTED, false, 10);
        setContentView(page);
        render();
    }

    @Override protected void onPostResume() {
        super.onPostResume();
        if (BuildConfig.DEBUG && new java.io.File(getFilesDir(),"start.once").delete()) {
            startReceiver();
        }
    }

    private void startReceiver() {
        if (!LinkState.requestStart()) return;
        try {
            LinkService.start(this);
        } catch (RuntimeException denied) {
            LinkState.closed("启动失败 · 请保持应用在前台再试");
        }
        render();
    }

    @Override protected void onStart() {
        super.onStart();
        ui.post(tick);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        render();
    }

    @Override protected void onPause() {
        resumed = false;
        if (dialog != null) dialog.dismiss();
        super.onPause();
    }

    private boolean unlocked() {
        return resumed && !getSystemService(KeyguardManager.class).isDeviceLocked();
    }

    private void review(Pairing.Prompt request) {
        if (!unlocked() || dialog != null) return;
        boolean remove = request == null;
        if (remove ? Pairing.secret(this) == null : stopping || request != Pairing.pending()) return;
        AlertDialog review = new AlertDialog.Builder(this)
                .setTitle(remove ? "解除本机配对？" : "两端编号相同吗？")
                .setMessage(remove ? "解除后旧配对将失效。如需更换，请重新接收并核对编号。"
                        : "请核对「星河通信」显示的编号为 " + request.number + "。若非本人发起，请取消并拒绝。")
                .setNegativeButton("取消", null)
                .setPositiveButton(remove ? "确认解除" : "编号一致，确认", (d, which) -> {
                    if (!unlocked()) return;
                    if (remove) Pairing.forget(this);
                    else if (stopping || !Pairing.approve(this, request)) {
                        Toast.makeText(this, "请求已失效，请重新配对", Toast.LENGTH_SHORT).show();
                    }
                    render();
                }).create();
        dialog = review;
        review.setOnDismissListener(d -> { if (dialog == review) dialog = null; });
        review.show();
        review.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
    }

    private void renderPairing() {
        Pairing.Prompt pending = stopping ? null : Pairing.pending();
        if (shown != pending && dialog != null) dialog.dismiss();
        shown = pending;
        String value = Pairing.secret(this);
        boolean paired = value != null;
        pairNumber.setVisibility(pending != null || paired ? View.VISIBLE : View.GONE);
        decisions.setVisibility(pending != null ? View.VISIBLE : View.GONE);
        forget.setVisibility(paired ? View.VISIBLE : View.GONE);
        if (pending != null) {
            long seconds = Math.max(0, (pending.until - SystemClock.elapsedRealtime() + 999) / 1000);
            text(pairTitle, "待确认 · 剩余 " + seconds + " 秒");
            text(pairNumber, pending.number);
            text(pairHint, "与「星河通信」核对编号。编号不同或非本人发起，请拒绝。");
        } else if (paired) {
            text(pairTitle, "已配对 · 本机编号");
            text(pairNumber, Pairing.fingerprint(value));
            text(pairHint, "配对已保存，可停止接收。如要更换，请先解除配对。");
        } else {
            text(pairTitle, "本机配对");
            text(pairNumber, "");
            text(pairHint, "先点开始接收，在雷鸟「星河通信」手机页点「配对手机」，核对两端编号后确认。");
        }
    }

    @Override protected void onStop() {
        ui.removeCallbacks(tick);
        super.onStop();
    }

    private void render() {
        boolean active = LinkState.active();
        boolean opening = LinkState.opening();
        if (!active) stopping = false;
        text(status, opening ? "正在启动" : active ? "接收中 · 剩余时间" :
                LinkState.reason().isEmpty() ? "准备就绪 · 接收时长" : "已停止 · 下轮接收时长");
        long seconds = active ? LinkState.secondsLeft() : 300;
        text(time, String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60));
        renderPairing();
        text(detail, opening ? "正在连接本机端口…" :
                shown != null ? "收到配对请求，请保持手机解锁并核对下方编号。" :
                active ? "现在可以锁屏。请从眼镜发送测试消息，再核对回执编号。" :
                LinkState.reason().isEmpty() ? "点「开始接收」后，从眼镜发送消息。每轮独立计数。" : LinkState.reason());
        text(glasses, Integer.toString(LinkState.glasses()));
        text(checks, Integer.toString(LinkState.checks()));
        String events = LinkState.history();
        text(history, events.isEmpty() ? "还没有测试记录" : events);
        text(action, stopping ? "正在停止" : opening ? "正在启动" : active ? "停止接收" : "开始接收");
        action.setEnabled(!opening && !stopping);
        if (action.getTag() == null || action.isSelected() != active) {
            action.setTag(Boolean.TRUE);
            action.setSelected(active);
            action.setTextColor(active ? MINT : BG);
            action.setBackground(new RippleDrawable(ColorStateList.valueOf(0x32ffffff),
                    shape(active ? 0xff1e4948 : MINT), null));
        }
        boolean canRequest = Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED;
        notifications.setVisibility(canRequest ? View.VISIBLE : View.GONE);
    }

    private static void text(TextView view, String value) {
        if (!value.contentEquals(view.getText())) view.setText(value);
    }

    private TextView counter(LinearLayout parent, String name) {
        LinearLayout item = column();
        label(item, name, 13, MUTED, false, 0);
        TextView value = label(item, "0", 28, MINT, true, 2);
        parent.addView(item, new LinearLayout.LayoutParams(0, -2, 1f));
        return value;
    }

    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private void add(LinearLayout parent, View view, int gap) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(gap);
        parent.addView(view, params);
    }

    private TextView label(LinearLayout parent, String title, int size, int color, boolean bold, int gap) {
        TextView view = new TextView(this);
        view.setText(title);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setLineSpacing(dp(3), 1f);
        add(parent, view, gap);
        return view;
    }

    private Button button() {
        Button button = new Button(this);
        button.setBackgroundColor(BG);
        button.setMinHeight(dp(52));
        button.setGravity(Gravity.CENTER);
        button.setAllCaps(false);
        button.setFilterTouchesWhenObscured(true);
        return button;
    }

    private GradientDrawable shape(int color) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(16));
        return drawable;
    }
}
