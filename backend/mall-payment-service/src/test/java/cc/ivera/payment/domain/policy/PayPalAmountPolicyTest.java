package cc.ivera.payment.domain.policy;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PayPalAmountPolicyTest {

    @Test
    void minorAndDecimalConversionsPreservePrecisionAndRejectNonPositive() {
        assertEquals("0.01", PayPalAmountPolicy.minorToDecimal(1));
        assertEquals("19.90", PayPalAmountPolicy.minorToDecimal(1990));
        assertEquals(1990, PayPalAmountPolicy.decimalToMinor("19.90"));
        assertEquals(1, PayPalAmountPolicy.decimalToMinor("0.01"));
        assertThrows(IllegalArgumentException.class, () -> PayPalAmountPolicy.minorToDecimal(0));
        assertThrows(IllegalArgumentException.class, () -> PayPalAmountPolicy.decimalToMinor("0.00"));
    }

    @Test
    void extractOrderIdFromApproveUrlParsesTokenParameter() {
        assertEquals("5O190127TN364715T",
            PayPalAmountPolicy.extractOrderIdFromApproveUrl("https://www.sandbox.paypal.com/checkoutnow?token=5O190127TN364715T&foo=bar"));
        assertEquals("ORDER123",
            PayPalAmountPolicy.extractOrderIdFromApproveUrl("https://www.paypal.com/checkoutnow?token=ORDER123"));
        assertNull(PayPalAmountPolicy.extractOrderIdFromApproveUrl("https://www.paypal.com/checkoutnow"));
        assertNull(PayPalAmountPolicy.extractOrderIdFromApproveUrl(null));
    }
}
