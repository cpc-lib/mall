package cc.ivera.shared.domain.policy;

import java.util.Locale;
import java.util.Set;

/**
 * 多币种标准化纯领域策略（ISO 4217）。
 */
public final class CurrencyPolicy {

    public static final String DEFAULT_CURRENCY = "CNY";
    private static final Set<String> SUPPORTED = Set.of("CNY", "USD", "EUR", "GBP", "HKD", "JPY", "SGD", "AUD", "CAD");

    private CurrencyPolicy() {
    }

    /**
     * 规范化币种编码为大写 ISO 4217；空值返回默认 CNY；不支持的编码抛出 IllegalArgumentException。
     */
    public static String normalize(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_CURRENCY;
        }
        String code = raw.trim().toUpperCase(Locale.ROOT);
        if (!SUPPORTED.contains(code)) {
            throw new IllegalArgumentException("不支持的结算币种：" + code);
        }
        return code;
    }

    /**
     * 按支付渠道与配置推导订单默认结算币种。
     */
    public static String resolveForChannel(String channelCode, String configuredCurrency) {
        if (configuredCurrency != null && !configuredCurrency.isBlank()) {
            return normalize(configuredCurrency);
        }
        if ("PAYPAL".equalsIgnoreCase(channelCode)) {
            return "USD";
        }
        return DEFAULT_CURRENCY;
    }
}
