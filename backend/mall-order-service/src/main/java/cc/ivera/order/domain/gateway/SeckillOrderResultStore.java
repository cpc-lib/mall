package cc.ivera.order.domain.gateway;

import cc.ivera.order.domain.model.SeckillOrderResult;

/**
 * 秒杀异步下单结果存储端口：请求线程写 QUEUED，消费者回写终态，前端按 requestId 轮询。
 */
public interface SeckillOrderResultStore {

    void markQueued(String requestId, Long userId);

    void markSuccess(String requestId, Long userId, String orderNo);

    void markFailed(String requestId, Long userId, String reason);

    /** 不存在或已过期返回 null */
    SeckillOrderResult get(String requestId);
}
