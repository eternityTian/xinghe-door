package com.ettiancoder.xingherelay;

import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.*;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.GeneralSecurityException;
import java.util.LinkedHashSet;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import javax.crypto.SecretKey;

/** One signed app binding. Each newly armed tag permits at most one authenticated commit. */
public final class DoorRelayService extends Service {
    private static final String OWNER = "com.ettiancoder.xinghe";
    private static final int ARM=1, READY=2, QUERY=3, RESULT=4, ACK=5, FAIL=6, CANCEL=7, NACK=8;
    private static final long DISPATCH_MS = 1_500, RESULT_MS = 27_000;
    private final Handler main = new Handler(Looper.getMainLooper(), this::receive);
    private final Messenger endpoint = new Messenger(main);
    private static DoorRelayService bound;
    private final LinkedHashSet<String> recent = new LinkedHashSet<>();
    private Messenger bindingOwner;
    private String bindingPair;
    private boolean retired;
    private volatile Session active;

    @Override public IBinder onBind(Intent ignored) {
        bound = this;
        retired = false;
        return endpoint.getBinder();
    }

    @Override public boolean onUnbind(Intent ignored) { shutdown(); return false; }
    @Override public void onDestroy() { shutdown(); super.onDestroy(); }

    private void shutdown() {
        if (bound == this) bound = null;
        release(active);
        retired = true;
        bindingOwner = null;
        bindingPair = null;
        recent.clear();
    }

    static void disconnect() {
        DoorRelayService service = bound;
        if (service == null) return;
        service.retired = true;
        service.release(service.active);
        if (service.bindingOwner != null) send(service.bindingOwner, FAIL, 1, 0, null);
    }

    private boolean trusted(int uid) {
        try {
            PackageManager pm = getPackageManager();
            return pm.getPackageUid(OWNER, 0) == uid
                    && pm.checkSignatures(getPackageName(), OWNER) == PackageManager.SIGNATURE_MATCH;
        } catch (PackageManager.NameNotFoundException | RuntimeException denied) { return false; }
    }

    private static boolean send(Messenger to, int what, int a, int b, Bundle data) {
        try {
            Message msg = Message.obtain(null, what, a, b);
            if (data != null) msg.setData(data);
            to.send(msg);
            return true;
        } catch (RemoteException | RuntimeException disconnected) { return false; }
    }

    private boolean receive(Message m) {
        if (bound != this || m.replyTo == null || !trusted(m.sendingUid)) return true;
        if (bindingOwner != null && !bindingOwner.equals(m.replyTo)) return true;
        if (m.what == ARM) {
            if (active != null) {
                send(m.replyTo, FAIL, 0, 0, null);
                return true;
            }
            if (retired || PairService.current != null) {
                send(m.replyTo, FAIL, 1, 0, null);
                return true;
            }
            try {
                Bundle data = m.getData();
                String tag = data.getString("tag");
                String expected = data.getString("pairId");
                String id = PairKey.id(this);
                if (id == null || (data.containsKey("pairId") && !id.equals(expected))
                        || (bindingPair != null && !bindingPair.equals(id))) {
                    send(m.replyTo, FAIL, 1, 0, null);
                    return true;
                }
                if (!Protocol.arm(m.arg1, tag) || !recent.add(tag)) {
                    send(m.replyTo, FAIL, 0, 0, null);
                    return true;
                }
                if (recent.size() > 256) recent.remove(recent.iterator().next());
                bindingOwner = m.replyTo;
                bindingPair = id;
                Session next = new Session(m.replyTo, m.sendingUid, m.arg1, tag, id);
                active = next;
                m.replyTo.getBinder().linkToDeath(next, 0);
                new Thread(next, "Door-transaction").start();
            } catch (RemoteException | RuntimeException invalid) {
                release(active);
                send(m.replyTo, FAIL, 0, 0, null);
            }
            return true;
        }
        Session s = active;
        if (s == null || !s.owner.equals(m.replyTo)) return true;
        if (m.what == CANCEL) release(s);
        else if (m.what == RESULT && s.live() && s.dispatched && m.arg1 == s.id
                && Protocol.valid(s.mode, m.arg2) && !s.answered
                && Protocol.fresh(s.at, SystemClock.elapsedRealtime(), RESULT_MS)) {
            s.answered = true;
            s.answer.offer(m.arg2);
        }
        return true;
    }

    /** Main thread only. Clear the old session before delivering its terminal status. */
    private void release(Session s) {
        if (s == null || active != s) return;
        active = null;
        s.stopped = true;
        try { s.owner.getBinder().unlinkToDeath(s, 0); } catch (RuntimeException ignored) { }
        PairService.close(s.listener);
        PairService.close(s.current);
        s.ready.countDown();
        s.decision.countDown();
        s.answer.offer(-1);
    }

