package com.ettiancoder.xinghe;

import android.app.KeyguardManager;
import android.content.Context;
import android.os.Build;
import android.os.SystemClock;
import android.os.UserManager;
import android.provider.Settings;
import android.system.Os;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.security.keystore.UserNotAuthenticatedException;
import android.util.AtomicFile;
import android.util.Base64;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.Date;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** One explicitly imported, finite, local authorization. No account token is accepted. */
final class KeyVault {
    private static final String STORE = "AndroidKeyStore";
    private static final String ALIAS = "xinghe.daily.key.v1";
    // Legacy v1 records have no alias field. Alternate slots for subsequent writes.
    private static final String SLOT_A = ALIAS + ".a", SLOT_B = ALIAS + ".b";
    private static final String OUTER = "xinghe.daily.record.v1";
    private static final String GCM = "AES/GCM/NoPadding";
    private static JSONObject record;
    private static long lastExpiry;

    static final class Failure extends Exception {
        final int code;
        Failure(int code, String hint) { super(hint); this.code = code; }
    }

    static final class Info {
        final String mac, tag;
        final long expiresAt, keyEnd;
        private final long start, issued;
        final boolean cached;
        final int lockId, keyId, hours;

        Info(JSONObject meta) throws Exception {
            if (meta.length() != 14 || !(meta.get("mac") instanceof String)
                    || !(meta.get("tag") instanceof String) || !(meta.get("cached") instanceof Boolean))
                throw invalid();
            mac = meta.getString("mac");
            tag = meta.getString("tag");
            keyEnd = integer(meta, "end");
            cached = meta.getBoolean("cached");
            lockId = Math.toIntExact(integer(meta, "lockId"));
            keyId = Math.toIntExact(integer(meta, "keyId"));
            start = integer(meta, "start");
            issued = integer(meta, "issued");
            hours = Math.toIntExact(integer(meta, "hours"));
            expiresAt = LeasePolicy.until(start, keyEnd, issued, hours);
            if (expiresAt <= 0 || !LeasePolicy.validMac(mac) || !LeasePolicy.validId(lockId)
                    || !LeasePolicy.validId(keyId) || !"cn".equals(meta.getString("site"))
                    || !"period".equals(meta.getString("kind")) || integer(meta, "status") != 110401
                    || integer(meta, "type") != 110302 || integer(meta, "right") != 1
                    || tag.isEmpty()) throw invalid();
        }

        private RenewalPolicy.Target target() {
            return new RenewalPolicy.Target(tag, lockId, keyId, mac, keyEnd, hours);
        }
    }

    private KeyVault() {}

    private static long integer(JSONObject o, String field) throws Exception {
        Object value = o.get(field);
        if (!(value instanceof Long || value instanceof Integer)) throw invalid();
        return ((Number) value).longValue();
    }

    private static Failure invalid() { return new Failure(-7, "授权无效或已到期，请重新导入"); }
    private static Failure authenticate() { return new Failure(-6, "请先用锁屏密码或强生物识别解锁手机，再重试"); }

