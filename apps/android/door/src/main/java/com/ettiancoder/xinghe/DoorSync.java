package com.ettiancoder.xinghe;

import android.content.*;
import android.content.pm.PackageManager;
import android.os.*;
import org.json.JSONObject;
import java.security.SecureRandom;
import java.util.UUID;
import java.util.function.Consumer;

/** Main-looper, single-flight IPC. No cloud secrets are persisted in the BLE app. */
final class DoorSync implements ServiceConnection {
    static final String CLOUD = DoorEdition.UNIFIED ? "com.ettiancoder.xinghe" : "com.ettiancoder.xinghecloud";
    private static final String SERVICE = "com.ettiancoder.xinghecloud.CloudService";
    private static final int LINK=1, SYNC=2, CLEAR=3;
    private static final String PROFILE="renew.profile", TAG="renew.tag", DELETE="renew.wipe", REASON="renew.reason",
            LAST="renew.last", STATUS="renew.message";
    private static final String CLEARED="自动续期已关闭，手机同步凭据已清除";
    private static DoorSync active;
    private static long nextBootSync;
    static boolean replacing;

    private final Context c;
    private final Handler main = new Handler(Looper.getMainLooper(),this::receive);
    private final Messenger client = new Messenger(main);
    private final int id = new SecureRandom().nextInt(Integer.MAX_VALUE - 1) + 1;
    private final int operation;
    private final String profile;
    private final KeyVault.Info target;
    private final Bundle args;
    private final Consumer<Boolean> done;
    private boolean bound;
    private int uid;

    private static SharedPreferences prefs(Context c) { return DoorJournal.prefs(c); }
    static boolean busy() { return active != null; }
    static boolean configured(Context c) { return prefs(c).contains(PROFILE); }
    static boolean deleting(Context c) { return prefs(c).getBoolean(DELETE,false); }
    static String status(Context c) {
        if (busy()) return active.operation == CLEAR ? "正在移除同步授权" : "正在核对云端电子钥匙";
        return prefs(c).getString(STATUS,"自动续期未设置");
    }
    static long last(Context c) { return prefs(c).getLong(LAST,0); }

    private DoorSync(Context c,int op,String profile,KeyVault.Info target,Bundle args,Consumer<Boolean> done) {
        this.c = c.getApplicationContext();
        this.operation = op;
        this.profile = profile;
        this.target = target;
        this.args = args;
        this.done = done;
    }

    static void link(Context c,KeyVault.Info target,Bundle login) {
        if (busy() || configured(c) || target == null || !target.cached || DoorJournal.busy) {
            login.clear(); return;
        }
        String profile = UUID.randomUUID().toString().replace("-","");
        // If interrupted during first login, remove any newly installed tokens instead of silently opting in.
        if (!prefs(c).edit().putString(PROFILE,profile).putString(TAG,target.tag).remove(REASON)
                .putBoolean(DELETE,true).putString(STATUS,"登录中断，请清除同步授权").commit()) {
            login.clear(); return;
        }
        new DoorSync(c,LINK,profile,target,login,null).begin();
    }

    static void disable(Context c) {
        disable(c,CLEARED);
    }

    private static void disable(Context c,String reason) {
        if (!configured(c)) return;
        prefs(c).edit().putBoolean(DELETE,true).remove(LAST)
                .putString(REASON,reason).putString(STATUS,"已停用 · 等待清除同步凭据").commit();
        if (active != null) active.abort();
        DoorSyncJob.reconcile(c);
        pull(c,null);
    }

    static void manual(Context c) { pull(c,null); }

    static void recover(Context c) {
        long now = SystemClock.elapsedRealtime();
        if (!busy() && configured(c) && !deleting(c) && now >= nextBootSync
                && KeyVault.renewalTarget(c) != null) {
            nextBootSync = now + 60_000;
            pull(c,null);
        }
    }

