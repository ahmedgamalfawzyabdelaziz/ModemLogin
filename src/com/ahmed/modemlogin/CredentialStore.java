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
    private final String alias;
    private final File file;
    /** Why the last load() gave nothing, in words fit for the log. Never a value. */
    private String lastFailure = "not read yet";

    /** Router login store (original alias/file, unchanged so saved router logins survive). */
    CredentialStore(Context ctx) {
        this(ctx, "modem_login_key", "cred.bin");
    }

    /**
     * A separate encrypted store (WE credentials, WE cookie backup): its own Keystore alias and
     * file, so deleting WE data never touches the router login and vice versa. The app manifest
     * sets allowBackup=false, and the Keystore key never leaves the phone, so a reinstall or a
     * cloud restore cannot resurrect these values.
     */
    CredentialStore(Context ctx, String alias, String fileName) {
        this.alias = alias;
        file = new File(ctx.getFilesDir(), fileName);
    }

    private SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (!ks.containsAlias(alias)) {
            KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            kg.init(new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build());
            return kg.generateKey();
        }
        return (SecretKey) ks.getKey(alias, null);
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
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        FileOutputStream o = new FileOutputStream(tmp);
        try {
            o.write(iv.length);
            o.write(iv);
            o.write(enc);
            o.flush();
            o.getFD().sync();
        } finally { o.close(); }
        if (!tmp.renameTo(file)) {
            tmp.delete();
            throw new java.io.IOException("could not store credentials");
        }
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
        new File(file.getParentFile(), file.getName() + ".tmp").delete();
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            if (ks.containsAlias(alias)) ks.deleteEntry(alias);
        } catch (Exception ignored) { }
    }
}