    private static int boot(Context c) {
        return Settings.Global.getInt(c.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
    }

    private static long networkTime() {
        if (Build.VERSION.SDK_INT >= 33) {
            try { return SystemClock.currentNetworkTimeClock().millis(); }
            catch (RuntimeException ignored) { /* No recent network synchronization. */ }
        }
        return 0;
    }

    private static AtomicFile file(Context c) {
        return new AtomicFile(new File(c.getNoBackupFilesDir(), "daily.v1"));
    }

    private static File staging(Context c) {
        return new File(c.getNoBackupFilesDir(), "daily.v1.rotate");
    }

    private static String alias(JSONObject value) throws Exception {
        if (!value.has("alias")) return ALIAS;
        String name = value.getString("alias");
        if (!SLOT_A.equals(name) && !SLOT_B.equals(name)) throw invalid();
        return name;
    }

    private static void discardKey(String name) {
        try { store().deleteEntry(name); } catch (Exception ignored) { /* Retry at next open. */ }
    }

    private static void discardOthers(String keep) {
        if (!ALIAS.equals(keep)) discardKey(ALIAS);
        if (!SLOT_A.equals(keep)) discardKey(SLOT_A);
        if (!SLOT_B.equals(keep)) discardKey(SLOT_B);
    }

    private static JSONObject load(Context c) throws Exception {
        if (!c.getSystemService(UserManager.class).isUserUnlocked()) throw authenticate();
        if (record == null && file(c).getBaseFile().exists()) {
            byte[] bytes = file(c).readFully();
            if (bytes.length < 28 || bytes.length > 128_000) throw invalid();
            Cipher cipher = Cipher.getInstance(GCM);
            cipher.init(Cipher.DECRYPT_MODE, store().getKey(OUTER, null),
                    new GCMParameterSpec(128, bytes, 0, 12));
            cipher.updateAAD(OUTER.getBytes(StandardCharsets.US_ASCII));
            byte[] plain = cipher.doFinal(bytes, 12, bytes.length - 12);
            try {
                JSONObject value = new JSONObject(new String(plain, StandardCharsets.UTF_8));
                String active = value.has("box") ? alias(value) : null;
                record = value;
                // Recover from a process death on either side of the atomic rename.
                discardOthers(active);
                staging(c).delete();
            } finally {
                Arrays.fill(plain, (byte) 0);
            }
        }
        return record;
    }

    private static void save(Context c, JSONObject value) throws Exception {
        // The outer key protects identity and time anchors even in address-only mode.
        // It deliberately does not authorize the separately sealed TTLock credential.
        java.security.Key key = store().getKey(OUTER, null);
        if (key == null) key = createKey(OUTER, 0);
        Cipher cipher = Cipher.getInstance(GCM);
        cipher.init(Cipher.ENCRYPT_MODE, key);
        cipher.updateAAD(OUTER.getBytes(StandardCharsets.US_ASCII));
        byte[] iv = cipher.getIV();
        if (iv.length != 12) throw invalid();
        byte[] plain = value.toString().getBytes(StandardCharsets.UTF_8);
        byte[] encrypted;
        try {
            encrypted = cipher.doFinal(plain);
        } finally {
            Arrays.fill(plain, (byte) 0);
        }
        if (iv.length + encrypted.length > 128_000) throw invalid();
        File next = staging(c);
        try {
            try (FileOutputStream out = new FileOutputStream(next)) {
                out.write(iv);
                out.write(encrypted);
                out.getFD().sync();
            }
            // A failed rename must propagate before the previous alias can be deleted.
            Os.rename(next.getAbsolutePath(), file(c).getBaseFile().getAbsolutePath());
            record = value;
        } catch (Exception failure) {
            next.delete();
            throw failure;
        }
    }

    private static KeyStore store() throws Exception {
        KeyStore keys = KeyStore.getInstance(STORE);
        keys.load(null);
        return keys;
    }

    private static SecretKey createKey(String name, long expiresAt) throws Exception {
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE);
        KeyGenParameterSpec.Builder spec = new KeyGenParameterSpec.Builder(name,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256);
        if (!OUTER.equals(name)) {
            spec.setUserAuthenticationRequired(true)
                    .setUserAuthenticationParameters(12 * 3600,
                            KeyProperties.AUTH_DEVICE_CREDENTIAL | KeyProperties.AUTH_BIOMETRIC_STRONG)
                    .setKeyValidityEnd(new Date(expiresAt));
        }
        generator.init(spec.build());
        return generator.generateKey();
    }

    static synchronized void clear(Context c) {
        record = null;
        lastExpiry = 0;
        file(c).delete();
        staging(c).delete();
        discardOthers(null);
        discardKey(OUTER);
    }

    static synchronized long expiresAt(Context c) {
        try {
            if (load(c) != null) return new Info(new JSONObject(record.getString("meta"))).expiresAt;
        } catch (Exception ignored) { return 0; }
        return lastExpiry;
    }

    // Presence only. A temporarily inaccessible user store must not trigger a revoke.
    static synchronized boolean hasRecord(Context c) {
        if (record != null) return true;
        try {
            return !c.getSystemService(UserManager.class).isUserUnlocked()
                    || file(c).getBaseFile().exists();
        } catch (RuntimeException unavailable) { return true; }
    }

