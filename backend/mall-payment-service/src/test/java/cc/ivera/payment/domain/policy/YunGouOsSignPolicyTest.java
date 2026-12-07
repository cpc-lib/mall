package cc.ivera.payment.domain.policy;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YunGouOsSignPolicyTest {

    @Test
    void signAndVerifyShouldIgnoreBlankAndSignField() {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("out_trade_no", "PMO202612010001");
        params.put("total_fee", "0.01");
        params.put("mch_id", "1529637931");
        params.put("body", "测试商品");
        params.put("empty", "");
        params.put("nullVal", null);
        params.put("sign", "SHOULD_BE_IGNORED");

        String key = "TEST_SECRET_KEY_123456";
        String sign = YunGouOsSignPolicy.sign(params, key);

        assertEquals(32, sign.length());
        assertTrue(YunGouOsSignPolicy.verify(params, sign, key));
        assertTrue(YunGouOsSignPolicy.verify(params, sign.toLowerCase(), key));
        assertFalse(YunGouOsSignPolicy.verify(params, sign, "WRONG_KEY"));

        params.put("total_fee", "0.02");
        assertFalse(YunGouOsSignPolicy.verify(params, sign, key));
    }

    @Test
    void verifyPayNotifyShouldValidateOfficialFixedFields() {
        String key = "NOTIFY_KEY_ABC";
        Map<String, String> signFields = new LinkedHashMap<>();
        signFields.put("code", "1");
        signFields.put("orderNo", "YG10001");
        signFields.put("outTradeNo", "PMO202612010001");
        signFields.put("payNo", "4200001234567890");
        signFields.put("money", "12.34");
        signFields.put("mchId", "1529637931");
        String sign = YunGouOsSignPolicy.sign(signFields, key);

        Map<String, String> callback = new LinkedHashMap<>(signFields);
        callback.put("attach", "ORD202612010001");
        callback.put("payChannel", "wxpay");
        callback.put("sign", sign);

        assertTrue(YunGouOsSignPolicy.verifyPayNotify(callback, key));

        callback.put("money", "0.01");
        assertFalse(YunGouOsSignPolicy.verifyPayNotify(callback, key));
    }

    @Test
    void signShouldRejectBlankKey() {
        assertThrows(IllegalArgumentException.class, () -> YunGouOsSignPolicy.sign(Map.of("a", "1"), " "));
    }
}
