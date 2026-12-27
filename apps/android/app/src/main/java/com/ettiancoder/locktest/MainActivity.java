package com.ettiancoder.locktest;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothManager;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Locale;

public final class MainActivity extends Activity {
    private static final int INK = 0xff070e1d, PANEL = 0xff111e33, PAPER = 0xfff3f8ff;
    private static final int MUTED = 0xffb2c3dc, MINT = 0xff76eed6, SLATE = 0xff233650;
    private static final int[] DELAYS = {0, 30, 120};
    private static final int PERMISSIONS = 130;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Button[] choices = new Button[DELAYS.length];
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            render();
            ui.postDelayed(this, 400);
        }
    };
    private TextView title, detail, mode, log, tip, delayLabel;
    private LinearLayout segments;
    private Button simulate, transfer, measure, stop, glasses;
    private UsbTransfer receiver;
    private long receiveUntil;
    private long startingUntil;
    private int seconds = 30;
    private boolean permissionForTransfer;
    private boolean waitingPermission;
    private boolean permissionPrompted;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (saved != null) seconds = saved.getInt("seconds", 30);
        ScrollView page = new ScrollView(this);
        page.setBackgroundColor(INK);
        page.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets edge = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            v.setPadding(edge.left, edge.top, edge.right, edge.bottom);
            return insets;
        });
        LinearLayout body = column();
        body.setPadding(dp(20), dp(18), dp(20), dp(32));
        page.addView(body);
        LinearLayout top = row();
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.mipmap.ic_launcher);
        icon.setBackground(shape(INK, 14));
        icon.setClipToOutline(true);
        top.addView(icon, dp(48), dp(48));
        LinearLayout headings = column();
        headings.setPadding(dp(13), 0, 0, 0);
        label(headings, "星河助手", 22, PAPER, true, 0);
        label(headings, "门锁电量测试    /    只读版", 13, MUTED, false, 2);
        top.addView(headings);
        add(body, top, 0);

        LinearLayout status = column();
        GradientDrawable gradient = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[]{0xff113348, 0xff132238, 0xff17203c});
        gradient.setCornerRadius(dp(22));
        status.setBackground(gradient);
        status.setPadding(dp(20), dp(18), dp(20), dp(22));
        mode = label(status, "", 13, MINT, true, 0);
        title = label(status, "", 26, PAPER, true, 8);
        title.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        detail = label(status, "", 14, MUTED, false, 9);
        add(body, status, 24);

        glasses = button("等待眼镜查询", v -> confirmGlasses());
        add(body, glasses, 14);
        delayLabel = label(body, "多久后开始", 16, PAPER, true, 24);
        segments = row();
        for (int i = 0; i < DELAYS.length; i++) {
            int value = DELAYS[i];
            Button b = button(value == 0 ? "立即" : value + " 秒", v -> {
                seconds = value;
                render();
            });
            LinearLayout.LayoutParams box = new LinearLayout.LayoutParams(0, dp(48), 1f);
            if (i > 0) box.leftMargin = dp(8);
            segments.addView(b, box);
            choices[i] = b;
        }
        add(body, segments, 10);
        tip = label(body, "", 13, MUTED, false, 9);
        simulate = button("模拟锁屏测试", v -> prepare(false));
        transfer = button("接收钥匙", v -> prepare(true));
        measure = button("读取一次门锁电量", v -> confirmRead());
        stop = button("取消", v -> cancel());
        for (Button b : new Button[]{simulate, transfer, measure, stop}) add(body, b, 12);

        label(body, "最近记录", 16, PAPER, true, 24);
        log = label(body, "", 14, MUTED, false, 10);
        log.setBackground(shape(PANEL, 18));
        log.setPadding(dp(16), dp(14), dp(16), dp(14));
        log.setLineSpacing(dp(5), 1f);
        label(body, "仅保留最近 12 条本机记录。此版本无法开锁。", 12, MUTED, false, 12);
        setContentView(page);
        paint(simulate, MINT, INK);
        paint(glasses, MINT, INK);
        paint(measure, SLATE, PAPER);
        paint(transfer, SLATE, PAPER);
        paint(stop, 0xff382532, 0xffffc1b6);
    }

    @Override protected void onStart() {
        super.onStart();
        ui.post(tick);
    }

    @Override protected void onStop() {
        ui.removeCallbacks(tick);
        if (receiver != null) {
            receiver.cancel();
            receiver = null;
            ProbeState.record("接收已取消 · 页面离开前台");
        }
        // A locked screen must not stop an explicitly scheduled reading.
        if (!ProbeState.active() && startingUntil <= SystemClock.elapsedRealtime()) ProbeState.clear();
        super.onStop();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putInt("seconds", seconds);
        super.onSaveInstanceState(state);
    }

    private void prepare(boolean forTransfer) {
        if (waitingPermission || receiver != null || ProbeState.active()) return;
        ArrayList<String> permissions = new ArrayList<>();
        if (forTransfer) {
            if ((getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) == 0) {
                ProbeState.record("仅调试包支持 USB 接收");
                return;
            }
            for (String p : new String[]{Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_CONNECT}) {
                if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) permissions.add(p);
            }
        }
        if (Build.VERSION.SDK_INT >= 33 && !permissionPrompted &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            permissionPrompted = true;
            permissions.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!permissions.isEmpty()) {
            permissionForTransfer = forTransfer;
            waitingPermission = true;
            requestPermissions(permissions.toArray(new String[0]), PERMISSIONS);
            return;
        }
        if (forTransfer) receive(); else startTest(false);
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request != PERMISSIONS || !waitingPermission) return;
        waitingPermission = false;
        if (results.length == 0 || isFinishing() || isDestroyed()) return;
        if (permissionForTransfer && (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN)
                != PackageManager.PERMISSION_GRANTED || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED)) {
            ProbeState.record("请在应用设置中允许附近设备权限");
            return;
        }
        prepare(permissionForTransfer);
    }

    private void receive() {
        try {
            BluetoothManager manager = getSystemService(BluetoothManager.class);
            if (manager == null || manager.getAdapter() == null || !manager.getAdapter().isEnabled()) {
                ProbeState.record("请打开手机蓝牙，再接收钥匙");
                return;
            }
        } catch (SecurityException denied) {
            ProbeState.record("请在应用设置中允许附近设备权限");
            return;
        }
        UsbTransfer current = new UsbTransfer(this);
        receiver = current;
        receiveUntil = SystemClock.elapsedRealtime() + 90_000L;
        render();
        new Thread(() -> {
            current.receive();
            ui.post(() -> {
                if (receiver != current) return;
                receiver = null;
                render();
            });
        }, "LockTest-usb").start();
    }

    private void confirmGlasses() {
        if (ProbeState.remainingMs() < 1_000 || ProbeState.active() || receiver != null) return;
        new AlertDialog.Builder(this).setTitle("允许眼镜查询一次电量？")
                .setMessage("请先在「星河接收」完成配对。确认后，在本次钥匙的剩余有效期内，"
                        + "收到查询才通过蓝牙读取一次门锁电量。仅回传电量百分比或失败状态。"
                        + "下方定时设置不生效，查询结束、取消或到期即清除本次钥匙。")
                .setNegativeButton("返回", null)
                .setPositiveButton("确认等待", (dialog, which) -> startTest(true, true)).show();
    }

    private void confirmRead() {
        if (ProbeState.remainingMs() <= seconds * 1000L + 25_000) {
            ProbeState.record("剩余时间不足 · 请缩短等待时间或重新接收");
            return;
        }
        new AlertDialog.Builder(this).setTitle("读取门锁电量？")
                .setMessage((seconds == 0 ? "现在" : seconds + " 秒后")
                        + "通过蓝牙读取刚才在 Mac 上选定的门锁。只读一次，完成或取消后清除本次钥匙。")
                .setNegativeButton("返回", null)
                .setPositiveButton("确认读取", (dialog, which) -> startTest(true)).show();
    }

    private void startTest(boolean real) {
        startTest(real, false);
    }

    private void startTest(boolean real, boolean fromGlasses) {
        if (ProbeState.active() || receiver != null || startingUntil > SystemClock.elapsedRealtime()
                || (real && ProbeState.remainingMs() == 0)) return;
        try {
            startingUntil = SystemClock.elapsedRealtime() + 4000;
            if (fromGlasses) ProbeService.waitForGlasses(this);
            else ProbeService.start(this, real, seconds);
        } catch (RuntimeException denied) {
            startingUntil = 0;
            ProbeState.finish("服务未启动 · 请保持测试页面可见后重试");
        }
        render();
    }

    private void cancel() {
        if (receiver != null) {
            receiver.cancel();
            receiver = null;
        }
        startingUntil = 0;
        ProbeState.clear();
        if (ProbeState.active()) ProbeService.cancel(this);
        else ProbeState.record("已取消 · 本次钥匙已清除");
        render();
    }

    private void render() {
        boolean active = ProbeState.active();
        if (active) startingUntil = 0;
        boolean starting = !active && startingUntil > SystemClock.elapsedRealtime();
        boolean waiting = receiver != null;
        long remaining = ProbeState.remainingMs();
        boolean loaded = remaining > 0;
        boolean idle = !active && !waiting && !starting;
        ProbeState.Bridge phase = ProbeState.bridge();
        boolean linked = phase != ProbeState.Bridge.OFF;
        visible(glasses, idle && loaded);
        visible(delayLabel, !linked);
        visible(segments, !linked);
        text(delayLabel, loaded ? "或按时间读取一次" : "多久后开始");
        for (int i = 0; i < choices.length; i++) {
            boolean selected = DELAYS[i] == seconds;
            Button b = choices[i];
            if (b.getTag() == null || b.isSelected() != selected) {
                b.setTag("ready");
                b.setSelected(selected);
                paint(b, selected ? 0xff15504e : PANEL, selected ? MINT : MUTED);
            }
            b.setEnabled(idle);
        }
        visible(simulate, idle && !loaded);
        visible(transfer, idle && !loaded);
        visible(measure, idle && loaded);
        visible(stop, active || waiting || (idle && loaded));
        text(stop, linked ? "停止眼镜查询" : active ? "停止本次测试" : waiting ? "取消接收" : "清除本次钥匙");
        String last = ProbeState.latest();
        String[] parts = last.split(" · 设备", 2);
        String description;
        if (linked) {
            text(mode, "眼镜查询  /  仅一次");
            if (phase == ProbeState.Bridge.CONNECTING) {
                text(title, "正在连接星河接收");
                description = "请保持此页亮屏，等待配对确认。";
            } else if (phase == ProbeState.Bridge.WAITING) {
                text(title, "等待眼镜查询");
                long left = (remaining + 999) / 1000;
                description = String.format(Locale.ROOT, "现在可以锁屏。请从眼镜查询，剩余 %d:%02d。"
                        + "未收到查询时不会读取。", left / 60, left % 60);
            } else if (phase == ProbeState.Bridge.READING) {
                text(title, "已收到查询");
                description = "正在通过蓝牙读取电量，最长等待 25 秒。";
            } else {
                text(title, "正在回传结果");
                description = "本次钥匙已清除，正在等待星河接收确认。";
            }
        } else if (active || starting) {
            long left = ProbeState.secondsToGo();
            text(mode, starting ? "正在准备" : ProbeState.usingBle() ? "蓝牙读取" : "本地模拟");
            text(title, starting ? "启动中" : left > 0 ? left + " 秒后执行" : "正在等待回执");
            description = starting ? "请等待服务就绪。" : "可以锁屏了。等待测试结束后，解锁查看下方记录。";
        } else if (waiting) {
            text(mode, "USB  /  仅本次接收");
            boolean ready = receiver.isReady();
            text(title, ready ? "等待 Mac 发送" : "正在连接");
            description = ready ? "保持此页亮屏，在 Mac 终端确认发送。剩余 "
                    + Math.max(0, (receiveUntil - SystemClock.elapsedRealtime() + 999) / 1000) + " 秒。"
                    : "请保持此页亮屏，等待 USB 通道就绪。";
        } else if (loaded) {
            text(mode, "蓝牙  /  仅一次");
            text(title, "钥匙已就绪");
            description = String.format(Locale.ROOT, "可拔掉数据线。请先选择眼镜查询或定时读取，再锁屏。剩余 %d:%02d",
                    remaining / 60000, remaining / 1000 % 60);
        } else {
            text(mode, last.isEmpty() ? "准备就绪" : "最近一次");
            text(title, last.isEmpty() ? "先试一次锁屏" : parts[0]);
            description = parts.length > 1 ? "设备" + parts[1] :
                    "模拟测试只核对锁屏状态，不使用蓝牙。读真实电量前，请先在 Mac 上验证电子钥匙。";
        }
        text(detail, description);
        text(tip, linked ? "请让手机保持在门锁的蓝牙范围内。" :
                loaded ? "在门锁的蓝牙范围内执行，最长等待回执 25 秒。" :
                "首次建议选 30 秒，启动后按电源键锁屏。");
        String events = ProbeState.events();
        text(log, events.isEmpty() ? "暂无记录" : events.replace("\n", "\n\n"));
    }

    private void text(TextView v, String value) {
        if (!value.contentEquals(v.getText())) v.setText(value);
    }
    private void visible(View v, boolean show) { v.setVisibility(show ? View.VISIBLE : View.GONE); }
    private int dp(int size) { return Math.round(size * getResources().getDisplayMetrics().density); }
    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }
    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(this);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }
    private void add(LinearLayout parent, View child, int gap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(gap);
        parent.addView(child, lp);
    }
    private TextView label(LinearLayout parent, String value, int size, int color, boolean bold, int gap) {
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextSize(size);
        v.setTextColor(color);
        if (bold) v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setLineSpacing(dp(2), 1f);
        add(parent, v, gap);
        return v;
    }
    private Button button(String caption, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setTextSize(16);
        b.setMinHeight(dp(54));
        b.setText(caption);
        b.setOnClickListener(listener);
        b.setFilterTouchesWhenObscured(true);
        return b;
    }
    private GradientDrawable shape(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }
    private void paint(Button b, int bg, int color) {
        b.setTextColor(color);
        b.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(0x20ffffff), shape(bg, 15), null));
    }
}
