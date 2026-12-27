package com.ettiancoder.xinghe;

import static com.ettiancoder.xinghe.DoorPermit.*;

import android.app.KeyguardManager;
import android.app.NotificationManager;
import android.app.Service;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.*;

import java.util.UUID;

/** Foreground standby. Only the signature-bound relay can deliver a fresh, signed request. */
public final class DoorService extends Service implements ServiceConnection {
    static final String STOP = "door.stop";
    static final String BOOT = "door.boot";
    private static final String START = "door.start";
    private static final String RELAY = "com.ettiancoder.xinghe";
    private static final String RELAY_NAME = "内置配对服务";
    private static final String SERVICE = "com.ettiancoder.xingherelay.DoorRelayService";
    private static final int ARM=1, READY=2, QUERY=3, RESULT=4, ACK=5, FAIL=6, CANCEL=7, NACK=8;
    private static DoorService live;
    private final Handler main = new Handler(Looper.getMainLooper(), this::receive);
    private final Messenger local = new Messenger(main);
    private final String instance = UUID.randomUUID().toString();
    private final Runnable connectionTimeout = () -> end("配对服务连接超时");
    private final Runnable responseTimeout = () -> end("眼镜未确认收到结果，请查看操作记录并现场核实");
    private final Runnable expire = () -> end("待命已到期");
    private Messenger peer;
    private DoorPermit permit;
    private DoorOperation operation;
    private PowerManager.WakeLock wake;
    private int uid, mode, request, code;
    private boolean bound, stopped, ready, recorded, answered, restore;
    private String keyTag, pairId, label;
    private long deadline, nextAllowed;
    private Lease rehearsal;
    private long bootLimit;
    private boolean bootRestore;
    private boolean watchingShutdown, shuttingDown;
    private final BroadcastReceiver shutdown = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent event) {
            if (!Intent.ACTION_SHUTDOWN.equals(event.getAction()) || stopped) return;
            // Relinquish the relay before the OS tears down its process. An idle
            // verified binding may be restored, never a pending transaction.
            shuttingDown = ready && request == 0 && mode == VOICE
                    && DoorJournal.prefs(c).getBoolean("bootEnabled",false);
            end("手机关机 · 已停止本次待命");
        }
    };

    static boolean running() { return live != null; }

    static void start(Context c, boolean test, Target target) {
        if (live != null || !Legacy.ready() || test != (target == null)) return;
        try {
            c.startForegroundService(new Intent(c, DoorService.class).setAction(START)
                    .putExtra("mode", test ? TEST : VOICE).putExtra("keyTag",test ? "" : target.digest)
                    .putExtra("pairId",test ? null : target.pair));
        } catch (RuntimeException denied) {
            DoorJournal.note(c, "系统未允许开启待命");
        }
    }

    static void stop(Context c) {
        if (live != null) live.end("已停止待命");
        else {
            disarm(c);
            c.stopService(new Intent(c, DoorService.class));
        }
    }

    static void disarm(Context c) {
        DoorJournal.prefs(c).edit().remove("optIn").remove("pairId")
                .remove("armedAt").remove("armedBoot").commit();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) {
            if (live == this && instance.equals(intent.getIdentifier())) end("已从通知停止待命");
            else if (live == null) { disarm(this); stopSelf(startId); }
            return live == this && mode == VOICE ? START_STICKY : START_NOT_STICKY;
        }
        if (live == this) return mode == VOICE ? START_STICKY : START_NOT_STICKY;
        if (stopped) { stopSelf(); return START_NOT_STICKY; }
        live = this;
        try {
            DoorNotifications.create(this);
            SharedPreferences prefs = DoorJournal.prefs(this);
            bootRestore = intent != null && BOOT.equals(intent.getAction());
            restore = intent == null || bootRestore;
            mode = restore ? VOICE : intent.getIntExtra("mode", -1);
            keyTag = restore ? prefs.getString("optIn", null) : intent.getStringExtra("keyTag");
            pairId = restore ? prefs.getString("pairId", null) : intent.getStringExtra("pairId");
            if (!Legacy.ready() || DoorJournal.interrupted(this) || !DoorNotifications.enabled(this)
                    || (mode == VOICE && pairId == null) ||
                    (restore && (pairId == null || prefs.getInt("armedBoot",-1) != DoorBoot.count(this)
                            || prefs.getLong("armedAt",0) <= 0))
                    || (bootRestore && !prefs.getBoolean("bootEnabled",false))
                    || (!restore && !START.equals(intent.getAction())) ||
                    keyTag == null || !(mode == TEST || mode == VOICE)) {
                end("无法恢复待命，请检查通知与操作记录");
                return START_NOT_STICKY;
            }
            if (!restore) disarm(this);
            if (!DoorOperation.permitted(this)) {
                end("请先允许附近设备权限");
                return START_NOT_STICKY;
            }
            startForeground(DoorNotifications.STANDBY, DoorNotifications.standby(this, instance,
                    "正在连接" + RELAY_NAME), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            DoorJournal.mode = mode;
            if (mode == VOICE && Build.VERSION.SDK_INT >= 33) {
                registerReceiver(shutdown,new IntentFilter(Intent.ACTION_SHUTDOWN),RECEIVER_NOT_EXPORTED);
                watchingShutdown = true;
            }
            // A sticky restart can interrupt the post-boot time check.
            // Restore only this pair and the rehearsed identity, never a request.
            if (restore) bootLimit = SystemClock.elapsedRealtime() + 5 * 60_000;
            connectWhenReady();
        } catch (RuntimeException failure) {
            end("待命启动失败，请检查蓝牙、附近设备和通知权限");
        }
        return mode == VOICE && !stopped ? START_STICKY : START_NOT_STICKY;
    }

    private void connectWhenReady() {
        if (stopped) return;
        try {
            long remaining = 5 * 60_000L;
            if (mode == VOICE) {
                Target target = currentTarget();
                if (bootLimit != 0 && target == null) {
                    if (SystemClock.elapsedRealtime() >= bootLimit) {
                        end("开机未能核验授权。请联网校时后手动启用，或离线重新演练");
                        return;
                    }
                    phase("开机恢复中 · 等待系统校时，离线可停止后重新演练");
                    main.postDelayed(this::connectWhenReady,15_000);
                    return;
                }
                if (target == null || (!restore && getSystemService(KeyguardManager.class).isDeviceLocked())) {
                    end("请重新演练并确认开锁权限");
                    return;
                }
                remaining = target.remaining();
                if (remaining <= 0) { end("钥匙已到期"); return; }
            }
            bootLimit = 0;
            deadline = SystemClock.elapsedRealtime() + remaining;
            main.postDelayed(expire, remaining);
            phase("正在连接" + RELAY_NAME);
            uid = getPackageManager().getPackageUid(RELAY,0);
            if (!trusted(uid)) { end(RELAY_NAME + "签名不符"); return; }
            bound = bindService(new Intent().setClassName(RELAY, SERVICE), this, BIND_AUTO_CREATE);
            if (!bound) end("无法连接内置配对服务，请重试");
            else main.postDelayed(connectionTimeout, 8000);
        } catch (PackageManager.NameNotFoundException | RuntimeException failure) {
            end("连接失败，请检查助手的后台权限和眼镜配对状态");
        }
    }

    private Target currentTarget() {
        if (!Legacy.ready() || mode != VOICE || !getSystemService(KeyguardManager.class).isDeviceSecure()) return null;
        Target target = Target.load(this);
        return target != null && target.matches(keyTag,pairId) ? target : null;
    }

    private boolean trusted(int sender) {
        try {
            PackageManager pm = getPackageManager();
            return sender == uid && pm.getPackageUid(RELAY, 0) == uid &&
                    pm.checkSignatures(getPackageName(), RELAY) == PackageManager.SIGNATURE_MATCH;
        } catch (PackageManager.NameNotFoundException | RuntimeException e) { return false; }
    }

    @Override public void onServiceConnected(ComponentName name, IBinder binder) {
        if (stopped) return;
        if (!RELAY.equals(name.getPackageName()) || !trusted(uid) || peer != null) {
            end("配对服务状态异常"); return;
        }
        peer = new Messenger(binder);
        arm();
    }

    private void arm() {
        if (stopped) return;
        long start = SystemClock.elapsedRealtime();
        Target target = mode == VOICE ? currentTarget() : null;
        if (start >= deadline || (mode == VOICE && (target == null || target.remaining() <= 0))) {
            expire.run(); return;
        }
        permit = mode == VOICE ? DoorPermit.forBoundTarget(keyTag,start,deadline,target.remaining())
                : new DoorPermit(mode,keyTag,start,deadline - start);
        ready = false;
        main.removeCallbacks(connectionTimeout);
        main.postDelayed(connectionTimeout,8000);
        if (!send(ARM,mode,0)) end("连接" + RELAY_NAME + "失败");
    }

    private boolean send(int what, int arg1, int arg2) {
        if (peer == null) return false;
        Message m = Message.obtain(null,what,arg1,arg2);
        m.replyTo = local;
        if (what == ARM) {
            m.getData().putString("tag",permit.tag);
            if (pairId != null) m.getData().putString("pairId",pairId);
        }
        try { peer.send(m); return true; }
        catch (RemoteException | RuntimeException failure) { return false; }
    }

    private boolean receive(Message m) {
        if (stopped || peer == null || !trusted(m.sendingUid)) return true;
        switch (m.what) {
            case READY -> {
                if (ready || request != 0) return true;
                String id = m.getData().getString("pairId","");
                if (!id.matches("[a-f0-9]{32}") || (pairId != null && !pairId.equals(id))) {
                    end("眼镜配对已变更，请重新演练"); return true;
                }
                if (mode == VOICE && !DoorJournal.prefs(this).edit()
                        .putString("optIn",keyTag).putString("pairId",id)
                        .putInt("armedBoot",DoorBoot.count(this))
                        .putLong("armedAt",System.currentTimeMillis()).commit()) {
                    end("无法保存待命设置"); return true;
                }
                pairId = id;
                ready = true;
                main.removeCallbacks(connectionTimeout);
                phase(mode == TEST ? "演练待命 · 不会开锁"
                        : "蓝牙开锁待命中 · 锁屏时也可开锁");
                if (bootRestore) {
                    bootRestore = false;
                    DoorJournal.note(this,"开机首次解锁后已恢复待命");
                }
            }
            case QUERY -> {
                try {
                    if (ready && request == 0) incoming(m);
                } finally {
                    m.getData().remove("lease");
                }
            }
            case ACK, NACK -> {
                if (request > 0 && m.arg1 == request && (answered || m.what == NACK))
                    complete(m.what == ACK);
            }
            case FAIL -> end(m.arg1 == 1
                    ? "请在「眼镜配对」重新配对「星河开门」"
                    : "连接失败，待命已停止");
        }
        return true;
    }

    private void incoming(Message m) {
        long now = SystemClock.elapsedRealtime();
        ready = false;
        // The phone authorizes the operating mode (real or rehearsal). The
        // authenticated trigger only labels how a particular request was made.
        if (!m.getData().containsKey("automatic")) {
            end("开锁请求来源异常"); return;
        }
        String trigger = m.getData().getBoolean("automatic") ? "自动 · " : "语音 · ";
        if (!permit.commit(m.arg1,m.arg2,m.getData().getString("tag"),
                m.getData().getLong("at",-1),now)) { end("已拦截过期或重复的请求"); return; }
        request = m.arg1;
        label = trigger + permit.tag.substring(0,4) + " ";
        DoorJournal.busy = true;
        try {
            wake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                    "Xinghe:DoorTransaction");
            wake.setReferenceCounted(false);
            wake.acquire(26_000);
            recorded = DoorJournal.begin(this,label,mode == TEST);
            if (!recorded || !DoorNotifications.alert(this,trigger + (mode == TEST
                    ? "收到演练请求，不连接门锁" : "已收到眼镜开锁请求，正在核验"),mode == TEST)) {
                answer(REFUSED); return;
            }
            Lease lease;
            try {
                lease = LeaseReader.read(m.getData().getString("lease"),mode == TEST,System.currentTimeMillis());
            } catch (IllegalArgumentException invalid) {
                answer(REFUSED);
                return;
            }
            if (mode == TEST) {
                rehearsal = lease; // Metadata only. Never contains lockData.
                answer(REHEARSED);
                return;
            }
            Target target = currentTarget();
            if (target == null || !target.allows(lease)) { answer(AUTH); return; }
            if (now < nextAllowed || DoorJournal.coolingDown(this)) { answer(BUSY); return; }
            phase("正在核验本次请求");
            operation = new DoorOperation(this,this::spend,this::answer);
            operation.start(lease);
        } catch (RuntimeException | LinkageError failure) { answer(wasSubmitted() ? UNKNOWN : NOT_SENT); }
    }

    private boolean spend(Lease lease) {
        if (stopped || answered || !recorded || mode != VOICE || !trusted(uid)
                || !peer.getBinder().isBinderAlive() || !DoorNotifications.enabled(this)
                || !DoorOperation.permitted(this)) return false;
        // The SDK may have taken time to prepare Bluetooth. Recheck identity,
        // expiry and the monotonic clock immediately before the one allowed submission.
        Target target = currentTarget();
        if (target == null || !target.allows(lease) || !lease.validAt(System.currentTimeMillis())) return false;
        if (!DoorJournal.submit(this,label)) return false;
        return permit.spend(request,keyTag,SystemClock.elapsedRealtime());
    }

    private boolean wasSubmitted() { return operation != null && operation.wasSubmitted(); }

    private void report(int value) {
        if (recorded) {
            recorded = false;
            if (!DoorJournal.finish(this,label,value)) value = wasSubmitted() ? UNKNOWN : REFUSED;
        }
        code = value;
        DoorNotifications.alert(this,describe(value),mode == TEST);
        phase(describe(value));
    }

    private void answer(int value) {
        if (stopped || answered || request == 0) return;
        answered = true;
        if (wasSubmitted()) nextAllowed = SystemClock.elapsedRealtime() + 30_000;
        report(value);
        if (!send(RESULT,request,code)) { end("传输中断，请看本机结果"); return; }
        main.postDelayed(responseTimeout,3000);
    }

    private void complete(boolean received) {
        if (code == AUTH || code == EXPIRED) {
            end("授权已变更或过期，请在雷鸟核对后重新演练");
            return;
        }
        if (!received || code == UNKNOWN || code == REFUSED) {
            end("待命已停止，请先现场核实门锁并查看操作记录");
            return;
        }
        if (mode == TEST && code == REHEARSED) {
            boolean saved = rehearsal != null && Target.rehearse(this,rehearsal,pairId);
            String result = saved ? "演练完成 · 未开锁，演练待命已停止" : "演练目标未保存，待命已停止，请重试";
            end(result);
            DoorNotifications.alert(this,result,true);
            return;
        }
        clearRequest();
        arm();
    }

    private void clearRequest() {
        main.removeCallbacks(responseTimeout);
        if (permit != null) permit.cancel();
        if (operation != null) operation.close();
        operation = null;
        rehearsal = null;
        if (wake != null && wake.isHeld()) wake.release();
        wake = null;
        DoorJournal.busy = answered = recorded = false;
        request = 0;
        DoorJournal.refresh();
    }

    private void phase(String text) {
        DoorJournal.phase = text;
        DoorJournal.refresh();
        if (!stopped) {
            try {
                getSystemService(NotificationManager.class).notify(DoorNotifications.STANDBY,
                        DoorNotifications.standby(this,instance,text));
            } catch (RuntimeException ignored) {}
        }
    }

    private void end(String why) {
        if (stopped) return;
        stopped = true;
        if (live == this) live = null;
        main.removeCallbacksAndMessages(null);
        if (request != 0 && !answered) report(wasSubmitted() ? UNKNOWN : NOT_SENT);
        clearRequest();
        send(CANCEL,0,0);
        peer = null;
        if (bound) {
            try { unbindService(this); } catch (IllegalArgumentException ignored) {}
            bound = false;
        }
        if (watchingShutdown) {
            unregisterReceiver(shutdown);
            watchingShutdown = false;
        }
        if (!shuttingDown) disarm(this);
        DoorJournal.mode = DoorJournal.NONE;
        DoorJournal.phase = why;
        DoorJournal.note(this,why);
        if (bootRestore && !why.startsWith("已停止") && !why.startsWith("已从通知"))
            DoorNotifications.alert(this,"未恢复待命 · " + why,false);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onBindingDied(ComponentName name) { end(RELAY_NAME + "已断开"); }
    @Override public void onServiceDisconnected(ComponentName name) { end(RELAY_NAME + "已断开"); }
    @Override public void onNullBinding(ComponentName name) { end(RELAY_NAME + "不可用"); }
    @Override public void onTimeout(int startId,int type) { end("系统已结束待命"); }
    @Override public void onDestroy() {
        if (live == this) end("待命服务已停止");
        super.onDestroy();
    }
}