    private final class Session implements Runnable, IBinder.DeathRecipient {
        final Messenger owner;
        final int uid, mode, id = Protocol.requestId();
        final String tag, pairId;
        final long generation = PairKey.generation();
        final CountDownLatch ready = new CountDownLatch(1);
        final CountDownLatch decision = new CountDownLatch(1);
        final ArrayBlockingQueue<Integer> answer = new ArrayBlockingQueue<>(1);
        volatile boolean stopped, dispatched;
        volatile ServerSocket listener;
        volatile Socket current;
        volatile long at;
        boolean answered; // Only the Binder handler touches this field.
        boolean dispatchClosed; // Synchronized on this session.
        boolean committed, delivered; // Socket thread only.
        int failure;

        Session(Messenger owner, int uid, int mode, String tag, String pairId) {
            this.owner = owner;
            this.uid = uid;
            this.mode = mode;
            this.tag = tag;
            this.pairId = pairId;
        }

        @Override public void binderDied() { main.post(() -> release(this)); }

        boolean live() {
            return !stopped && active == this && generation == PairKey.generation();
        }

        private void announce() {
            try {
                if (!live() || !trusted(uid) || !pairId.equals(PairKey.id(DoorRelayService.this))) {
                    release(this);
                    return;
                }
                Bundle data = new Bundle();
                data.putString("pairId", pairId);
                if (!send(owner, READY, 0, 0, data)) release(this);
            } finally { ready.countDown(); }
        }

        @Override public void run() {
            try (ServerSocket server = new ServerSocket()) {
                listener = server;
                SecretKey key = PairKey.load(DoorRelayService.this);
                if (key == null || !pairId.equals(PairKey.id(DoorRelayService.this))) {
                    failure = 1;
                    return;
                }
                if (!live()) return;
                server.setReuseAddress(true);
                server.bind(Protocol.local(Protocol.DOOR_PORT), 1);
                main.post(this::announce);
                if (!ready.await(5, TimeUnit.SECONDS)) return;
                while (live() && !committed) {
                    Socket peer = server.accept();
                    try (Socket socket = peer) {
                        current = socket;
                        if (live() && socket.getInetAddress().isLoopbackAddress()) serve(socket, key);
                    } catch (IllegalArgumentException | IOException invalid) {
                        // A spent commit always ends this tag, even if the peer disappeared.
                    } finally { current = null; }
                }
            } catch (IOException | GeneralSecurityException | RuntimeException ignored) {
                // The terminal message never includes private data or the raw frame.
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                main.post(() -> {
                    if (active != this) return;
                    release(this);
                    if (dispatched) send(owner, delivered ? ACK : NACK, id, 0, null);
                    else send(owner, FAIL, failure, 0, null);
                });
            }
        }

        private void serve(Socket socket, SecretKey key)
                throws IOException, GeneralSecurityException, InterruptedException {
            long helloEnd = SystemClock.elapsedRealtime() + 4_000;
            Protocol protocol = Protocol.request(Protocol.line(socket,
                    () -> helloEnd - SystemClock.elapsedRealtime()), Protocol.nonce(), mode, tag);
            if (!live()) return;
            long start = SystemClock.elapsedRealtime();
            long window = Protocol.window(mode);
            Protocol.write(socket, protocol.offer(key));
            String proof = Protocol.envelope(socket, () -> start + window - SystemClock.elapsedRealtime());
            long received = SystemClock.elapsedRealtime();
            if (!live()) return;
            String lease = protocol.open(key, proof);
            if (lease == null) {
                Protocol.write(socket, "DENIED\n");
                return;
            }

            // The socket is spent before sending anything to the Bluetooth app.
            committed = true;
            PairService.close(listener);
            at = received;
            if (!live()) return;
            if (!Protocol.fresh(start, SystemClock.elapsedRealtime(), window)) {
                Protocol.write(socket, protocol.result(key, Protocol.EXPIRED));
                return;
            }
            main.post(() -> dispatch(protocol.automatic, lease));
            decision.await(Math.max(0, at + DISPATCH_MS - SystemClock.elapsedRealtime()), TimeUnit.MILLISECONDS);
            synchronized (this) { dispatchClosed = true; }
            if (!live()) return;
            if (!dispatched) {
                Protocol.write(socket, protocol.result(key, Protocol.EXPIRED));
                return;
            }
            Integer code = answer.poll(Math.max(0, at + RESULT_MS - SystemClock.elapsedRealtime()),
                    TimeUnit.MILLISECONDS);
            if (!live()) return;
            if (!Protocol.fresh(at, SystemClock.elapsedRealtime(), RESULT_MS)) code = null;
            Protocol.write(socket, protocol.result(key, code == null ? Protocol.UNKNOWN : code));
            delivered = code != null;
        }

        private void dispatch(boolean automatic, String lease) {
            try {
                if (!live() || !trusted(uid) || !pairId.equals(PairKey.id(DoorRelayService.this))) return;
                Bundle data = new Bundle();
                data.putString("tag", tag);
                data.putLong("at", at);
                data.putBoolean("automatic", automatic);
                data.putString("lease", lease);
                synchronized (this) {
                    if (dispatchClosed || !live()
                            || !Protocol.fresh(at, SystemClock.elapsedRealtime(), DISPATCH_MS)) return;
                    dispatched = send(owner, QUERY, id, mode, data);
                }
            } finally { decision.countDown(); }
        }
    }
}
