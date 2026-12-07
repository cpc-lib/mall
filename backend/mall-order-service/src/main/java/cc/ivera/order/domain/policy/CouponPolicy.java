package cc.ivera.order.domain.policy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 优惠券纯领域策略：门槛校验、满减/折扣金额计算、以及多商品订单行按比例分摊（尾差归最后一行，保证退款上限精确）。
 */
public final class CouponPolicy {

    public static final String TYPE_FULL_REDUCTION = "FULL_REDUCTION";
    public static final String TYPE_DISCOUNT = "DISCOUNT";
    public static final String SCOPE_ALL = "ALL";
    public static final String SCOPE_PRODUCT = "PRODUCT";
    public static final String SCOPE_CATEGORY = "CATEGORY";

    private CouponPolicy() {
    }

    /**
     * 计算优惠券抵扣金额（分）。
     * <ul>
     *   <li>未达门槛返回 0</li>
     *   <li>FULL_REDUCTION：直接抵扣 discountAmount</li>
     *   <li>DISCOUNT：按 {@code orderAmount - floor(orderAmount * discountRate / 100)} 抵扣，受 maxDiscountAmount 封顶</li>
     *   <li>最终抵扣上限为 {@code orderAmount - 1}，保证实付金额至少 1 分（¥0.01）</li>
     * </ul>
     */
    public static int calculateDiscount(String couponType,
                                        int orderAmount,
                                        int minOrderAmount,
                                        Integer discountAmount,
                                        Integer discountRate,
                                        Integer maxDiscountAmount) {
        if (orderAmount <= 1 || orderAmount < Math.max(0, minOrderAmount)) {
            return 0;
        }
        int rawDiscount;
        if (TYPE_FULL_REDUCTION.equals(couponType)) {
            rawDiscount = discountAmount == null ? 0 : Math.max(0, discountAmount);
        } else if (TYPE_DISCOUNT.equals(couponType)) {
            int rate = discountRate == null ? 100 : discountRate;
            if (rate <= 0 || rate >= 100) {
                return 0;
            }
            long payAfterRate = ((long) orderAmount * rate) / 100L;
            rawDiscount = (int) Math.max(0L, orderAmount - payAfterRate);
            if (maxDiscountAmount != null && maxDiscountAmount > 0) {
                rawDiscount = Math.min(rawDiscount, maxDiscountAmount);
            }
        } else {
            return 0;
        }
        return Math.min(rawDiscount, orderAmount - 1);
    }

    /**
     * 将整单优惠按各订单行原价占比分摊到每一行（尾差归最后一行），确保：
     * {@code sum(result) == clampedDiscount} 且每行 {@code discount <= itemTotal}。
     */
    public static List<Integer> allocateDiscountAcrossItems(List<Integer> itemTotals, int totalDiscount) {
        if (itemTotals == null || itemTotals.isEmpty()) {
            return Collections.emptyList();
        }
        long sum = 0L;
        for (Integer t : itemTotals) {
            sum += Math.max(0, t == null ? 0 : t);
        }
        if (sum <= 0L || totalDiscount <= 0) {
            return Collections.nCopies(itemTotals.size(), 0);
        }
        int remaining = (int) Math.min(totalDiscount, sum);
        List<Integer> allocated = new ArrayList<>(itemTotals.size());
        for (int i = 0; i < itemTotals.size(); i++) {
            int itemTotal = Math.max(0, itemTotals.get(i) == null ? 0 : itemTotals.get(i));
            int share;
            if (i == itemTotals.size() - 1) {
                share = Math.min(remaining, itemTotal);
            } else {
                share = (int) Math.min((long) totalDiscount * itemTotal / sum, Math.min(remaining, itemTotal));
            }
            allocated.add(share);
            remaining -= share;
        }
        // 若最后一行因单行上限未能吸纳全部尾差，回填到尚有余量的行
        for (int i = itemTotals.size() - 1; i >= 0 && remaining > 0; i--) {
            int itemTotal = Math.max(0, itemTotals.get(i) == null ? 0 : itemTotals.get(i));
            int headroom = itemTotal - allocated.get(i);
            if (headroom > 0) {
                int add = Math.min(headroom, remaining);
                allocated.set(i, allocated.get(i) + add);
                remaining -= add;
            }
        }
        return allocated;
    }

    /**
     * 判断某个订单行（productId / spuId）是否满足优惠券适用范围。
     */
    public static boolean isItemEligible(String scopeType, String scopeIds, Long productId, Long spuId) {
        return isItemEligible(scopeType, scopeIds, productId, spuId, null);
    }

    /**
     * 判断某个订单行是否满足优惠券适用范围。
     * <p>CATEGORY 按品类名称（{@code scopeIds} 中的名称列表）匹配订单行；未提供品类名称时不命中。</p>
     */
    public static boolean isItemEligible(String scopeType, String scopeIds, Long productId, Long spuId,
                                         String categoryName) {
        if (scopeType == null || scopeType.isBlank() || SCOPE_ALL.equalsIgnoreCase(scopeType.trim())) {
            return true;
        }
        String normalizedScopeType = scopeType.trim();
        if (SCOPE_CATEGORY.equalsIgnoreCase(normalizedScopeType)) {
            if (scopeIds == null || scopeIds.isBlank() || categoryName == null || categoryName.isBlank()) {
                return false;
            }
            String targetCategory = categoryName.trim();
            for (String token : scopeIds.split(",")) {
                String trimmed = token.trim();
                if (!trimmed.isEmpty() && trimmed.equalsIgnoreCase(targetCategory)) {
                    return true;
                }
            }
            return false;
        }
        if (!SCOPE_PRODUCT.equalsIgnoreCase(normalizedScopeType)) {
            return false;
        }
        if (scopeIds == null || scopeIds.isBlank()) {
            return false;
        }
        for (String token : scopeIds.split(",")) {
            String trimmed = token.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                long id = Long.parseLong(trimmed);
                if ((productId != null && productId == id) || (spuId != null && spuId == id)) {
                    return true;
                }
            } catch (NumberFormatException ignored) {
                // ignore malformed tokens
            }
        }
        return false;
    }

    /**
     * 仅在适用商品行范围内按比例分摊优惠（非适用行固定分摊 0），尾差归最后一个适用行。
     */
    public static List<Integer> allocateDiscountAcrossEligibleItems(List<Integer> itemTotals,
                                                                    List<Boolean> eligibleFlags,
                                                                    int totalDiscount) {
        if (itemTotals == null || itemTotals.isEmpty()) {
            return Collections.emptyList();
        }
        List<Integer> eligibleTotals = new ArrayList<>();
        List<Integer> eligibleIndices = new ArrayList<>();
        for (int i = 0; i < itemTotals.size(); i++) {
            boolean ok = eligibleFlags == null || i >= eligibleFlags.size() || Boolean.TRUE.equals(eligibleFlags.get(i));
            if (ok) {
                eligibleTotals.add(itemTotals.get(i));
                eligibleIndices.add(i);
            }
        }
        List<Integer> result = new ArrayList<>(Collections.nCopies(itemTotals.size(), 0));
        if (eligibleTotals.isEmpty() || totalDiscount <= 0) {
            return result;
        }
        List<Integer> eligibleAllocated = allocateDiscountAcrossItems(eligibleTotals, totalDiscount);
        for (int j = 0; j < eligibleIndices.size(); j++) {
            result.set(eligibleIndices.get(j), eligibleAllocated.get(j));
        }
        return result;
    }
}
