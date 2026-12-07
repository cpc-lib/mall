package cc.ivera.order.domain.policy;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SalesStatsPolicyTest {

    @Test
    void calcRateHandlesZeroAndRounding() {
        assertEquals(new BigDecimal("0.00"), SalesStatsPolicy.calcRate(0, 0));
        assertEquals(new BigDecimal("0.00"), SalesStatsPolicy.calcRate(5, 0));
        assertEquals(new BigDecimal("0.00"), SalesStatsPolicy.calcRate(-1, 10));
        assertEquals(new BigDecimal("66.67"), SalesStatsPolicy.calcRate(2, 3));
        assertEquals(new BigDecimal("100.00"), SalesStatsPolicy.calcRate(10, 10));
    }

    @Test
    void calcBadOrderCountAndNetRevenueFloorAtZero() {
        assertEquals(7L, SalesStatsPolicy.calcBadOrderCount(4, 3));
        assertEquals(3L, SalesStatsPolicy.calcBadOrderCount(-2, 3));
        assertEquals(8500L, SalesStatsPolicy.calcNetRevenue(10000, 1500));
        assertEquals(0L, SalesStatsPolicy.calcNetRevenue(1000, 1500));
    }

    @Test
    void calcAvgOrderAmountRoundsHalfUpAndHandlesZero() {
        assertEquals(0L, SalesStatsPolicy.calcAvgOrderAmount(5000, 0));
        assertEquals(3333L, SalesStatsPolicy.calcAvgOrderAmount(10000, 3));
        assertEquals(3334L, SalesStatsPolicy.calcAvgOrderAmount(10001, 3));
    }

    @Test
    void buildContinuousMonthKeysClampsWindowAndGeneratesAscendingMonths() {
        assertEquals(1, SalesStatsPolicy.normalizeMonths(0, 12));
        assertEquals(24, SalesStatsPolicy.normalizeMonths(36, 12));
        assertEquals(12, SalesStatsPolicy.normalizeMonths(null, 12));

        List<String> keys = SalesStatsPolicy.buildContinuousMonthKeys(YearMonth.of(2026, 3), 4);
        assertEquals(List.of("2025-12", "2026-01", "2026-02", "2026-03"), keys);
    }
}
