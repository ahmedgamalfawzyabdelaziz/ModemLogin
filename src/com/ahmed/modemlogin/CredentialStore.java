package com.ahmed.modemlogin;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Username and password, encrypted with AES/GCM under a key that lives in the Android Keystore.
 * The file in app-private storage holds only IV + ciphertext. Nothing is logged or kept in preferences.
 */
final class CredentialStore {
    private static final String ALIAS = "modem_login_key";
    private static final String FILE = "cred.bin";
    private final File file;
    /** Why the last load() gave nothing, in words fit for the log. Never a value. */
    private String lastFailure = "not read yet";

    CredentialStore(Context ctx) {
        file = new File(ctx.getFilesDir(), FILE);
    }

    private SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (!ks.containsAlias(ALIAS)) {
            KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            kg.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build());
            return kg.generateKey();
        }
        return (SecretKey) ks.getKey(ALIAS, null);
    }

    boolean exists() { return file.exists(); }

    void save(String user, String pass) throws Exception {
        byte[] u = user.getBytes(StandardCharsets.UTF_8);
        byte[] p = pass.getBytes(StandardCharsets.UTF_8);
        byte[] plain = new byte[4 + u.length + p.length];
        plain[0] = (byte) (u.length >> 24); plain[1] = (byte) (u.length >> 16);
        plain[2] = (byte) (u.length >> 8); plain[3] = (byte) u.length;
        System.arraycopy(u, 0, plain, 4, u.length);
        System.arraycopy(p, 0, plain, 4 + u.length, p.length);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key());
        byte[] iv = c.getIV();
        byte[] enc = c.doFinal(plain);
        FileOutputStream o = new FileOutputStream(file);
        try {
            o.write(iv.length);
            o.write(iv);
            o.write(enc);
        } finally { o.close(); }
    }

    /** Why the last load() gave nothing: nothing saved, or the saved one could not be read. */
    String lastFailure() { return lastFailure; }

    /** Returns {user, pass} or null if nothing is saved or it cannot be decrypted. */
    String[] load() {
        try {
            if (!file.exists()) { lastFailure = "no saved user name and password"; return null; }
            byte[] all = new byte[(int) file.length()];
            FileInputStream in = new FileInputStream(file);
            try {
                int off = 0, n;
                while (off < all.length && (n = in.read(all, off, all.length - off)) > 0) off += n;
            } finally { in.close(); }
            int ivLen = all[0] & 0xff;
            byte[] iv = new byte[ivLen];
            System.arraycopy(all, 1, iv, 0, ivLen);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, iv));
            byte[] plain = c.doFinal(all, 1 + ivLen, all.length - 1 - ivLen);
            int ul = ((plain[0] & 0xff) << 24) | ((plain[1] & 0xff) << 16) | ((plain[2] & 0xff) << 8) | (plain[3] & 0xff);
            String[] out = new String[] {
                new String(plain, 4, ul, StandardCharsets.UTF_8),
                new String(plain, 4 + ul, plain.length - 4 - ul, StandardCharsets.UTF_8) };
            lastFailure = null;
            return out;
        } catch (Exception e) {
            // The keystore can refuse once on the first read after a start. Silence here is what made a
            // whole start fill nothing and click nothing, so the reason is kept and named in the log.
            lastFailure = "the saved user name and password could not be read ("
                    + e.getClass().getSimpleName() + ")";
            return null;
        }
    }

    void forget() {
        file.delete();
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            if (ks.containsAlias(ALIAS)) ks.deleteEntry(ALIAS);
        } catch (Exception ignored) { }
    }
}
