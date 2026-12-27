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

/** Pairing and door requests have disjoint verbs and transcripts. One proof per socket. */
final class Protocol {
    static final int PAIR_PORT = 38781, DOOR_PORT = 38782;
    static final int TEST = 0, VOICE = 1;
    static final int UNKNOWN = -4, EXPIRED = -6;
    private static final int LINK = -1;
    private static final SecureRandom RNG = new SecureRandom();
    private final int mode;
    private final String context;
    private final String nonce;
    private final String label;
    final boolean automatic;
    private boolean offered, spent, verified, answered;

    private Protocol(int mode, String first, String nonce, String tag) {
        // Preserve the voice and pairing transcripts byte for byte. Only the
        // unified relay accepts AUTO and commits the trigger in every proof.
        automatic = RelayEdition.UNIFIED && mode != LINK && first != null && first.startsWith("AUTO ");
        String prefix = mode == LINK ? "LINK " : automatic ? "AUTO " : "DOOR ";
        if (first == null || !first.matches(prefix + "[0-9a-f]{32}") || !id(nonce))
            throw new IllegalArgumentException();
        this.mode = mode;
        this.nonce = nonce;
        String pair = first.substring(prefix.length()) + " " + nonce;
        label = mode == LINK ? "" : " " + (automatic && mode == VOICE ? "AUTO" : modeName(mode)) + " " + tag;
        context = (automatic ? "AUTO " : "") + pair + label;
    }

    static Protocol pairing(String first, String nonce) {
        return new Protocol(LINK, first, nonce, null);
    }

    static Protocol request(String first, String nonce, int mode, String tag) {
        if (!arm(mode, tag)) throw new IllegalArgumentException();
        return new Protocol(mode, first, nonce, tag);
    }

    static boolean id(String value) {
        return value != null && value.matches("[0-9a-f]{32}");
    }

    static boolean arm(int mode, String tag) {
        return (mode == TEST || mode == VOICE) && id(tag);
    }

    private static String modeName(int mode) {
        return switch (mode) {
            case TEST -> "TEST";
            case VOICE -> "VOICE";
            default -> throw new IllegalArgumentException();
        };
    }

    static long window(int mode) {
        return switch (mode) {
            case TEST, VOICE -> 4_000;
            default -> throw new IllegalArgumentException();
        };
    }

    static boolean fresh(long from, long now, long budget) {
        return from >= 0 && now >= from && now - from < budget;
    }

    static boolean valid(int mode, int code) {
        if (mode != TEST && mode != VOICE) return false;
        return (code >= -7 && code <= -1) || code == (mode == TEST ? 2 : 1);
    }

    static String nonce() {
        byte[] bytes = new byte[16];
        RNG.nextBytes(bytes);
        return hex(bytes);
    }

    static int requestId() { return RNG.nextInt(Integer.MAX_VALUE - 1) + 1; }

    static String pin() {
        StringBuilder value = new StringBuilder(12);
        for (int i = 0; i < 12; i++) value.append(RNG.nextInt(10));
        return value.toString();
    }

    String challenge() {
        if (mode != LINK || offered) throw new IllegalStateException();
        offered = true;
        return "CHALLENGE " + nonce + "\n";
    }

    SecretKey derive(String pin) throws GeneralSecurityException {
        if (mode != LINK || pin == null || !pin.matches("[0-9]{12}")) throw new IllegalArgumentException();
        byte[] seed = ascii(pin);
        byte[] raw = null;
        try {
            raw = ascii(mac(new SecretKeySpec(seed, "HmacSHA256"), "LINK " + context));
            return new SecretKeySpec(raw, "HmacSHA256");
        } finally {
            Arrays.fill(seed, (byte) 0);
            if (raw != null) Arrays.fill(raw, (byte) 0);
        }
    }

    String offer(SecretKey key) throws GeneralSecurityException {
        if (mode == LINK || offered) throw new IllegalStateException();
        offered = true;
        return "OFFER " + nonce + label + " " + mac(key, "OFFER " + context) + "\n";
    }

    boolean verify(SecretKey key, String line) throws GeneralSecurityException {
        if (!offered || spent) return false;
        spent = true;
        String verb = mode == LINK ? "PROVE" : "COMMIT";
        if (line == null || !line.matches(verb + " [0-9a-f]{64}")) return false;
        verified = MessageDigest.isEqual(ascii(line), ascii(verb + " " + mac(key, verb + " " + context)));
        return verified;
    }

    String paired(SecretKey key) throws GeneralSecurityException {
        if (mode != LINK || !verified || answered) throw new IllegalStateException();
        answered = true;
        return "PAIRED " + mac(key, "PAIRED " + context) + "\n";
    }

    String result(SecretKey key, int code) throws GeneralSecurityException {
        if (mode == LINK || !verified || answered || !valid(mode, code)) throw new IllegalStateException();
        answered = true;
        return "DONE " + code + " " + mac(key, "DONE " + context + " " + code) + "\n";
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
        if (port != DOOR_PORT && port != PAIR_PORT) throw new IllegalArgumentException();
        return new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), port);
    }

    private static byte[] ascii(String s) { return s.getBytes(StandardCharsets.US_ASCII); }

    static void write(Socket socket, String s) throws IOException {
        socket.getOutputStream().write(ascii(s));
    }

    static String line(Socket socket, LongSupplier remaining) throws IOException {
        InputStream in = socket.getInputStream();
        // Longest input frame is "COMMIT " + 64 lowercase hex digits, then LF.
        StringBuilder s = new StringBuilder(71);
        while (s.length() <= 71) {
            long left = remaining.getAsLong();
            if (left <= 0) throw new IOException();
            socket.setSoTimeout((int) Math.min(4_000, left));
            int b = in.read();
            if (b == 10 && remaining.getAsLong() > 0) return s.toString();
            if (b < 32 || b > 126) throw new IOException();
            s.append((char) b);
        }
        throw new IOException();
    }
}
