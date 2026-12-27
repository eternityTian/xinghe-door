package com.ettiancoder.xingherelay;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.function.LongSupplier;
import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.IllegalBlockSizeException;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Pairing and door requests have disjoint verbs and transcripts. One proof per socket. */
final class Protocol {
    static final int PAIR_PORT = 38781, DOOR_PORT = 38782;
    static final int TEST = 0, VOICE = 1;
    static final int UNKNOWN = -4, EXPIRED = -6;
    private static final int LINK = -1;
    // A control byte in lockData can expand to six ASCII bytes in JSON.
    private static final int MAX_JSON = 6 * 65536 + 512;
    static final int MAX_COMMIT = 33 + 4 * ((MAX_JSON + 16 + 2) / 3);
    private static final SecureRandom RNG = new SecureRandom();
    private final int mode;
    private final String context;
    private final String nonce;
    private final String label;
    final boolean automatic;
    private boolean offered, spent, verified, answered;
    private String receipt;

    private Protocol(int mode, String first, String nonce, String tag) {
        // Only pairing keeps the old wire format. A v1 client cannot initiate BLE2.
        automatic = mode != LINK && first != null && first.startsWith("BLE2 AUTO ");
        String prefix = mode == LINK ? "LINK " : automatic ? "BLE2 AUTO " : "BLE2 VOICE ";
        if (first == null || !first.matches(prefix + "[0-9a-f]{32}") || !id(nonce))
            throw new IllegalArgumentException();
        this.mode = mode;
        this.nonce = nonce;
        label = mode == LINK ? "" : " " + (automatic && mode == VOICE ? "AUTO" : modeName(mode)) + " " + tag;
        context = (mode == LINK ? first.substring(prefix.length()) : first) + " " + nonce + label;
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
        return "OFFER2 " + nonce + label + " " + mac(key, "OFFER2 " + context) + "\n";
    }

    boolean verify(SecretKey key, String line) throws GeneralSecurityException {
        if (mode != LINK || !offered || spent) return false;
        spent = true;
        if (line == null || !line.matches("PROVE [0-9a-f]{64}")) return false;
        verified = MessageDigest.isEqual(ascii(line), ascii("PROVE " + mac(key, "PROVE " + context)));
        return verified;
    }

    /** One authenticated envelope per challenge. Business validation happens before BLE access. */
    String open(SecretKey key, String line) throws GeneralSecurityException {
        if (mode == LINK || !offered || spent) return null;
        spent = true;
        if (line == null || line.length() > MAX_COMMIT || line.length() < 57
                || !line.startsWith("COMMIT2 ") || line.charAt(32) != ' ') return null;
        String ivHex = line.substring(8, 32);
        if (!ivHex.matches("[0-9a-f]{24}")) return null;
        byte[] iv = new byte[12];
        for (int i = 0; i < iv.length; i++) {
            iv[i] = (byte) Integer.parseInt(ivHex.substring(i * 2, i * 2 + 2), 16);
        }
        String body = line.substring(33);
        byte[] encrypted;
        try { encrypted = Base64.getDecoder().decode(body); }
        catch (IllegalArgumentException malformed) { return null; }
        if (encrypted.length <= 16 || encrypted.length > (mode == TEST ? 512 : MAX_JSON) + 16
                || !Base64.getEncoder().encodeToString(encrypted).equals(body)) return null;

        // The pairing key stays in AndroidKeyStore. Derive a separate AES-256
        // key for this client nonce, challenge, mode and one-shot standby tag.
        byte[] sessionKey = hmac(key, "KEY2 " + context);
        byte[] plain = null;
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(sessionKey, "AES"), new GCMParameterSpec(128, iv));
            cipher.updateAAD(ascii("COMMIT2 " + context));
            plain = cipher.doFinal(encrypted);
            String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(plain)).toString();
            receipt = context + " " + ivHex + " " +
                    hex(Arrays.copyOfRange(encrypted, encrypted.length - 16, encrypted.length));
            verified = true;
            return json;
        } catch (BadPaddingException | IllegalBlockSizeException | CharacterCodingException invalid) {
            return null;
        } finally {
            Arrays.fill(sessionKey, (byte) 0);
            if (plain != null) Arrays.fill(plain, (byte) 0);
        }
    }

    String paired(SecretKey key) throws GeneralSecurityException {
        if (mode != LINK || !verified || answered) throw new IllegalStateException();
        answered = true;
        return "PAIRED " + mac(key, "PAIRED " + context) + "\n";
    }

    String result(SecretKey key, int code) throws GeneralSecurityException {
        if (mode == LINK || !verified || answered || !valid(mode, code)) throw new IllegalStateException();
        answered = true;
        return "DONE2 " + code + " " + mac(key, "DONE2 " + receipt + " " + code) + "\n";
    }

    private static String mac(SecretKey key, String msg) throws GeneralSecurityException {
        return hex(hmac(key, msg));
    }

    private static byte[] hmac(SecretKey key, String msg) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(key);
        return mac.doFinal(ascii(msg));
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
        return readLine(socket, remaining, 71);
    }

    static String envelope(Socket socket, LongSupplier remaining) throws IOException {
        return readLine(socket, remaining, MAX_COMMIT);
    }

    private static String readLine(Socket socket, LongSupplier remaining, int max) throws IOException {
        InputStream in = socket.getInputStream();
        byte[] chunk = new byte[Math.min(8192, max + 1)];
        StringBuilder s = new StringBuilder(chunk.length);
        while (s.length() <= max) {
            long left = remaining.getAsLong();
            if (left <= 0) throw new IOException();
            socket.setSoTimeout((int) Math.min(4_000, left));
            int size = in.read(chunk);
            if (size <= 0 || remaining.getAsLong() <= 0) throw new IOException();
            for (int i = 0; i < size; i++) {
                int b = chunk[i];
                if (b == 10 && i + 1 == size) return s.toString();
                if (b < 32 || b > 126 || s.length() == max) throw new IOException();
                s.append((char) b);
            }
        }
        throw new IOException();
    }
}