    private static Info check(Context c, boolean checkpoint, boolean targetOnly) throws Failure {
        try {
            if (load(c) == null) throw invalid();
            Info info = new Info(new JSONObject(record.getString("meta")));
            long wall = System.currentTimeMillis(), elapsed = SystemClock.elapsedRealtime();
            int boot = boot(c);
            boolean same = boot >= 0 && boot == record.getInt("boot");
            long current = RenewalPolicy.clock(same, wall, elapsed, record.getLong("anchor"),
                    record.getLong("elapsed"), record.getLong("high"),
                    same ? 0 : networkTime(), info.keyEnd);
            if (current == LeasePolicy.WAIT || boot < 0)
                throw new Failure(-6, "请联网校准手机时间后重试");
            if (current <= 0 || !c.getSystemService(KeyguardManager.class).isDeviceSecure()
                    || (!info.cached && current >= info.expiresAt)) {
                clear(c);
                if (wall >= info.expiresAt) lastExpiry = info.expiresAt;
                throw invalid();
            }
            boolean expired = current >= info.expiresAt;
            boolean retire = expired && record.has("box");
            if (retire || !same || checkpoint || current - record.getLong("high") >= 60_000) {
                JSONObject next = new JSONObject(record.toString());
                if (!same) next.put("boot", boot).put("anchor", wall).put("elapsed", elapsed);
                if (retire) {
                    // Keep only the sealed identity until the underlying grant ends.
                    next.remove("iv");
                    next.remove("box");
                    next.remove("alias");
                    next.put("retired", true);
                }
                save(c, next.put("high", current));
                if (retire) discardOthers(null);
            }
            if (targetOnly) {
                if (!info.cached) throw invalid();
            } else if (expired || (info.cached && !record.has("box"))) throw invalid();
            return info;
        } catch (Failure error) {
            throw error;
        } catch (Exception unavailable) {
            // A transient Keystore, storage or startup failure is not permission to erase.
            throw new Failure(-6, "暂时无法验证本机授权，请解锁后重试");
        }
    }

    static synchronized Info info(Context c) {
        try { return check(c, false, false); }
        catch (Failure ignored) { return null; }
    }

    // Identity only. Never substitute this for info() or requireData() when opening a door.
    static synchronized Info renewalTarget(Context c) {
        try { return check(c, false, true); }
        catch (Failure ignored) { return null; }
    }

    // Caller holds the foreground import session and has verified its one-time MAC.
    static synchronized void install(Context c, JSONObject input, boolean cached, int hours) throws Failure {
        writeGrant(c, input, cached, hours, null);
    }

    // The caller verified the current CN cloud response. It must explicitly clear on revocation.
    static synchronized void renew(Context c, JSONObject input, String expectedTag, int lockId,
                                   int keyId, String mac, long originalEnd, int hours) throws Failure {
        writeGrant(c, input, true, hours, new RenewalPolicy.Target(
                expectedTag, lockId, keyId, mac, originalEnd, hours));
    }

