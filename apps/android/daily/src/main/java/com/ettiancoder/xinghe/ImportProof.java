package com.ettiancoder.xinghe;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Locale;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/** Keys are bound to both random challenges, the selected mode and the chosen lifetime. */
final class ImportProof implements AutoCloseable {
    private final byte[] proofKey, dataKey;

    static String digits() {
        SecureRandom random = new SecureRandom();
        return String.format(Locale.ROOT, "%06d%06d", random.nextInt(1_000_000), random.nextInt(1_000_000));
    }

    static String challenge() {
        byte[] value = new byte[16];
        new SecureRandom().nextBytes(value);
        return hex(value);
    }

    private static String hex(byte[] bytes) {
        char[] chars = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            chars[i * 2] = Character.forDigit((bytes[i] & 255) >>> 4, 16);
            chars[i * 2 + 1] = Character.forDigit(bytes[i] & 15, 16);
        }
        return new String(chars);
    }

    private static byte[] hmac(byte[] key, String value) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(value.getBytes(StandardCharsets.US_ASCII));
    }

    ImportProof(String code, String client, String phone, boolean cached, int hours) throws Exception {
        String salt = "XH1|" + client + "|" + phone + "|" + (cached ? "key" : "mac") + "|" + hours;
        PBEKeySpec spec = new PBEKeySpec(code.toCharArray(),
                salt.getBytes(StandardCharsets.US_ASCII), 150_000, 256);
        byte[] master = null;
        try {
            master = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            proofKey = hmac(master, "auth");
            dataKey = hmac(master, "enc");
        } finally {
            spec.clearPassword();
            if (master != null) Arrays.fill(master, (byte) 0);
        }
    }

    String proof(String content) throws Exception { return hex(hmac(proofKey, content)); }

    byte[] open(String encrypted, String signature) throws Exception {
        if (!MessageDigest.isEqual(proof("client:" + encrypted).getBytes(StandardCharsets.US_ASCII),
                signature.getBytes(StandardCharsets.US_ASCII))) throw new SecurityException();
        byte[] box = Base64.getDecoder().decode(encrypted);
        if (box.length < 32 || box.length > 70_000 || box.length % 16 != 0) throw new SecurityException();
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(dataKey, "AES"), new IvParameterSpec(box, 0, 16));
        return cipher.doFinal(box, 16, box.length - 16);
    }

    @Override public void close() {
        Arrays.fill(proofKey, (byte) 0);
        Arrays.fill(dataKey, (byte) 0);
    }
}