    static void periodic(Context c,Consumer<Boolean> done) {
        long age = System.currentTimeMillis() - last(c);
        if (!deleting(c) && age >= 0 && age < 60 * 60_000L && KeyVault.info(c) != null) {
            done.accept(false); return;
        }
        pull(c,done);
    }

    static void cancelScheduled() {
        if (active != null && active.done != null) active.abort();
    }

    private static void pull(Context c,Consumer<Boolean> done) {
        String profile = prefs(c).getString(PROFILE,null);
        if (profile == null || busy() || (DoorJournal.busy && !deleting(c))) {
            if (done != null) done.accept(profile != null);
            return;
        }
        boolean wipe = deleting(c);
        KeyVault.Info grant = wipe ? null : KeyVault.renewalTarget(c);
        if (!wipe && grant == null) {
            if (!KeyVault.hasRecord(c)) {
                disable(c,"原授权已失效或已清除，自动续期已停止");
                if (done != null) done.accept(false);
                return;
            }
            prefs(c).edit().putString(STATUS,"暂不能续期，请解锁、联网校时并核对授权").apply();
            DoorJournal.refresh();
            if (done != null) done.accept(true);
            return;
        }
        if (!wipe && !DoorRecovery.sameGrant(prefs(c).getString(TAG,null),grant.tag,grant.cached)) {
            disable(c);
            if (done != null) done.accept(false);
            return;
        }
        new DoorSync(c,wipe ? CLEAR : SYNC,profile,grant,new Bundle(),done).begin();
    }

    private boolean trusted() {
        try {
            PackageManager pm = c.getPackageManager();
            return uid == pm.getPackageUid(CLOUD,0) &&
                    pm.checkSignatures(c.getPackageName(),CLOUD) == PackageManager.SIGNATURE_MATCH;
        } catch (PackageManager.NameNotFoundException | RuntimeException e) { return false; }
    }

    private void begin() {
        active = this;
        DoorJournal.refresh();
        try {
            uid = c.getPackageManager().getPackageUid(CLOUD,0);
            Intent intent = new Intent().setClassName(CLOUD,SERVICE);
            if (trusted()) bound = c.bindService(intent,this,Context.BIND_AUTO_CREATE);
            if (!bound) { fail(DoorEdition.UNIFIED ? "无法连接续期服务，请检查后台权限" : "请检查「星河续期」安装和后台权限"); return; }
            main.postDelayed(() -> fail("连接超时，未延长本机期限"),90_000);
        } catch (PackageManager.NameNotFoundException | RuntimeException denied) {
            fail(DoorEdition.UNIFIED ? "续期服务暂不可用，请稍后重试" : "无法连接「星河续期」，请检查安装");
        }
    }

    @Override public void onServiceConnected(ComponentName name,IBinder binder) {
        if (active != this) return;
        if (!CLOUD.equals(name.getPackageName()) || !trusted()) { fail("同步组件签名不符"); return; }
        args.putString("profile",profile);
        if (operation != CLEAR) {
            args.putInt("lockId",target.lockId);
            args.putInt("keyId",target.keyId);
            args.putString("mac",target.mac);
            args.putLong("end",target.keyEnd);
            args.putInt("hours",target.hours);
        }
        try {
            Message request = Message.obtain(null,operation,id,0);
            request.replyTo = client;
            request.setData(new Bundle(args));
            new Messenger(binder).send(request);
        } catch (RemoteException | RuntimeException lost) { fail("同步请求失败"); }
        finally { args.clear(); }
    }

