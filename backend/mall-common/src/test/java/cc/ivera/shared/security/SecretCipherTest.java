package cc.ivera.shared.security;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SecretCipherTest {

    @Test
    void encryptAndDecryptRoundTripWithRandomIvAndIdempotency() {
        SecretCipher cipher = new SecretCipher("prod-master-key-2026");
        String raw = "sk_live_51NxSecretValue";

        String enc1 = cipher.encrypt(raw);
        String enc2 = cipher.encrypt(raw);

        assertTrue(enc1.startsWith(SecretCipher.PREFIX_V1));
        assertNotEquals(enc1, enc2); // 随机 IV 保证密文不可预测
        assertEquals(raw, cipher.decrypt(enc1));
        assertEquals(raw, cipher.decrypt(enc2));
        // 幂等：已加密串不重复加密
        assertEquals(enc1, cipher.encrypt(enc1));
    }

    @Test
    void decryptPreservesLegacyPlaintextAndDetectsTampering() {
        SecretCipher cipher = new SecretCipher("prod-master-key-2026");
        // 历史明文无缝兼容
        assertEquals("legacy-plain-key", cipher.decrypt("legacy-plain-key"));

        // 密钥不匹配或密文篡改时抛出异常
        String enc = cipher.encrypt("whsec_secret");
        SecretCipher wrongCipher = new SecretCipher("wrong-master-key");
        assertThrows(IllegalStateException.class, () -> wrongCipher.decrypt(enc));
    }
}
