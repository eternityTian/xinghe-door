package com.ettiancoder.linktest;

import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.os.SystemClock;

import java.io.Closeable;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.security.GeneralSecurityException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Bound only while the paired, same-signer Bluetooth app is explicitly armed.
 * The only Binder payloads are lifetime, request number and a numeric result.
 */
public final class BatteryRelayService extends Service {
    private static final String OWNER = "com.ettiancoder.locktest";
    private static final int ARM=1, READY=2, QUERY=3, REPLY=4, ACK=5, FAIL=6, CANCEL=7;
    private final Handler main = new Handler(Looper.getMainLooper(), this::handle);
    private final Messenger endpoint = new Messenger(main);
    private Session active;

    @Override public IBinder onBind(Intent ignored) { return endpoint.getBinder(); }
    @Override public boolean onUnbind(Intent ignored) { release(); return false; }
    @Override public void onDestroy() { release(); super.onDestroy(); }

    private boolean trusted(int uid) {
        try {
            PackageManager packages = getPackageManager();
            return packages.getPackageUid(OWNER, 0) == uid
                    && packages.checkSignatures(getPackageName(), OWNER) == PackageManager.SIGNATURE_MATCH;
        } catch (PackageManager.NameNotFoundException e) { return false; }
    }

    private static boolean send(Messenger to, int what, int arg) {
        try {
            to.send(Message.obtain(null, what, arg, 0));
            return true;
        } catch (RemoteException e) { return false; }
    }

    private boolean handle(Message msg) {
        if (msg.replyTo == null || !trusted(msg.sendingUid)) return true;
        if (msg.what == ARM) {
            if (active != null || msg.arg1 <= 0 || msg.arg1 > 300) {
                send(msg.replyTo, FAIL, 0);
            } else if (Pairing.secret(this) == null) {
                send(msg.replyTo, FAIL, 1);
            } else {
                active = new Session(msg.replyTo, msg.arg1);
                new Thread(active, "Star-battery").start();
            }
        } else if (active != null && active.owner.equals(msg.replyTo)) {
            if (msg.what == CANCEL) release();
            else if (msg.what == REPLY && active.requested && msg.arg1 == active.number
                    && msg.arg2 >= -5 && msg.arg2 <= 100 && !active.answered) {
                active.answered = true;
                active.result.offer(msg.arg2);
            }
        }
        return true;
    }

    private void release() {
        Session old = active;
        active = null;
        if (old != null) old.stop();
    }

    private final class Session implements Runnable {
        final Messenger owner;
        final long end;
        final int number = new java.security.SecureRandom().nextInt(Integer.MAX_VALUE - 1) + 1;
        final ArrayBlockingQueue<Integer> result = new ArrayBlockingQueue<>(1);
        volatile boolean stopped;
        volatile ServerSocket server;
        volatile Socket current;
        boolean requested;
        boolean answered;

        Session(Messenger owner, int seconds) {
            this.owner = owner;
            end = SystemClock.elapsedRealtime() + 1000L * seconds;
        }

        void stop() {
            stopped = true;
            close(server);
            close(current);
            result.offer(-3);
        }

        boolean live() { return !stopped && SystemClock.elapsedRealtime() < end; }

        @Override public void run() {
            try (ServerSocket listener = new ServerSocket()) {
                server = listener;
                if (!live()) return;
                listener.setReuseAddress(true);
                listener.bind(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127,0,0,1}), 38762), 2);
                listener.setSoTimeout(1000);
                main.post(() -> {
                    if (active == this && !send(owner, READY, 0)) release();
                });
                while (live()) {
                    Socket peer;
                    try { peer = listener.accept(); }
                    catch (SocketTimeoutException tick) { continue; }
                    try (Socket socket = peer) {
                        current = socket;
                        if (!live() || !socket.getInetAddress().isLoopbackAddress()) continue;
                        ReadProtocol protocol;
                        String secret = Pairing.secret(BatteryRelayService.this);
                        if (secret == null) return;
                        try {
                            long until = Math.min(end, SystemClock.elapsedRealtime() + 4000);
                            String hello = ReadProtocol.line(socket, () -> until - SystemClock.elapsedRealtime());
                            protocol = new ReadProtocol(secret, hello, ReadProtocol.nonce());
                            socket.getOutputStream().write(ReadProtocol.ascii(protocol.challenge()));
                            String read = ReadProtocol.line(socket, () -> until - SystemClock.elapsedRealtime());
                            if (!protocol.accept(read) || SystemClock.elapsedRealtime() >= until) {
                                socket.getOutputStream().write(ReadProtocol.ascii("DENIED\n"));
                                continue;
                            }
                        } catch (IllegalArgumentException | IOException invalid) {
                            // A malformed or unpaired client cannot spend the Bluetooth app's lease.
                            continue;
                        }
                        close(listener);
                        if (!live()) return;
                        main.post(() -> {
                            if (active != this || !live()) return;
                            if (!secret.equals(Pairing.secret(BatteryRelayService.this))) {
                                send(owner, FAIL, 1);
                                release();
                                return;
                            }
                            requested = true;
                            if (!send(owner, QUERY, number)) release();
                        });
                        Integer code = result.poll(Math.min(27_000L, Math.max(1L, end - SystemClock.elapsedRealtime() + 1500)), TimeUnit.MILLISECONDS);
                        if (stopped || code == null || !secret.equals(Pairing.secret(BatteryRelayService.this))) return;
                        socket.getOutputStream().write(ReadProtocol.ascii(protocol.reply(code)));
                        main.post(() -> {
                            if (active != this) return;
                            send(owner, ACK, number);
                            release();
                        });
                        return;
                    } finally {
                        current = null;
                    }
                }
            } catch (IOException | GeneralSecurityException | RuntimeException ignored) {
                // No raw protocol or other sensitive material is logged.
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } finally {
                main.post(() -> {
                    if (active == this) {
                        send(owner, FAIL, 0);
                        release();
                    }
                });
            }
        }
    }

    private static void close(Closeable socket) {
        if (socket != null) try { socket.close(); } catch (IOException ignored) { }
    }
}
