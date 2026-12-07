package cc.ivera.order.domain.policy;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 销售统计纯领域策略：统一成交率、退单率、坏单率、净收入、客单价与连续月份序列口径。
 */
public final class SalesStatsPolicy {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal ZERO_RATE = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
    private static final DateTimeFormatter MONTH_FMT = DateTimeFormatter.ofPattern("yyyy-MM");
    private static final int MIN_MONTHS = 1;
    private static final int MAX_MONTHS = 24;

    private SalesStatsPolicy() {
    }

    /**
     * 计算百分比（0.00 ~ 100.00，保留 2 位小数，分母 &lt;= 0 返回 0.00）。
     */
    public static BigDecimal calcRate(long numerator, long denominator) {
        if (denominator <= 0L || numerator <= 0L) {
            return ZERO_RATE;
        }
        return BigDecimal.valueOf(numerator)
            .multiply(HUNDRED)
            .divide(BigDecimal.valueOf(denominator), 2, RoundingMode.HALF_UP);
    }

    /**
     * 坏单数 = 未支付关单数 + 全额退款关闭单数。
     */
    public static long calcBadOrderCount(long unpaidClosedOrderCount, long fullRefundedOrderCount) {
        return Math.max(0L, unpaidClosedOrderCount) + Math.max(0L, fullRefundedOrderCount);
    }

    /**
     * 净收入 = 成交总额 - 已退款金额（下限为 0，避免异常数据产生负净收入）。
     */
    public static long calcNetRevenue(long grossRevenueAmount, long refundedAmount) {
        return Math.max(0L, grossRevenueAmount - refundedAmount);
    }

    /**
     * 笔均成交额 / 客单价（分，四舍五入，分母 &lt;= 0 返回 0）。
     */
    public static long calcAvgOrderAmount(long grossRevenueAmount, long paidOrderCount) {
        if (paidOrderCount <= 0L || grossRevenueAmount <= 0L) {
            return 0L;
        }
        return BigDecimal.valueOf(grossRevenueAmount)
            .divide(BigDecimal.valueOf(paidOrderCount), 0, RoundingMode.HALF_UP)
            .longValue();
    }

    /**
     * 限制月度趋势窗口在 [1, 24] 月范围内。
     */
    public static int normalizeMonths(Integer months, int defaultMonths) {
        int value = months == null ? defaultMonths : months;
        if (value < MIN_MONTHS) {
            return MIN_MONTHS;
        }
        return Math.min(value, MAX_MONTHS);
    }

    /**
     * 生成以 endMonth 结尾的连续 months 个自然月（YYYY-MM，升序）。
     */
    public static List<String> buildContinuousMonthKeys(YearMonth endMonth, int months) {
        int count = normalizeMonths(months, 12);
        YearMonth startMonth = endMonth.minusMonths(count - 1L);
        List<String> result = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            result.add(startMonth.plusMonths(i).format(MONTH_FMT));
        }
        return result;
    }
}
