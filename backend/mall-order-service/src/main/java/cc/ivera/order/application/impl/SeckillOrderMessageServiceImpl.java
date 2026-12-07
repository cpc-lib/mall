package cc.ivera.order.application.impl;

import cc.ivera.order.application.SeckillOrderMessageService;
import cc.ivera.order.application.dto.SeckillOrderCreateMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Service;

@Service
@Slf4j
public class SeckillOrderMessageServiceImpl implements SeckillOrderMessageService {

    private final RabbitTemplate rabbitTemplate;

    public SeckillOrderMessageServiceImpl(RabbitTemplate rabbitTemplate) {
        this.rabbitTemplate = rabbitTemplate;
    }

    @Override
    public void sendCreateMessage(SeckillOrderCreateMessage message) {
        rabbitTemplate.convertAndSend(EXCHANGE, CREATE_ROUTING_KEY, message);
        log.info("秒杀异步建单消息已投递，requestId={}, activityId={}, userId={}",
            message.getRequestId(), message.getActivityId(), message.getUserId());
    }
}
