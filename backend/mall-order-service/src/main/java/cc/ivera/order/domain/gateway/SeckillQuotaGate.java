package cc.ivera.order.domain.gateway;

/**
 * 秒杀配额高速预扣门闩端口：在进入数据库事务前完成原子配额与每人限购预检。
 */
public interface SeckillQuotaGate {

    enum PreDeductResult {
        /** 预扣成功，允许进入下单链路 */
        OK,
        /** Redis 缓存尚未预热，需要回源 DB 初始化 */
        NOT_WARMED_UP,
        /** 秒杀库存已抢光 */
        OUT_OF_STOCK,
        /** 超过每人限购上限 */
        OVER_LIMIT,
        /** 缓存不可用，降级走 DB 分布式锁 + CAS */
        UNAVAILABLE
    }

    /** 预热/重置秒杀活动可用配额 */
    void warmUpStock(Long activityId, int availableStock);

    /** 原子执行限购校验 + 库存预扣 */
    PreDeductResult tryPreDeduct(Long activityId, Long userId, int qty, int perUserLimit);

    /** 失败回滚或未支付关单补偿：归还秒杀配额并回退用户已购计数 */
    void rollbackQuota(Long activityId, Long userId, int qty);
}
