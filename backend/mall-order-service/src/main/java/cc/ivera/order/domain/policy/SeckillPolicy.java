package cc.ivera.order.domain.policy;

import java.util.Date;

/**
 * 秒杀活动纯领域策略：活动状态与时间窗校验、每人限购校验、秒杀价计算。
 */
public final class SeckillPolicy {

    private SeckillPolicy() {
    }

    /**
     * 校验活动是否处于可抢购状态：ENABLED 且 startTime <= now <= endTime。
     *
     * @return null 表示校验通过；非 null 为拒绝原因
     */
    public static String checkActivityWindow(String status, Date startTime, Date endTime, Date now) {
        if (!"ENABLED".equals(status)) {
            return "秒杀活动未开启或已下架";
        }
        if (startTime != null && now.before(startTime)) {
            return "秒杀活动尚未开始";
        }
        if (endTime != null && now.after(endTime)) {
            return "秒杀活动已结束";
        }
        return null;
    }

    /**
     * 校验购买数量、限购额度与活动剩余库存。
     *
     * @return null 表示校验通过；非 null 为拒绝原因
     */
    public static String checkPurchaseQuota(int alreadyBought, int requestedQty, int perUserLimit, int availableStock) {
        if (requestedQty <= 0) {
            return "抢购数量必须大于 0";
        }
        if (perUserLimit > 0 && alreadyBought + requestedQty > perUserLimit) {
            return "超过每人限购上限（限购 " + perUserLimit + " 件）";
        }
        if (availableStock < requestedQty) {
            return "秒杀库存不足，已抢光";
        }
        return null;
    }

    /**
     * 计算秒杀应付总价（分）。
     */
    public static int calculateSeckillPayAmount(int seckillPrice, int quantity) {
        if (seckillPrice <= 0 || quantity <= 0) {
            throw new IllegalArgumentException("秒杀价与数量必须大于 0");
        }
        return Math.multiplyExact(seckillPrice, quantity);
    }
}
