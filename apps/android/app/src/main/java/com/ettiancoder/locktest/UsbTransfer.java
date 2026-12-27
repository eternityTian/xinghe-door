package com.ettiancoder.locktest;

import android.content.Context;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;

/** One foreground-only ADB handoff. No TCP listener, key file, intent payload or raw error text. */
final class UsbTransfer {
    private static final String NAME = "xinghe.locktest.v1";
    private static final String FILE = "transfer.id";
    private static final Object OWNER = new Object();
    private static final int SHELL_UID = 2000;
    private final Context app;
    private final long deadline = SystemClock.elapsedRealtime() + 90_000L;
    private volatile boolean cancelled;
    private volatile boolean ready;

    UsbTransfer(Context context) { app = context.getApplicationContext(); }

    static void removeHandshake(Context app) {
        if (new File(app.getFilesDir(), FILE).isFile()) app.deleteFile(FILE);
    }

    synchronized void cancel() { cancelled = true; }
    boolean isReady() { return ready; }

    private void requireActive() throws IOException {
        if (cancelled || SystemClock.elapsedRealtime() >= deadline) throw new IOException();
    }

    // The Mac checks this value via run-as before transmitting anything sensitive.
    private byte[] publishChallenge() throws IOException {
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        StringBuilder hex = new StringBuilder(65);
        for (byte b : random) hex.append(Character.forDigit((b >>> 4) & 15, 16))
                .append(Character.forDigit(b & 15, 16));
        byte[] challenge = hex.append('\n').toString().getBytes(StandardCharsets.US_ASCII);
        try (FileOutputStream out = app.openFileOutput(FILE, Context.MODE_PRIVATE)) {
            out.write(challenge);
        }
        return challenge;
    }

    void receive() {
        synchronized (OWNER) {
            try {
                requireActive();
                try (LocalServerSocket server = new LocalServerSocket(NAME)) {
                    byte[] challenge = publishChallenge();
                    ready = true;
                    StructPollfd fd = new StructPollfd();
                    fd.fd = server.getFileDescriptor();
                    fd.events = (short) OsConstants.POLLIN;
                    StructPollfd[] watch = {fd};
                    while (Os.poll(watch, 250) == 0) requireActive();
                    requireActive();
                    try (LocalSocket client = server.accept()) {
                        ready = false;
                        if (client.getPeerCredentials().getUid() != SHELL_UID) throw new IOException();
                        client.setSoTimeout(4000);
                        removeHandshake(app);
                        client.getOutputStream().write(challenge);
                        Arrays.fill(challenge, (byte) 0);
                        TestLease incoming = parse(readLine(client.getInputStream()));
                        synchronized (this) {
                            requireActive();
                            ProbeState.load(incoming);
                        }
                        client.getOutputStream().write("OK\n".getBytes(StandardCharsets.US_ASCII));
                    }
                }
            } catch (Exception ignored) {
                if (!cancelled) {
                    if (ProbeState.remainingMs() > 0) {
                        ProbeState.clear();
                        ProbeState.record("回执失败 · 已清除本次钥匙");
                    } else {
                        ProbeState.record("接收未完成 · 检查 USB、有效期及两端时钟");
                    }
                }
            } finally {
                removeHandshake(app);
            }
        }
    }

    private String readLine(InputStream input) throws IOException {
        BufferedInputStream stream = new BufferedInputStream(input);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        while (bytes.size() < 65536) {
            requireActive();
            int b = stream.read();
            if (b < 0 || b == '\r') throw new IOException();
            if (b == '\n') return bytes.toString(StandardCharsets.UTF_8.name());
            bytes.write(b);
        }
        throw new IOException();
    }

    private static TestLease parse(String line) throws Exception {
        JSONObject data = new JSONObject(line);
        if (data.length() != 5 || !(data.get("lockData") instanceof String)
                || !"110401".equals(data.get("keyStatus"))
                || !(data.get("startDate") instanceof Long)
                || !(data.get("endDate") instanceof Long)
                || !(data.get("issuedAt") instanceof Long)) throw new IOException();
        return new TestLease(data.getString("lockData"), data.getString("keyStatus"),
                data.getLong("startDate"), data.getLong("endDate"), data.getLong("issuedAt"),
                System.currentTimeMillis(), SystemClock.elapsedRealtime());
    }
}
