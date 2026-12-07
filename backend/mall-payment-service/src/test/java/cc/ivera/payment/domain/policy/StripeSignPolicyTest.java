package cc.ivera.payment.domain.policy;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StripeSignPolicyTest {

    @Test
    void verifyWebhookSignatureAcceptsValidSignatureAndRejectsTamperedOrExpired() {
        String secret = "whsec_test_secret_123456";
        String payload = "{\"id\":\"evt_1\",\"type\":\"checkout.session.completed\"}";
        long now = 1_700_000_000L;
        String sig = StripeSignPolicy.computeSignature(now, payload, secret);
        String header = "t=" + now + ",v1=" + sig;

        assertTrue(StripeSignPolicy.verifyWebhookSignature(payload, header, secret, now + 60, 300));
        // 篡改 payload
        assertFalse(StripeSignPolicy.verifyWebhookSignature(payload + " ", header, secret, now + 60, 300));
        // 超出重放时间窗
        assertFalse(StripeSignPolicy.verifyWebhookSignature(payload, header, secret, now + 301, 300));
        // 缺失或非法签名头
        assertFalse(StripeSignPolicy.verifyWebhookSignature(payload, "t=abc,v1=" + sig, secret, now, 300));
        assertFalse(StripeSignPolicy.verifyWebhookSignature(payload, null, secret, now, 300));
    }

    @Test
    void extractSessionIdFromUrlParsesStripeCheckoutSessionId() {
        assertEquals("cs_test_a1B2c3_XYZ",
            StripeSignPolicy.extractSessionIdFromUrl("https://checkout.stripe.com/c/pay/cs_test_a1B2c3_XYZ#fidkd"));
        assertNull(StripeSignPolicy.extractSessionIdFromUrl("https://example.com/pay/other"));
        assertNull(StripeSignPolicy.extractSessionIdFromUrl(null));
    }
}
