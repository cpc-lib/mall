package cc.ivera.order.application;

import cc.ivera.order.application.dto.CreateSeckillActivityRequest;
import cc.ivera.order.application.dto.SeckillOrderRequest;
import cc.ivera.order.application.vo.OrderDetailVO;
import cc.ivera.order.application.vo.SeckillOrderAcceptedVO;
import cc.ivera.order.application.vo.SeckillOrderResultVO;
import cc.ivera.order.domain.model.SeckillActivity;
import cc.ivera.shared.web.PageVO;

import java.util.List;

/**
 * 秒杀活动应用服务：活动管理、高并发防超卖抢购下单与未支付关单配额补偿。
 */
public interface SeckillService {

    SeckillActivity createActivity(CreateSeckillActivityRequest request);

    PageVO<SeckillActivity> listActivitiesAdmin(String status, int page, int size);

    void updateActivityStatus(Long id, String status);

    SeckillActivity addActivityStock(Long id, int delta);

    List<SeckillActivity> listEnabledActivities();

    SeckillOrderAcceptedVO placeSeckillOrder(Long userId, Long activityId, SeckillOrderRequest request);

    /**
     * 秒杀建单核心：调用方需先完成 Redis 预扣（异步入口由请求线程预扣，消费者直接调用）。
     */
    OrderDetailVO doCreateSeckillOrder(Long userId, Long activityId, SeckillOrderRequest request);

    SeckillOrderResultVO queryOrderResult(Long userId, String requestId);

    void restoreQuotaOnOrderClose(String orderNo);
}
