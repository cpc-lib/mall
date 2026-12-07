package cc.ivera.order.application;

import cc.ivera.order.application.dto.SeckillOrderCreateMessage;

/**
 * 秒杀异步建单消息投递端口。
 */
public interface SeckillOrderMessageService {

    String EXCHANGE = "seckill.order.exchange";
    String CREATE_ROUTING_KEY = "seckill.order.create";

    void sendCreateMessage(SeckillOrderCreateMessage message);
}
