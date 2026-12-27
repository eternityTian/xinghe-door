package com.ettiancoder.xinghe;

import android.content.Context;
import android.content.SharedPreferences;
import android.app.job.JobScheduler;
import android.util.AtomicFile;
import java.io.File;
import java.security.KeyStore;

/** Only legacy artifacts inside the main package. Never touch relay keys, history or other apps. */
final class Legacy {
    private static final String INITIALIZED = "lite.disarmed.v1";
    private static final String[] FILES = {"daily.v1","daily.v1.rotate","renew.v1"};
    private static final String[] ALIASES = {"xinghe.daily.key.v1","xinghe.daily.key.v1.a",
            "xinghe.daily.key.v1.b","xinghe.daily.record.v1","xinghecloud.renew.v1"};
    private static boolean ready;
    static boolean ready() { return ready; }

    static void initialize(Context c) {
        c.getSystemService(JobScheduler.class).cancel(8021);
        SharedPreferences prefs = DoorJournal.prefs(c);
        if (!prefs.getBoolean(INITIALIZED,false)) {
            if (!prefs.edit().remove("optIn").remove("armedAt").remove("armedBoot").remove("pairId")
                    .putBoolean(INITIALIZED,true).commit())
                throw new IllegalStateException("无法停用旧版待命");
        }
        ready = clean(c);
    }

    private static KeyStore store() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        return ks;
    }

    private static boolean clean(Context c) {
        try {
            for (String k : DoorJournal.prefs(c).getAll().keySet()) if (k.startsWith("renew.")) return false;
            for (String name : FILES) {
                for (String suffix : new String[]{"",".bak",".new"})
                    if (new File(c.getNoBackupFilesDir(),name+suffix).exists()) return false;
            }
            KeyStore ks = store();
            for (String alias : ALIASES) if (ks.containsAlias(alias)) return false;
            return true;
        } catch (Exception unavailable) { return false; }
    }

    static boolean removeAfterConfirmation(Context c) {
        if (ready || DoorService.running()) return false;
        try {
            KeyStore ks = store();
            for (String alias : ALIASES) if (ks.containsAlias(alias)) ks.deleteEntry(alias);
            for (String name : FILES) new AtomicFile(new File(c.getNoBackupFilesDir(),name)).delete();
            SharedPreferences prefs = DoorJournal.prefs(c);
            SharedPreferences.Editor edit = prefs.edit();
            for (String k : prefs.getAll().keySet()) if (k.startsWith("renew.")) edit.remove(k);
            ready = edit.commit() && clean(c);
        } catch (Exception unavailable) { ready = false; }
        return ready;
    }
}
