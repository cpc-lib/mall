package cc.ivera.shared.security;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class InternalAuthSignerTest {

    @Test
    void signAndVerifyAcceptsValidRequestAndRejectsTamperedOrExpired() {
        String secret = "internal-hmac-secret-2026";
        long now = 1_764_800_000L;
        String sig = InternalAuthSigner.sign(secret, "mall-order-service", now, "POST", "/internal/payment/checkout/stripe/ORD-1");

        assertTrue(InternalAuthSigner.verify(
            secret, "mall-order-service", String.valueOf(now), sig,
            "POST", "/internal/payment/checkout/stripe/ORD-1", now + 30, 60));

        // 篡改路径
        assertFalse(InternalAuthSigner.verify(
            secret, "mall-order-service", String.valueOf(now), sig,
            "POST", "/internal/payment/checkout/stripe/ORD-2", now + 30, 60));

        // 超出重放时间窗
        assertFalse(InternalAuthSigner.verify(
            secret, "mall-order-service", String.valueOf(now), sig,
            "POST", "/internal/payment/checkout/stripe/ORD-1", now + 61, 60));

        // 错误密钥
        assertFalse(InternalAuthSigner.verify(
            "wrong-secret", "mall-order-service", String.valueOf(now), sig,
            "POST", "/internal/payment/checkout/stripe/ORD-1", now, 60));
    }
}