    private boolean receive(Message m) {
        if (active != this || m.arg1 != id || m.what != operation || m.sendingUid != uid || !trusted())
            return true;
        if (!profile.equals(prefs(c).getString(PROFILE,null))) { abort(); return true; }
        if (operation == CLEAR) {
            if (m.arg2 == 1) {
                String reason = prefs(c).getString(REASON,CLEARED);
                prefs(c).edit().remove(PROFILE).remove(TAG).remove(LAST).remove(DELETE)
                        .remove(REASON).commit();
                finish(reason,false);
            } else fail("已停用，请重试清除同步凭据");
            return true;
        }
        if (m.arg2 == -3 && operation == SYNC) {
            // This response belongs to the previously enrolled account and exact pinned tuple.
            KeyVault.Info current = KeyVault.renewalTarget(c);
            if (current != null && !target.tag.equals(current.tag)) {
                finish("本机已更换钥匙，忽略原授权回执",false);
                disable(c);
                return true;
            }
            DoorService.stop(c);
            KeyVault.clear(c);
            String msg = "云端授权失效或不再匹配，已停止待命并清除钥匙";
            DoorNotifications.alert(c,msg,false);
            finish(msg,false);
            disable(c,msg);
        } else if (m.arg2 != 1) {
            String msg = switch (m.arg2) {
                case -2 -> "同步登录失效，请移除同步授权后重新登录";
                case -3 -> "未匹配原钥匙或授权范围，请核对账号与期限";
                case -4 -> "登录未通过，请核对国区应用和通通锁账号";
                case -10000 -> "10000 · 国区找不到该 clientId，请从已审核应用复制";
                case -10001 -> "10001 · clientId 或 clientSecret 不匹配，请从同一个应用复制";
                case -10007 -> "10007 · 请检查收钥匙的通通锁 App 登录账号和密码，勿用开发者账号或门锁密码";
                case -30008 -> "30008 · 账号与国区站点不符，请确认使用中国站应用";
                case -10003, -10004, -10011 -> (-m.arg2) + " · 请检查应用令牌授权";
                case -30006, -30007 -> (-m.arg2) + " · 接口额度受限，请稍后再试";
                case -80000 -> "80000 · 请打开手机自动校时后重试";
                default -> "联网核验失败，未延长本机期限";
            };
            if (m.arg2 == -2) DoorNotifications.alert(c,msg,false);
            fail(msg);
        } else if (DoorJournal.busy) {
            fail("正在处理眼镜请求，稍后再同步");
        } else {
            try {
                JSONObject payload = new JSONObject(m.getData().getString("payload",""));
                replacing = true;
                KeyVault.renew(c,payload,target.tag,target.lockId,target.keyId,target.mac,
                        target.keyEnd,target.hours);
                DoorService.renewed();
                long now = System.currentTimeMillis();
                boolean saved = prefs(c).edit().putBoolean(DELETE,false).putLong(LAST,now).commit();
                if (!saved || !DoorSyncJob.reconcile(c))
                    finish("钥匙已更新，定时任务未安排，请重新打开星河助手",true);
                else finish("自动续期已开启 · 原钥匙核验通过",false);
            } catch (KeyVault.Failure error) {
                fail(error.code == -6 ? "请用手机锁屏密码解锁并联网校时后再同步" : "钥匙校验失败，未续期");
            } catch (Exception invalid) { fail("返回数据异常，未续期"); }
            finally { replacing = false; }
        }
        return true;
    }

    private void fail(String message) {
        if (active != this) return;
        if (operation == LINK) {
            // No credentials retained by the caller. Clean up even if only the reply was lost.
            finish(message,false);
            disable(c,message);
        } else finish(message,true);
    }

    private void detach() {
        main.removeCallbacksAndMessages(null);
        args.clear();
        if (bound) {
            try { c.unbindService(this); } catch (RuntimeException ignored) {}
            bound = false;
        }
        active = null;
    }

    private void abort() {
        detach();
        if (done != null) done.accept(true);
    }

    private void finish(String message, boolean retry) {
        detach();
        prefs(c).edit().putString(STATUS,message).apply();
        DoorJournal.note(c,message);
        if (done != null) done.accept(retry);
        if (operation == CLEAR || retry) DoorSyncJob.reconcile(c);
    }

    @Override public void onBindingDied(ComponentName n) { fail("同步服务已停止"); }
    @Override public void onNullBinding(ComponentName n) { fail("同步服务不可用"); }
    @Override public void onServiceDisconnected(ComponentName n) { fail("同步服务连接中断"); }
}
