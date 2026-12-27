package com.ettiancoder.xinghecloud;

import static com.ettiancoder.xinghecloud.Rules.*;
import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import org.json.JSONObject;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** One encrypted profile. The file never includes account, password, hash or BLE material. */
final class CloudVault {
    private static final String ALIAS = "xinghecloud.renew.v1";
    private static final String PROVIDER = "AndroidKeyStore";
    private static final String GCM = "AES/GCM/NoPadding";
    private static final byte[] AAD = ALIAS.getBytes(StandardCharsets.US_ASCII);
    private static final Set<String> ALLOWED = Set.of("profile","lockId","keyId","mac","hours",
            "end","cap","clientId","clientSecret","access","refresh","rotate");
    private final AtomicFile file;

    CloudVault(Context context) {
        file = new AtomicFile(new File(context.getNoBackupFilesDir(),"renew.v1"));
    }

    private KeyStore store() throws Exception {
        KeyStore keys = KeyStore.getInstance(PROVIDER);
        keys.load(null);
        return keys;
    }

    private SecretKey key(boolean create) throws Exception {
        KeyStore keys = store();
        SecretKey key = (SecretKey)keys.getKey(ALIAS,null);
        if (key != null || !create) return key;
        KeyGenerator gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER);
        gen.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());
        return gen.generateKey();
    }

    Map<String,Object> load() throws Failure {
        byte[] raw = null;
        try {
            byte[] bytes = file.readFully();
            require(bytes.length >= 28 && bytes.length < 256 * 1024, LOGIN);
            Cipher cipher = Cipher.getInstance(GCM);
            cipher.init(Cipher.DECRYPT_MODE,key(false),new GCMParameterSpec(128,bytes,0,12));
            cipher.updateAAD(AAD);
            raw = cipher.doFinal(bytes,12,bytes.length-12);
            Map<String,Object> data = CloudNetwork.decode(raw);
            require(ALLOWED.equals(data.keySet()), LOGIN);
            return data;
        } catch (FileNotFoundException absent) { return null; }
        catch (Exception bad) { throw new Failure(LOGIN); }
        finally { if (raw != null) Arrays.fill(raw,(byte)0); }
    }

    void save(Map<String,Object> values) throws Failure {
        require(ALLOWED.equals(values.keySet()), TRANSIENT);
        FileOutputStream out = null;
        byte[] raw = null;
        try {
            raw = new JSONObject(values).toString().getBytes(StandardCharsets.UTF_8);
            Cipher cipher = Cipher.getInstance(GCM);
            cipher.init(Cipher.ENCRYPT_MODE,key(true));
            cipher.updateAAD(AAD);
            byte[] iv = cipher.getIV(), encrypted = cipher.doFinal(raw);
            require(iv.length == 12, TRANSIENT);
            byte[] envelope = Arrays.copyOf(iv,iv.length+encrypted.length);
            System.arraycopy(encrypted,0,envelope,iv.length,encrypted.length);
            out = file.startWrite();
            out.write(envelope);
            out.getFD().sync();
            file.finishWrite(out);
            out = null;
            // AtomicFile can log a failed rename without throwing. A rotated token
            // must be durably visible before another list request is attempted.
            require(Arrays.equals(envelope,file.readFully()),TRANSIENT);
        } catch (Exception unavailable) {
            if (out != null) file.failWrite(out);
            throw new Failure(TRANSIENT);
        } finally { if (raw != null) Arrays.fill(raw,(byte)0); }
    }

    void clear(String profile) throws Failure {
        Map<String,Object> current = load();
        if (current == null || !profile.equals(current.get("profile"))) return;
        try {
            file.delete();
            store().deleteEntry(ALIAS);
        } catch (Exception failed) { throw new Failure(TRANSIENT); }
    }
}
