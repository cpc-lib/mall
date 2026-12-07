package cc.ivera.payment.domain.policy;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * PayPal 金额换算与订单号提取纯领域策略。
 */
public final class PayPalAmountPolicy {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private PayPalAmountPolicy() {
    }

    /**
     * 整数最小货币单位（分/美分）转为 PayPal 2 位小数金额串（如 1990 -> "19.90"）。
     */
    public static String minorToDecimal(long minorAmount) {
        if (minorAmount <= 0L) {
            throw new IllegalArgumentException("支付金额必须大于 0");
        }
        return BigDecimal.valueOf(minorAmount)
            .divide(HUNDRED, 2, RoundingMode.HALF_UP)
            .toPlainString();
    }

    /**
     * PayPal 金额串（如 "19.90"）转为整数最小货币单位（1990）。
     */
    public static int decimalToMinor(String decimalStr) {
        if (decimalStr == null || decimalStr.isBlank()) {
            throw new IllegalArgumentException("PayPal 金额不能为空");
        }
        BigDecimal bd = new BigDecimal(decimalStr.trim());
        if (bd.signum() <= 0) {
            throw new IllegalArgumentException("PayPal 金额必须大于 0");
        }
        return bd.multiply(HUNDRED).setScale(0, RoundingMode.HALF_UP).intValueExact();
    }

    /**
     * 从 PayPal 审批链接（如 https://www.sandbox.paypal.com/checkoutnow?token=5O190127TN364715T）中提取 token（PayPal Order ID）。
     */
    public static String extractOrderIdFromApproveUrl(String approveUrl) {
        if (approveUrl == null || approveUrl.isBlank()) {
            return null;
        }
        int idx = approveUrl.indexOf("token=");
        if (idx < 0) {
            return null;
        }
        int start = idx + 6;
        int end = approveUrl.indexOf('&', start);
        String token = end < 0 ? approveUrl.substring(start) : approveUrl.substring(start, end);
        return token.isBlank() ? null : token.trim();
    }
}
