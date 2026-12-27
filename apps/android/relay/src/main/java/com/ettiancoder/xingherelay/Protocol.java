package com.ettiancoder.xingherelay;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.function.LongSupplier;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

/** Two distinct handshakes. Neither a daily credential nor a PIN goes on the wire. */
final class Protocol {
    private static final SecureRandom RNG = new SecureRandom();
    private final String suffix;
    private final String challenge;
    private final boolean pairing;
    private boolean spent;
    private boolean authenticated;
    private boolean answered;

    Protocol(boolean pairing, String hello, String nonce) {
        String prefix = pairing ? "PAIR " : "HELLO ";
        if (hello == null || !hello.matches(prefix + "[0-9a-f]{32}") ||
                !nonce.matches("[0-9a-f]{32}")) throw new IllegalArgumentException();
        this.pairing = pairing;
        this.suffix = " " + hello.substring(prefix.length()) + " " + nonce;
        challenge = "CHALLENGE " + nonce + "\n";
    }

    static String nonce() {
        byte[] bytes = new byte[16];
        RNG.nextBytes(bytes);
        return hex(bytes);
    }

    static String pin() {
        StringBuilder value = new StringBuilder(12);
        for (int i = 0; i < 12; i++) value.append(RNG.nextInt(10));
        return value.toString();
    }

    String challenge() { return challenge; }

    SecretKey derive(String pin) throws GeneralSecurityException {
        if (!pairing || !pin.matches("[0-9]{12}")) throw new IllegalArgumentException();
        byte[] raw = ascii(mac(new SecretKeySpec(ascii(pin), "HmacSHA256"), "PAIR" + suffix));
        try { return new SecretKeySpec(raw, "HmacSHA256"); }
        finally { Arrays.fill(raw, (byte) 0); }
    }

    boolean verify(SecretKey key, String line) throws GeneralSecurityException {
        if (spent) return false;
        spent = true;
        String verb = pairing ? "PROVE" : "READ";
        if (line == null || !line.matches(verb + " [0-9a-f]{64}")) return false;
        authenticated = MessageDigest.isEqual(ascii(line), ascii(verb + " " + mac(key, verb + suffix)));
        return authenticated;
    }

    String paired(SecretKey key) throws GeneralSecurityException {
        if (!pairing || !authenticated || answered) throw new IllegalStateException();
        answered = true;
        return "PAIRED " + mac(key, "PAIRED" + suffix) + "\n";
    }

    static boolean valid(int code) {
        return (code >= -8 && code <= 100) || (code >= 1001 && code <= 1100);
    }

    String result(SecretKey key, int code) throws GeneralSecurityException {
        if (pairing || !authenticated || answered || !valid(code)) throw new IllegalStateException();
        answered = true;
        return "RESULT " + code + " " + mac(key, "RESULT" + suffix + " " + code) + "\n";
    }

    private static String mac(SecretKey key, String msg) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(key);
        return hex(mac.doFinal(ascii(msg)));
    }

    private static String hex(byte[] bytes) {
        StringBuilder s = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) s.append(Character.forDigit((b >>> 4) & 15, 16))
                .append(Character.forDigit(b & 15, 16));
        return s.toString();
    }

    static InetSocketAddress local(int port) throws IOException {
        return new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), port);
    }

    private static byte[] ascii(String s) { return s.getBytes(StandardCharsets.US_ASCII); }

    static void write(Socket socket, String s) throws IOException {
        socket.getOutputStream().write(ascii(s));
    }

    static String line(Socket socket, LongSupplier remaining) throws IOException {
        InputStream in = socket.getInputStream();
        StringBuilder s = new StringBuilder(70);
        while (s.length() <= 70) {
            long left = remaining.getAsLong();
            if (left <= 0) throw new IOException();
            socket.setSoTimeout((int) Math.min(4000, left));
            int b = in.read();
            if (b == 10) return s.toString();
            if (b < 32 || b > 126) throw new IOException();
            s.append((char) b);
        }
        throw new IOException();
    }
}
