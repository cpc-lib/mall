package cc.ivera.shared.security;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 支付凭据落库加密器（AES-256-GCM 认证加密）：
 * <ul>
 *   <li>密文格式：{@code ENC:v1:<base64(12B_IV || ciphertext || 16B_GCM_TAG)>}</li>
 *   <li>幂等加密：已带 {@code ENC:v1:} 前缀的值直接原样返回，避免双重加密</li>
 *   <li>平滑兼容：解密时若未带 {@code ENC:v1:} 前缀（历史明文存量行）直接原样返回，支持无感迁移</li>
 * </ul>
 */
public final class SecretCipher {

    public static final String PREFIX_V1 = "ENC:v1:";
    private static final String AES_GCM = "AES/GCM/NoPadding";
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec keySpec;
    private final SecureRandom secureRandom = new SecureRandom();

    public SecretCipher(String masterKey) {
        if (masterKey == null || masterKey.isBlank()) {
            this.keySpec = null;
        } else {
            this.keySpec = new SecretKeySpec(sha256(masterKey.trim()), "AES");
        }
    }

    public boolean isEnabled() {
        return keySpec != null;
    }

    public String encrypt(String plaintext) {
        if (plaintext == null || plaintext.isBlank() || keySpec == null) {
            return plaintext;
        }
        if (plaintext.startsWith(PREFIX_V1)) {
            return plaintext;
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            secureRandom.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(AES_GCM);
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] combined = new byte[IV_LENGTH + encrypted.length];
            System.arraycopy(iv, 0, combined, 0, IV_LENGTH);
            System.arraycopy(encrypted, 0, combined, IV_LENGTH, encrypted.length);
            return PREFIX_V1 + Base64.getEncoder().encodeToString(combined);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("凭据加密失败", e);
        }
    }

    public String decrypt(String value) {
        if (value == null || value.isBlank() || !value.startsWith(PREFIX_V1)) {
            return value;
        }
        if (keySpec == null) {
            throw new IllegalStateException("检测到加密凭据但未配置主密钥 mall.crypto.secret-key");
        }
        try {
            byte[] combined = Base64.getDecoder().decode(value.substring(PREFIX_V1.length()));
            if (combined.length <= IV_LENGTH) {
                throw new IllegalArgumentException("密文长度非法");
            }
            byte[] iv = new byte[IV_LENGTH];
            byte[] cipherBytes = new byte[combined.length - IV_LENGTH];
            System.arraycopy(combined, 0, iv, 0, IV_LENGTH);
            System.arraycopy(combined, IV_LENGTH, cipherBytes, 0, cipherBytes.length);

            Cipher cipher = Cipher.getInstance(AES_GCM);
            cipher.init(Cipher.DECRYPT_MODE, keySpec, new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(cipherBytes), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("凭据解密失败（主密钥不匹配或密文被篡改）", e);
        }
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
