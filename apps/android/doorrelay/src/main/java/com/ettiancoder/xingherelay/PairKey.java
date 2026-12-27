package com.ettiancoder.xingherelay;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyProperties;
import android.security.keystore.KeyProtection;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import javax.crypto.SecretKey;

/** Only the explicit door pairing flow can provision this alias. No migration path. */
final class PairKey {
    private static final String ALIAS = "xinghe.door.pairing.v1.";
    private static volatile long generation;
    private static boolean revoked;

    private static KeyStore store() throws GeneralSecurityException, IOException {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        return ks;
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("door-pairing-v1", Context.MODE_PRIVATE);
    }

    static long generation() { return generation; }

    static synchronized String id(Context context) {
        if (revoked) return null;
        String id = prefs(context).getString("pairId", null);
        return Protocol.id(id) ? id : null;
    }

    static synchronized SecretKey load(Context context) throws GeneralSecurityException, IOException {
        String id = id(context);
        if (id == null) return null;
        return (SecretKey) store().getKey(ALIAS + id, null);
    }

    static synchronized SecretKey insert(Context context, SecretKey key)
            throws GeneralSecurityException, IOException {
        if (load(context) != null) throw new GeneralSecurityException();
        revoked = true;
        if (!prefs(context).edit().remove("pairId").commit()) throw new IOException();
        String id = Protocol.nonce();
        String alias = ALIAS + id;
        KeyStore ks = store();
        ks.setEntry(alias, new KeyStore.SecretKeyEntry(key), new KeyProtection.Builder(
                KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                .setDigests(KeyProperties.DIGEST_SHA256).build());
        SecretKey stored = (SecretKey) ks.getKey(alias, null);
        if (stored == null || !prefs(context).edit().putString("pairId", id).commit()) {
            ks.deleteEntry(alias);
            throw new IOException();
        }
        generation++;
        revoked = false;
        return stored;
    }

    static synchronized void revoke(Context context) throws GeneralSecurityException, IOException {
        String id = id(context);
        generation++;
        revoked = true;
        // A failed platform alias deletion must not leave the app consenting to use it.
        boolean persisted = prefs(context).edit().remove("pairId").commit();
        if (id != null) store().deleteEntry(ALIAS + id);
        if (!persisted) throw new IOException();
    }
}
