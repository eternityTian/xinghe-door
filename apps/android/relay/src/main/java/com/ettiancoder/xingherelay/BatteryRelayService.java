package com.ettiancoder.xingherelay;

import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.*;
import java.io.IOException;
import java.net.*;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.crypto.SecretKey;

/** Only the Bluetooth app may keep this bound, and only it can supply readings. */
public final class BatteryRelayService extends Service {
    private static final String OWNER = "com.ettiancoder.xinghe";
    private static final int ARM=1, READY=2, QUERY=3, RESULT=4, ACK=5, FAIL=6, CANCEL=7, NACK=8;
    private final Handler main = new Handler(Looper.getMainLooper(), this::receive);
    private final Messenger endpoint = new Messenger(main);
    private static BatteryRelayService bound;
    private Session active;

    @Override public IBinder onBind(Intent ignored) { bound = this; return endpoint.getBinder(); }
    @Override public boolean onUnbind(Intent ignored) { shutdown(); return false; }
    @Override public void onDestroy() { shutdown(); super.onDestroy(); }

    private void shutdown() {
        if (bound == this) bound = null;
        release();
    }

    // Called on the main thread before removing the pairing key.
    static void disconnect() {
        if (bound != null && bound.active != null) {
            send(bound.active.owner, FAIL, 1);
            bound.release();
        }
    }

    private boolean trusted(int uid) {
        try {
            PackageManager pm = getPackageManager();
            return pm.getPackageUid(OWNER, 0) == uid &&
                    pm.checkSignatures(getPackageName(), OWNER) == PackageManager.SIGNATURE_MATCH;
        } catch (PackageManager.NameNotFoundException | SecurityException e) { return false; }
    }

    private static boolean send(Messenger to, int what, int arg) {
        try {
            to.send(Message.obtain(null, what, arg, 0));
            return true;
        } catch (RemoteException e) { return false; }
    }

    private boolean receive(Message m) {
        if (m.replyTo == null || !trusted(m.sendingUid)) return true;
        if (m.what == ARM) {
            if (active != null || m.arg1 != 0) send(m.replyTo, FAIL, 0);
            else {
                active = new Session(m.replyTo);
                new Thread(active, "Daily-battery").start();
            }
        } else if (active != null && active.owner.equals(m.replyTo)) {
            if (m.what == CANCEL) release();
            else if (m.what == RESULT && active.pending != null && m.arg1 == active.pending.id &&
                    Protocol.valid(m.arg2)) active.pending.answer.offer(m.arg2);
        }
        return true;
    }

    private void release() {
        Session old = active;
        active = null;
        if (old == null) return;
        old.stopped = true;
        PairService.close(old.listener);
        PairService.close(old.current);
        if (old.pending != null) old.pending.answer.offer(-1);
    }

    private static final class Request {
        final int id = new SecureRandom().nextInt(Integer.MAX_VALUE - 1) + 1;
        final ArrayBlockingQueue<Integer> answer = new ArrayBlockingQueue<>(1);
    }

    private final class Session implements Runnable {
        final Messenger owner;
        final long generation = PairKey.generation();
        volatile boolean stopped;
        volatile ServerSocket listener;
        volatile Socket current;
        Request pending; // main thread only
        long nextAllowed;

        Session(Messenger owner) { this.owner = owner; }

        boolean live() { return !stopped && generation == PairKey.generation(); }

        @Override public void run() {
            int failure = 0;
            try (ServerSocket server = new ServerSocket()) {
                listener = server;
                SecretKey key = PairKey.load();
                if (key == null) { failure = 1; return; }
                if (!live()) return;
                server.setReuseAddress(true);
                server.bind(Protocol.local(38772), 2);
                main.post(() -> { if (active == this && !send(owner, READY, 0)) release(); });
                while (live()) {
                    Socket peer = server.accept(); // no idle timer, no CPU wakelock
                    try (Socket socket = peer) {
                        current = socket;
                        if (live() && socket.getInetAddress().isLoopbackAddress()) serve(socket, key);
                    } catch (IllegalArgumentException | IOException invalid) {
                        // Disconnect or malformed frame only ends this connection.
                    } finally { current = null; }
                }
            } catch (IOException | GeneralSecurityException | RuntimeException e) {
                // Never include request material or hardware identifiers in logs.
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                final int reason = failure;
                main.post(() -> { if (active == this) { send(owner, FAIL, reason); release(); } });
            }
        }

        private void serve(Socket socket, SecretKey key)
                throws IOException, GeneralSecurityException, InterruptedException {
            long until = SystemClock.elapsedRealtime() + 4000;
            Protocol p = new Protocol(false, Protocol.line(socket,
                    () -> until - SystemClock.elapsedRealtime()), Protocol.nonce());
            Protocol.write(socket, p.challenge());
            String read = Protocol.line(socket, () -> until - SystemClock.elapsedRealtime());
            if (!live() || !p.verify(key, read) || SystemClock.elapsedRealtime() >= until) {
                Protocol.write(socket, "DENIED\n");
                return;
            }
            if (SystemClock.elapsedRealtime() < nextAllowed) {
                Protocol.write(socket, p.result(key, -5));
                return;
            }
            nextAllowed = SystemClock.elapsedRealtime() + 5000;
            Request r = new Request();
            main.post(() -> {
                if (active != this || !live() || SystemClock.elapsedRealtime() >= until) {
                    r.answer.offer(-4);
                    return;
                }
                pending = r;
                if (!send(owner, QUERY, r.id)) release();
            });
            Integer code = r.answer.poll(27, TimeUnit.SECONDS);
            boolean delivered = false;
            try {
                if (!live()) return;
                Protocol.write(socket, p.result(key, code == null ? -4 : code));
                delivered = code != null;
            } finally {
                final boolean ok = delivered;
                main.post(() -> {
                    if (active != this || pending != r) return;
                    pending = null;
                    // A departed glasses client must not take the next query offline.
                    if (!send(owner, ok ? ACK : NACK, r.id)) release();
                });
            }
        }
    }
}
