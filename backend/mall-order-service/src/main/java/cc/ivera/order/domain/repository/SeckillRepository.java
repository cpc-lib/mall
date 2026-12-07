package cc.ivera.order.domain.repository;

import cc.ivera.order.domain.model.SeckillActivity;
import cc.ivera.order.domain.model.SeckillOrder;

import java.util.List;

/**
 * 秒杀仓储端口：秒杀活动与用户限购记录。
 */
public interface SeckillRepository {

    void saveActivity(SeckillActivity activity);

    SeckillActivity findActivityById(Long id);

    List<SeckillActivity> listActivitiesPage(String status, int limit, long offset);

    long countActivities(String status);

    List<SeckillActivity> listEnabledActivities();

    int updateActivityStatus(Long id, String status);

    /** CAS 扣减秒杀配额：available_stock >= qty 且 status = ENABLED */
    int casDeductSeckillStock(Long activityId, int qty);

    /** 释放秒杀配额（未支付关单补偿） */
    int restoreSeckillStock(Long activityId, int qty);

    /** 管理员动态追加秒杀配额 */
    int addActivityStock(Long activityId, int delta);

    void saveSeckillOrder(SeckillOrder seckillOrder);

    SeckillOrder findSeckillOrderByOrderNo(String orderNo);

    int sumUserBoughtQty(Long activityId, Long userId);

    int markSeckillOrderCancelled(String orderNo);
}
