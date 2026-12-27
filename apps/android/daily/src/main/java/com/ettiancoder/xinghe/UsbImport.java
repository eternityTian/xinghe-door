package com.ettiancoder.xinghe;

import android.app.KeyguardManager;
import android.content.Context;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.function.Consumer;

/** A single foreground-only exchange via an authorized USB debugging connection. */
final class UsbImport implements AutoCloseable {
    private static final int SHELL_UID = 2000;
    private final Context app;
    private final boolean cached;
    private final int hours;
    private final Consumer<String> result;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile LocalServerSocket server;
    private volatile LocalSocket socket;
    private volatile boolean closed;
    private long deadline;

    UsbImport(Context context, boolean cached, int hours, Consumer<String> result) {
        app = context.getApplicationContext();
        this.cached = cached;
        this.hours = hours;
        this.result = result;
    }

    String start() throws KeyVault.Failure {
        KeyguardManager guard = app.getSystemService(KeyguardManager.class);
        if (!guard.isDeviceSecure() || guard.isDeviceLocked()) {
            throw new KeyVault.Failure(-6, "请先设置锁屏密码并解锁手机");
        }
        if (closed || server != null || (hours != 24 && hours != 168)) {
            throw new KeyVault.Failure(-7, "请选择 24 小时或 7 天");
        }
        String pin = ImportProof.digits();
        try {
            server = new LocalServerSocket("xinghe.daily.import.v1");
            deadline = SystemClock.elapsedRealtime() + 90_000;
            ui.postDelayed(() -> finish("等待超时，请重新导入"), 90_000);
            new Thread(() -> receive(pin), "Daily-import").start();
            return pin;
        } catch (Exception unavailable) {
            close();
            throw new KeyVault.Failure(-7, "无法开启本机接收，请关闭其他接收窗口后重试");
        }
    }

    private void requireLive() throws IOException {
        if (closed || SystemClock.elapsedRealtime() >= deadline
                || app.getSystemService(KeyguardManager.class).isDeviceLocked()) throw new IOException();
    }

    private void receive(String pin) {
        String status;
        try (LocalSocket peer = server.accept()) {
            socket = peer;
            requireLive();
            if (peer.getPeerCredentials().getUid() != SHELL_UID) throw new SecurityException();
            peer.setSoTimeout(15_000);
            InputStream in = new BufferedInputStream(peer.getInputStream());
            String hello = read(in, 38);
            if (!hello.matches("HELLO [a-f0-9]{32}")) throw new IOException();
            String nonce = ImportProof.challenge();
            try (ImportProof proof = new ImportProof(pin, hello.substring(6), nonce, cached, hours)) {
                write(peer, "CHALLENGE " + nonce + " " + proof.proof("server"));
                String[] request = read(in, 95_000).split(" ", -1);
                if (request.length != 3 || !request[0].equals("SEND")) throw new IOException();
                byte[] plain = proof.open(request[1], request[2]);
                try {
                    JSONObject payload = new JSONObject(new String(plain, StandardCharsets.UTF_8));
                    requireLive();
                    KeyVault.install(app, payload, cached, hours);
                } finally {
                    Arrays.fill(plain, (byte) 0);
                }
                write(peer, "OK " + proof.proof("ok:" + request[1]));
                status = cached ? "已导入限期钥匙，离线期间无法实时获知撤权" : "已导入蓝牙地址，未保存钥匙";
            }
        } catch (KeyVault.Failure denied) {
            status = denied.getMessage();
        } catch (Exception denied) {
            status = "未完成传输确认，请核对本机授权、口令、模式及期限";
        }
        String message = status;
        ui.post(() -> finish(message));
    }

    private static String read(InputStream stream, int limit) throws IOException {
        StringBuilder line = new StringBuilder();
        while (true) {
            int b = stream.read();
            if (b == '\n') return line.toString();
            if (b < 32 || b > 126 || line.length() >= limit) throw new IOException();
            line.append((char) b);
        }
    }

    private static void write(LocalSocket peer, String line) throws IOException {
        peer.getOutputStream().write((line + "\n").getBytes(StandardCharsets.US_ASCII));
    }

    private void finish(String message) {
        if (closed) return;
        close();
        result.accept(message);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        ui.removeCallbacksAndMessages(null);
        if (server != null) {
            try { Os.shutdown(server.getFileDescriptor(), OsConstants.SHUT_RDWR); }
            catch (Exception ignored) {}
            try { server.close(); } catch (IOException ignored) {}
        }
        if (socket != null) {
            try { socket.shutdownInput(); } catch (Exception ignored) {}
            try { socket.close(); } catch (IOException ignored) {}
        }
    }
}
