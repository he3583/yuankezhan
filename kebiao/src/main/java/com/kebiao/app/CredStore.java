package com.kebiao.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * 账号密码本地持久化。
 * 密钥由 Android Keystore 生成并保管（不出安全区），密文 AES/GCM 存在私有 SharedPreferences 里，
 * 只有本 App 能解密；换机/清数据即失效。Keystore 不可用时降级为明文存（极少数老旧机型）。
 */
public final class CredStore {

    private static final String PREF = "kb_cred";
    private static final String K_SID = "sid";
    private static final String K_PWD = "pwd";
    private static final String ALIAS = "kebiao_cred_key";
    private static final String TAG = "v1:";

    private CredStore() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    /** 登录成功后保存（覆盖旧值） */
    public static void save(Context c, String sid, String pwd) {
        try {
            sp(c).edit()
                    .putString(K_SID, enc(sid == null ? "" : sid))
                    .putString(K_PWD, enc(pwd == null ? "" : pwd))
                    .apply();
        } catch (Throwable ignored) {
            // 加密失败就退化为明文，保证自动重登可用
            try {
                sp(c).edit()
                        .putString(K_SID, sid == null ? "" : sid)
                        .putString(K_PWD, pwd == null ? "" : pwd)
                        .apply();
            } catch (Throwable ignored2) {
            }
        }
    }

    public static String sid(Context c) {
        return read(c, K_SID);
    }

    public static String pwd(Context c) {
        return read(c, K_PWD);
    }

    public static boolean has(Context c) {
        return !sid(c).isEmpty() && !pwd(c).isEmpty();
    }

    /** 主动退出登录时清掉，避免下一个用这台手机的人直接进课表 */
    public static void clear(Context c) {
        try {
            sp(c).edit().remove(K_SID).remove(K_PWD).apply();
        } catch (Throwable ignored) {
        }
    }

    private static String read(Context c, String key) {
        String raw;
        try {
            raw = sp(c).getString(key, "");
        } catch (Throwable t) {
            return "";
        }
        if (raw == null || raw.isEmpty()) return "";
        try {
            return dec(raw);
        } catch (Throwable t) {
            return "";
        }
    }

    private static SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(ALIAS)) {
            KeyStore.Entry e = ks.getEntry(ALIAS, null);
            if (e instanceof KeyStore.SecretKeyEntry) {
                return ((KeyStore.SecretKeyEntry) e).getSecretKey();
            }
        }
        KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        kg.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return kg.generateKey();
    }

    private static String enc(String plain) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key());
        byte[] iv = c.getIV();
        byte[] ct = c.doFinal(plain.getBytes("UTF-8"));
        byte[] out = new byte[iv.length + ct.length];
        System.arraycopy(iv, 0, out, 0, iv.length);
        System.arraycopy(ct, 0, out, iv.length, ct.length);
        return TAG + Base64.encodeToString(out, Base64.NO_WRAP);
    }

    private static String dec(String s) throws Exception {
        if (!s.startsWith(TAG)) return s; // 兼容历史明文
        byte[] all = Base64.decode(s.substring(TAG.length()), Base64.NO_WRAP);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, all, 0, 12));
        return new String(c.doFinal(all, 12, all.length - 12), "UTF-8");
    }
}
