package com.ettiancoder.linktest;

import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** One challenge, one read-only operation. A different nonce pair binds each response. */
final class ReadProtocol {
    private static final Pattern HELLO = Pattern.compile("HELLO [0-9a-f]{32}");
    private static final Pattern READ = Pattern.compile("READ [0-9a-f]{64}");
    private final String secret;
    private final String suffix;
    private final String challenge;
    private boolean attempted;
    private boolean accepted;
    private boolean answered;

    ReadProtocol(String secret, String hello, String nonce) {
        if (secret == null || !secret.matches("[a-f0-9]{64}") || hello == null
                || !HELLO.matcher(hello).matches() || !nonce.matches("[0-9a-f]{32}"))
            throw new IllegalArgumentException();
        this.secret = secret;
        this.suffix = " " + hello.substring(6) + " " + nonce;
        this.challenge = "CHALLENGE " + nonce + "\n";
    }

    static String nonce() {
        byte[] random = new byte[16];
        new SecureRandom().nextBytes(random);
        return hex(random);
    }

    String challenge() { return challenge; }

    boolean accept(String request) throws GeneralSecurityException {
        if (attempted) return false;
        attempted = true;
        if (request == null || !READ.matcher(request).matches()) return false;
        accepted = MessageDigest.isEqual(ascii(request.substring(5)), ascii(mac("READ" + suffix)));
        return accepted;
    }

    String reply(int code) throws GeneralSecurityException {
        if (!accepted || answered || code < -5 || code > 100) throw new IllegalStateException();
        answered = true;
        return "RESULT " + code + " " + mac("RESULT" + suffix + " " + code) + "\n";
    }

    private String mac(String text) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(ascii(secret), "HmacSHA256"));
        return hex(mac.doFinal(ascii(text)));
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) out.append(Character.forDigit((b >>> 4) & 15, 16))
                .append(Character.forDigit(b & 15, 16));
        return out.toString();
    }

    static byte[] ascii(String text) { return text.getBytes(StandardCharsets.US_ASCII); }

    static String line(Socket socket, LongSupplier remaining) throws IOException {
        InputStream in = socket.getInputStream();
        StringBuilder out = new StringBuilder(69);
        while (out.length() <= 69) {
            long left = remaining.getAsLong();
            if (left <= 0) throw new IOException();
            socket.setSoTimeout((int) left);
            int b = in.read();
            if (b == 10) return out.toString();
            if (b < 32 || b > 126) throw new IOException();
            out.append((char)b);
        }
        throw new IOException();
    }
}
