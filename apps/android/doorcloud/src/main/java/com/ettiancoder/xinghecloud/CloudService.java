package com.ettiancoder.xinghecloud;

import static com.ettiancoder.xinghecloud.Rules.*;
import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.*;
import org.json.JSONObject;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** A single serial worker owns the vault, including across unbind/rebind races. */
public final class CloudService extends Service {
    private static final String OWNER = "com.ettiancoder.xinghe";
    private static final int SETUP=1, SYNC=2, CLEAR=3;
    private static final long TIMEOUT=70_000;
    private static final ThreadPoolExecutor WORK = new ThreadPoolExecutor(1,1,30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(4), r -> new Thread(r,"Xinghe-renew"));
    private final Handler main = new Handler(Looper.getMainLooper(),this::receive);
    private final Messenger endpoint = new Messenger(main);
    private final Set<Job> pending = new HashSet<>();
    private boolean bound;

    @Override public IBinder onBind(Intent ignored) { bound=true; return endpoint.getBinder(); }
    @Override public boolean onUnbind(Intent ignored) { shutdown(); return false; }
    @Override public void onDestroy() { shutdown(); super.onDestroy(); }

    private void shutdown() {
        bound=false;
        for (Job task : new ArrayList<>(pending)) task.finish(TRANSIENT,null,false);
    }

    private boolean trusted(int uid) {
        try {
            PackageManager pm = getPackageManager();
            return pm.getPackageUid(OWNER,0) == uid
                    && pm.checkSignatures(getPackageName(),OWNER) == PackageManager.SIGNATURE_MATCH;
        } catch (PackageManager.NameNotFoundException | RuntimeException bad) { return false; }
    }

    private boolean receive(Message m) {
        if (!bound || m.replyTo == null || m.arg1 <= 0 || m.what < SETUP || m.what > CLEAR
                || !trusted(m.sendingUid)) return true;
        Job task = new Job(m);
        pending.add(task);
        try {
            task.client.getBinder().linkToDeath(task,0);
            require(validProfile(task.profile),LOGIN);
            for (Job prior : new ArrayList<>(pending)) {
                if (task == prior) continue;
                if (task.action == CLEAR && task.profile.equals(prior.profile) && prior.action != CLEAR) {
                    prior.finish(TRANSIENT,null,true);
                } else if (task.action != CLEAR) {
                    task.finish(TRANSIENT,null,true);
                    return true;
                }
            }
            main.postDelayed(task.expire,TIMEOUT);
            WORK.execute(task);
        } catch (RemoteException | RuntimeException | Failure invalid) {
            task.finish(TRANSIENT,null,true);
        }
        return true;
    }

    private final class Job implements Runnable, IBinder.DeathRecipient {
        private final int action, id, uid;
        private final String profile;
        private final Messenger client;
        private final Bundle input;
        private final long deadline = SystemClock.elapsedRealtime()+TIMEOUT;
        private final CloudNetwork transport = new CloudNetwork(deadline);
        private final Runnable expire = () -> finish(TRANSIENT,null,true);
        private volatile boolean cancelled;

        Job(Message m) {
            client=m.replyTo;
            uid=m.sendingUid;
            action=m.what;
            id=m.arg1;
            input=m.getData();
            m.setData(null);
            profile=input.getString("profile");
        }

        @Override public void binderDied() { main.post(() -> finish(TRANSIENT,null,false)); }

        private void ensureActive() throws Failure {
            require(!cancelled && SystemClock.elapsedRealtime() < deadline
                    && client.getBinder().isBinderAlive() && trusted(uid), TRANSIENT);
        }

        @Override public void run() {
            try {
                ensureActive();
                CloudVault vault = new CloudVault(CloudService.this);
                if (action == CLEAR) {
                    vault.clear(profile);
                    main.post(() -> finish(OK,null,true));
                    return;
                }
                Target target = new Target(profile,input.getInt("lockId"),input.getInt("keyId"),
                        input.getString("mac"),input.getLong("end"),input.getInt("hours"));
                Renewal renewal = new Renewal(transport,System::currentTimeMillis,target);
                Renewal.Output output;
                if (action == SETUP) {
                    String first=input.getString("clientId"), secret=input.getString("clientSecret");
                    String user=input.getString("username"), password=input.getString("password");
                    input.clear();
                    output=renewal.bind(first,secret,user,password);
                } else {
                    // Serial execution orders any cancellation/clear after this token checkpoint.
                    output=renewal.resume(vault.load(),vault::save);
                }
                ensureActive();
                String payload = new JSONObject(output.payload).toString();
                require(payload != null && System.currentTimeMillis() < number(output.payload.get("end")), REVOKED);
                vault.save(output.save);
                ensureActive();
                main.post(() -> finish(OK,payload,true));
            } catch (Failure failure) {
                int status = failure.code;
                main.post(() -> finish(status,null,true));
            } catch (RuntimeException bad) {
                main.post(() -> finish(TRANSIENT,null,true));
            } finally { input.clear(); }
        }

        void finish(int status,String payload,boolean respond) {
            if (!pending.remove(this)) return;
            cancelled=true;
            transport.cancel();
            if (WORK.remove(this)) input.clear();
            main.removeCallbacks(expire);
            try { client.getBinder().unlinkToDeath(this,0); } catch (RuntimeException ignored) { }
            if (!respond || !bound || !trusted(uid)) return;
            if (SystemClock.elapsedRealtime() >= deadline) { status=TRANSIENT; payload=null; }
            Message result = Message.obtain(null,action,id,status);
            if (status == OK && action != CLEAR && payload != null)
                result.getData().putString("payload",payload);
            try { client.send(result); } catch (RemoteException | RuntimeException ignored) { }
        }
    }
}
