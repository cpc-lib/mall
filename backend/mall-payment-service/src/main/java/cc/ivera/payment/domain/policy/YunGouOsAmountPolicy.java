package cc.ivera.payment.domain.policy;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 平台金额（分）与 YunGouOS 金额（元字符串）精确换算策略（严禁浮点运算）。
 */
public final class YunGouOsAmountPolicy {

    private YunGouOsAmountPolicy() {
    }

    /**
     * 分（正整数）→ 元字符串（固定 2 位小数，如 1 → "0.01"）。
     */
    public static String fenToYuan(Integer fen) {
        if (fen == null || fen <= 0) {
            throw new IllegalArgumentException("支付/退款金额必须大于0分");
        }
        return BigDecimal.valueOf(fen)
            .movePointLeft(2)
            .setScale(2, RoundingMode.UNNECESSARY)
            .toPlainString();
    }

    /**
     * 元字符串 → 分（正整数，拒绝超过 2 位小数或非正数）。
     */
    public static int yuanToFen(String yuan) {
        if (yuan == null || yuan.isBlank()) {
            throw new IllegalArgumentException("金额字符串不能为空");
        }
        BigDecimal bd;
        try {
            bd = new BigDecimal(yuan.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("非法金额格式：" + yuan, e);
        }
        if (bd.signum() <= 0) {
            throw new IllegalArgumentException("金额必须大于0：" + yuan);
        }
        try {
            return bd.movePointRight(2).intValueExact();
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("金额精度超过分或溢出：" + yuan, e);
        }
    }
}