    private static void writeGrant(Context c, JSONObject input, boolean cached, int hours,
                                   RenewalPolicy.Target pinned) throws Failure {
        byte[] data = null;
        String candidate = null;
        try {
            long wall = System.currentTimeMillis(), elapsed = SystemClock.elapsedRealtime();
            int boot = boot(c);
            KeyguardManager guard = c.getSystemService(KeyguardManager.class);
            if (!c.getSystemService(UserManager.class).isUserUnlocked() || !guard.isDeviceSecure()
                    || (pinned == null && guard.isDeviceLocked())) throw authenticate();
            if (boot < 0 || input.length() != (cached ? 14 : 13)
                    || !Boolean.valueOf(cached).equals(input.get("cached"))
                    || integer(input, "hours") != hours || input.has("lockData") != cached
                    || !RenewalPolicy.fresh(integer(input, "issued"), wall)
                    || integer(input, "start") > wall || input.has("tag")) throw invalid();
            if (cached) {
                Object field = input.remove("lockData");
                if (!(field instanceof String value) || value.trim().isEmpty()
                        || value.length() > 65_536) throw invalid();
                for (int i = 0; i < value.length(); i++)
                    if (Character.isISOControl(value.charAt(i))) throw invalid();
                data = value.getBytes(StandardCharsets.UTF_8);
            }
            input.put("tag", pinned == null ? UUID.randomUUID().toString() : pinned.tag);
            Info incoming = new Info(input);
            if (wall >= incoming.expiresAt) throw invalid();
            long high = wall;
            if (pinned != null) {
                Info stored = check(c, true, true);
                high = Math.max(wall, record.getLong("high"));
                if (!RenewalPolicy.permits(stored.target(), pinned, incoming.target(),
                        stored.issued, incoming.start, incoming.issued, high)) throw invalid();
            } else {
                Info old = info(c);
                // An explicit foreground import can replace an expired cache. Never
                // overwrite a record merely because startup or clock sync is pending.
                if (old == null && (record != null || file(c).getBaseFile().exists())) {
                    if (record == null || !record.optBoolean("retired", false)) throw invalid();
                    check(c, false, true);
                }
                if (old != null && (old.lockId != incoming.lockId
                        || old.keyId != incoming.keyId || !old.mac.equals(incoming.mac)))
                    throw new Failure(-7, "本机已有其他授权或尚未校时，请先核对并清除旧授权");
            }
            String meta = input.toString();
            JSONObject next = new JSONObject().put("meta", meta).put("anchor", wall)
                    .put("elapsed", elapsed).put("high", high).put("boot", boot);
            if (cached) {
                candidate = record != null && SLOT_A.equals(alias(record)) ? SLOT_B : SLOT_A;
                Cipher cipher = Cipher.getInstance(GCM);
                cipher.init(Cipher.ENCRYPT_MODE, createKey(candidate, incoming.expiresAt));
                cipher.updateAAD(meta.getBytes(StandardCharsets.UTF_8));
                if (cipher.getIV().length != 12) throw invalid();
                next.put("alias", candidate);
                next.put("iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP));
                next.put("box", Base64.encodeToString(cipher.doFinal(data), Base64.NO_WRAP));
                byte[] verified = decrypt(next);
                try {
                    if (!java.security.MessageDigest.isEqual(data, verified)) throw invalid();
                } finally { Arrays.fill(verified, (byte) 0); }
            }
            long now = System.currentTimeMillis();
            if (!RenewalPolicy.fresh(incoming.issued, now)
                    || LeasePolicy.check(true, now, SystemClock.elapsedRealtime(), wall,
                    elapsed, high, 0, incoming.expiresAt) <= 0) throw invalid();
            if (!guard.isDeviceSecure() || (pinned == null && guard.isDeviceLocked()))
                throw authenticate();
            save(c, next);
            // Only a successful atomic replacement makes the old alias disposable.
            String keep = candidate;
            candidate = null;
            lastExpiry = 0;
            discardOthers(keep);
        } catch (Failure error) {
            throw error;
        } catch (UserNotAuthenticatedException expired) {
            throw authenticate();
        } catch (Exception unavailable) {
            throw new Failure(-7, "写入失败，请检查设备安全设置");
        } finally {
            if (data != null) Arrays.fill(data, (byte) 0);
            if (candidate != null) discardKey(candidate);
        }
    }

    private static byte[] decrypt(JSONObject value) throws Exception {
        Cipher cipher = Cipher.getInstance(GCM);
        cipher.init(Cipher.DECRYPT_MODE, store().getKey(alias(value), null),
                new GCMParameterSpec(128, Base64.decode(value.getString("iv"), Base64.NO_WRAP)));
        cipher.updateAAD(value.getString("meta").getBytes(StandardCharsets.UTF_8));
        return cipher.doFinal(Base64.decode(value.getString("box"), Base64.NO_WRAP));
    }

    private static byte[] readData(Context c, String tag) throws Failure {
        Info info = check(c, true, false);
        if (!info.cached || !info.tag.equals(tag)) throw invalid();
        try {
            byte[] data = decrypt(record);
            if (data.length == 0 || System.currentTimeMillis() >= info.expiresAt) {
                Arrays.fill(data, (byte) 0);
                throw invalid();
            }
            return data;
        } catch (UserNotAuthenticatedException expired) {
            throw authenticate();
        } catch (Exception unavailable) {
            throw invalid();
        }
    }

    static synchronized boolean authenticated(Context c, String tag) {
        try {
            byte[] data = readData(c, tag);
            Arrays.fill(data, (byte) 0);
            return true;
        } catch (Failure denied) { return false; }
    }

    static synchronized String requireData(Context c, String tag) throws Failure {
        byte[] data = readData(c, tag);
        try { return new String(data, StandardCharsets.UTF_8); }
        finally { Arrays.fill(data, (byte) 0); }
    }
}
