package com.ettiancoder.xingherelay;

import android.security.keystore.KeyProperties;
import android.security.keystore.KeyProtection;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import javax.crypto.SecretKey;

/** Scoped to signing battery requests. Never used to handle a TTLock key. */
final class PairKey {
    private static final String ALIAS = "xinghe.read-battery.v1";
    private static volatile long generation;

    private static KeyStore store() throws GeneralSecurityException, IOException {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        return ks;
    }

    static long generation() { return generation; }

    static synchronized SecretKey load() throws GeneralSecurityException, IOException {
        return (SecretKey) store().getKey(ALIAS, null);
    }

    static synchronized SecretKey insert(SecretKey key) throws GeneralSecurityException, IOException {
        KeyStore ks = store();
        if (ks.containsAlias(ALIAS)) throw new GeneralSecurityException();
        ks.setEntry(ALIAS, new KeyStore.SecretKeyEntry(key), new KeyProtection.Builder(
                KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                .setDigests(KeyProperties.DIGEST_SHA256).build());
        generation++;
        return (SecretKey) ks.getKey(ALIAS, null);
    }

    static synchronized void revoke() throws GeneralSecurityException, IOException {
        generation++;
        store().deleteEntry(ALIAS);
    }
}
