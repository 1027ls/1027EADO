package cn.eado1027.track;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyStore;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** One per launcher process, used off the UI thread on Android 6.0 and later. */
final class HeadUnitSessionVault {
    private static final String ALIAS = "cn.eado1027.track.account.v1";
    private static final byte[] AAD = ALIAS.getBytes(StandardCharsets.UTF_8);
    private static final int IV_BYTES = 12, TAG_BYTES = 16, LIMIT = 65536;
    private static final int OVERHEAD = 1 + IV_BYTES + TAG_BYTES;
    private final AtomicFile file;

    HeadUnitSessionVault(Context app) {
        File dir = app.getNoBackupFilesDir();
        if (dir == null) throw new IllegalStateException("车机安全存储不可用");
        file = new AtomicFile(new File(dir, "vehicle-account.bin"));
    }

    synchronized String read() throws IOException {
        try {
            byte[] record = readRecord();
            if (record == null) return null;
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(TAG_BYTES * 8, record, 1, IV_BYTES));
            cipher.updateAAD(AAD);
            byte[] plain = cipher.doFinal(record, 1 + IV_BYTES, record.length - 1 - IV_BYTES);
            try { return new String(plain, StandardCharsets.UTF_8); }
            finally { Arrays.fill(plain, (byte) 0); }
        } catch (GeneralSecurityException | IOException | RuntimeException error) {
            throw new IOException("车机登录信息无法读取，请退出后重新登录");
        }
    }

    private byte[] readRecord() throws IOException {
        // openRead restores an interrupted write's backup on older Android versions.
        try (FileInputStream input = file.openRead()) {
            long size = input.getChannel().size();
            if (size <= OVERHEAD || size > LIMIT) throw new IOException();
            byte[] record = new byte[(int) size];
            new DataInputStream(input).readFully(record);
            if (record[0] != 1 || input.read() != -1) throw new IOException();
            return record;
        } catch (FileNotFoundException missing) {
            if (hasRecord()) throw missing;
            return null;
        }
    }

    synchronized void write(String json) throws IOException {
        if (json == null || json.isEmpty() || json.length() > LIMIT - OVERHEAD)
            throw new IOException("车机登录信息长度异常");
        byte[] plain = json.getBytes(StandardCharsets.UTF_8);
        try {
            if (plain.length > LIMIT - OVERHEAD) throw new IOException();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(true)); // Keystore generates a fresh IV.
            cipher.updateAAD(AAD);
            byte[] iv = cipher.getIV();
            if (iv.length != IV_BYTES) throw new IOException();
            byte[] record = new byte[plain.length + OVERHEAD];
            record[0] = 1;
            System.arraycopy(iv, 0, record, 1, IV_BYTES);
            if (cipher.doFinal(plain, 0, plain.length, record, 1 + IV_BYTES) != plain.length + TAG_BYTES)
                throw new IOException();
            FileOutputStream out = file.startWrite();
            try {
                out.write(record);
                file.finishWrite(out);
            } catch (IOException | RuntimeException error) {
                file.failWrite(out);
                throw error;
            }
            if (!Arrays.equals(record, readRecord())) throw new IOException();
        } catch (GeneralSecurityException | IOException | RuntimeException error) {
            throw new IOException("无法安全保存登录信息，请检查车机存储");
        } finally { Arrays.fill(plain, (byte) 0); }
    }

    synchronized void clear() throws IOException {
        // Never require a successful decryption to sign out.
        try {
            try {
                KeyStore store = keyStore();
                if (store.containsAlias(ALIAS)) store.deleteEntry(ALIAS);
            } finally { file.delete(); }
            if (hasRecord()) throw new IOException();
        } catch (GeneralSecurityException | IOException | RuntimeException error) {
            throw new IOException("未能完全清除车机登录信息，请重试");
        }
    }

    private boolean hasRecord() {
        File base = file.getBaseFile();
        return base.exists() || new File(base.getPath() + ".bak").exists();
    }

    private static KeyStore keyStore() throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        return store;
    }

    private static SecretKey key(boolean create) throws GeneralSecurityException, IOException {
        Key existing = keyStore().getKey(ALIAS, null);
        if (existing instanceof SecretKey) return (SecretKey) existing;
        if (!create) throw new IOException();
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build());
        return generator.generateKey();
    }
}
