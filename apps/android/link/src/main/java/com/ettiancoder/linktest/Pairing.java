package com.ettiancoder.linktest;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.regex.Pattern;

/** Only an explicitly approved pairing survives the current receiver session. */
final class Pairing {
    static final long TIMEOUT = 90_000L;
    private static final Pattern SECRET = Pattern.compile("[0-9a-f]{64}");
    private static final String HEX = "0123456789ABCDEF";
    private static final String KEY = "approved";
    private static Window current;

    private Pairing() {}

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("xinghe_pairing", Context.MODE_PRIVATE);
    }

    static synchronized String secret(Context context) {
        String value = prefs(context).getString(KEY, null);
        return value != null && SECRET.matcher(value).matches() ? value : null;
    }

    static String fingerprint(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.US_ASCII));
            StringBuilder result = new StringBuilder(8);
            for (int i = 0; i < 4; i++) {
                result.append(HEX.charAt((digest[i] & 255) >>> 4));
                result.append(HEX.charAt(digest[i] & 15));
            }
            return result.toString();
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable");
        }
    }

    // The UI holds only this identity token. Two requests with equal fingerprints are distinct.
    static final class Prompt {
        final String number;
        final long until;

        Prompt(String number, long until) {
            this.number = number;
            this.until = until;
        }
    }

    /** A bounded state machine. Production calls are serialized by Pairing's class lock. */
    static final class Window {
        private final long end;
        private String candidate;
        private Prompt prompt;

        Window(long end) { this.end = end; }

        void clear() {
            candidate = null;
            prompt = null;
        }

        Prompt pending(long now) {
            if (prompt != null && now >= prompt.until) clear();
            return prompt;
        }

        String reply(String line, String saved, long now) {
            pending(now);
            if (now >= end || line == null || !line.startsWith("PAIR ")) return null;
            String value = line.substring(5);
            if (!SECRET.matcher(value).matches()) return null;
            if (saved != null) {
                return saved.equals(value) ? "PAIRED " + fingerprint(value) + "\n" : null;
            }
            if (candidate == null) {
                candidate = value;
                prompt = new Prompt(fingerprint(value), Math.min(end, now + TIMEOUT));
            }
            return candidate.equals(value) ? "PENDING " + prompt.number + "\n" : null;
        }

        String take(Prompt expected, long now) {
            if (expected == null || pending(now) != expected) return null;
            String value = candidate;
            clear();
            return value;
        }
    }

    static synchronized Window begin(long end) {
        if (current != null) current.clear();
        current = new Window(end);
        return current;
    }

    static synchronized void stop(Window window) {
        if (current == null || current != window) return;
        current.clear();
        current = null;
    }

    static synchronized String receive(Context context, Window window, String line, Runnable onNew) {
        if (current == null || current != window) return null;
        long now = SystemClock.elapsedRealtime();
        Prompt old = current.pending(now);
        String reply = current.reply(line, secret(context), now);
        if (old == null && current.pending(now) != null) onNew.run();
        return reply;
    }

    static synchronized Prompt pending() {
        return current == null ? null : current.pending(SystemClock.elapsedRealtime());
    }

    static synchronized boolean approve(Context context, Prompt prompt) {
        if (current == null || secret(context) != null) return false;
        String value = current.take(prompt, SystemClock.elapsedRealtime());
        if (value == null) return false;
        prefs(context).edit().putString(KEY, value).apply();
        return true;
    }

    static synchronized void reject(Prompt prompt) {
        if (current != null) current.take(prompt, SystemClock.elapsedRealtime());
    }

    static synchronized void forget(Context context) {
        if (current != null) current.clear();
        prefs(context).edit().remove(KEY).apply();
    }
}
