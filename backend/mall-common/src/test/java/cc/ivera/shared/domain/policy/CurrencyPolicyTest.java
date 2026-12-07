package cc.ivera.shared.domain.policy;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CurrencyPolicyTest {

    @Test
    void normalizeDefaultsBlankToCnyAndRejectsUnsupported() {
        assertEquals("CNY", CurrencyPolicy.normalize(null));
        assertEquals("CNY", CurrencyPolicy.normalize("   "));
        assertThrows(IllegalArgumentException.class, () -> CurrencyPolicy.normalize("XYZ"));
    }

    @Test
    void normalizeUppercasesSupportedIsoCodes() {
        assertEquals("USD", CurrencyPolicy.normalize("usd"));
        assertEquals("EUR", CurrencyPolicy.normalize(" eur "));
        assertEquals("GBP", CurrencyPolicy.normalize("gbp"));
        assertEquals("JPY", CurrencyPolicy.normalize("JPY"));
        assertEquals("HKD", CurrencyPolicy.normalize("hkd"));
        assertEquals("SGD", CurrencyPolicy.normalize("sgd"));
    }

    @Test
    void resolveForChannelPrefersConfiguredCurrencyOtherwiseChannelDefault() {
        assertEquals("EUR", CurrencyPolicy.resolveForChannel("STRIPE", "eur"));
        assertEquals("USD", CurrencyPolicy.resolveForChannel("PAYPAL", null));
        assertEquals("USD", CurrencyPolicy.resolveForChannel("PAYPAL", ""));
        assertEquals("CNY", CurrencyPolicy.resolveForChannel("STRIPE", null));
        assertEquals("CNY", CurrencyPolicy.resolveForChannel("WXPAY", null));
    }
}
