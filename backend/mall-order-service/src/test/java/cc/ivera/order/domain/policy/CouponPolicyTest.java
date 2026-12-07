package cc.ivera.order.domain.policy;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CouponPolicyTest {

    @Test
    void fullReductionRespectsThresholdAndLeavesAtLeastOneFen() {
        // 未达门槛
        assertEquals(0, CouponPolicy.calculateDiscount(CouponPolicy.TYPE_FULL_REDUCTION, 4999, 5000, 1000, null, null));
        // 达到门槛正常满减
        assertEquals(1000, CouponPolicy.calculateDiscount(CouponPolicy.TYPE_FULL_REDUCTION, 5000, 5000, 1000, null, null));
        // 优惠大于订单金额时至少保留 1 分实付
        assertEquals(99, CouponPolicy.calculateDiscount(CouponPolicy.TYPE_FULL_REDUCTION, 100, 0, 500, null, null));
    }

    @Test
    void discountCouponAppliesRateAndMaxCap() {
        // 10000 分打 8.5 折 -> 优惠 1500 分
        assertEquals(1500, CouponPolicy.calculateDiscount(CouponPolicy.TYPE_DISCOUNT, 10000, 1000, null, 85, 5000));
        // 50000 分打 8.5 折 -> 理论 7500 分，封顶 5000 分
        assertEquals(5000, CouponPolicy.calculateDiscount(CouponPolicy.TYPE_DISCOUNT, 50000, 1000, null, 85, 5000));
    }

    @Test
    void allocateDiscountAcrossItemsPreservesExactSumWithTailOnLastItem() {
        List<Integer> allocated = CouponPolicy.allocateDiscountAcrossItems(List.of(1000, 1000, 1000), 100);
        assertEquals(List.of(33, 33, 34), allocated);
        assertEquals(100, allocated.stream().mapToInt(Integer::intValue).sum());
    }

    @Test
    void scopeEligibilityMatchesAllOrSpecifiedProductOrSpuIds() {
        assertTrue(CouponPolicy.isItemEligible("ALL", null, 101L, 10L));
        assertTrue(CouponPolicy.isItemEligible(null, null, 101L, 10L));
        assertTrue(CouponPolicy.isItemEligible("PRODUCT", "101, 202", 101L, 10L));
        assertTrue(CouponPolicy.isItemEligible("PRODUCT", "10, 20", 999L, 10L));
        assertFalse(CouponPolicy.isItemEligible("PRODUCT", "101, 202", 303L, 30L));
        assertFalse(CouponPolicy.isItemEligible("PRODUCT", "", 101L, 10L));
    }

    @Test
    void scopeEligibilityMatchesCategoryNames() {
        assertTrue(CouponPolicy.isItemEligible("CATEGORY", "手机, 电脑", 101L, 10L, "手机"));
        assertTrue(CouponPolicy.isItemEligible("CATEGORY", "手机,电脑", 101L, 10L, " 电脑 "));
        assertFalse(CouponPolicy.isItemEligible("CATEGORY", "手机,电脑", 101L, 10L, "平板"));
        assertFalse(CouponPolicy.isItemEligible("CATEGORY", "", 101L, 10L, "手机"));
        assertFalse(CouponPolicy.isItemEligible("CATEGORY", "手机", 101L, 10L, null));
        // 4 参数重载在无品类信息时不命中 CATEGORY
        assertFalse(CouponPolicy.isItemEligible("CATEGORY", "手机", 101L, 10L));
    }

    @Test
    void categoryScopeAllocatesDiscountOnlyToMatchingCategoryLines() {
        List<Integer> totals = List.of(2000, 3000, 2000);
        List<Boolean> flags = List.of("手机", "电脑", "手机").stream()
            .map(category -> CouponPolicy.isItemEligible("CATEGORY", "手机", null, null, category))
            .toList();
        assertEquals(List.of(true, false, true), flags);
        List<Integer> allocated = CouponPolicy.allocateDiscountAcrossEligibleItems(totals, flags, 101);
        assertEquals(List.of(50, 0, 51), allocated);
        assertEquals(101, allocated.stream().mapToInt(Integer::intValue).sum());
    }

    @Test
    void allocateDiscountAcrossEligibleItemsZerosIneligibleLines() {
        List<Integer> allocated = CouponPolicy.allocateDiscountAcrossEligibleItems(
            List.of(2000, 3000, 2000),
            List.of(true, false, true),
            101
        );
        assertEquals(List.of(50, 0, 51), allocated);
        assertEquals(101, allocated.stream().mapToInt(Integer::intValue).sum());
    }
}
