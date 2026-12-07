package cc.ivera.order.interfaces.mq;

import cc.ivera.order.application.SeckillService;
import cc.ivera.order.application.dto.SeckillOrderCreateMessage;
import cc.ivera.order.application.vo.OrderDetailVO;
import cc.ivera.order.domain.gateway.SeckillOrderResultStore;
import cc.ivera.order.domain.gateway.SeckillQuotaGate;
import cc.ivera.order.infrastructure.mq.SeckillOrderRabbitConfig;
import cc.ivera.shared.domain.exception.BizException;
import cc.ivera.shared.domain.mq.ConsumerDedupeService;
import com.rabbitmq.client.Channel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.IOException;

/**
 * 秒杀异步建单消费者：requestId 幂等去重后执行原同步建单逻辑。
 * 业务拒绝写 FAILED 并回补 Redis 预扣后显式 ACK；系统异常继续上抛交 Spring Retry + Failure DLQ。
 */
@Component
@ConditionalOnProperty(name = "seckill.async-order.enabled", havingValue = "true", matchIfMissing = true)
public class SeckillOrderCreateConsumer {

    private static final Logger log = LoggerFactory.getLogger(SeckillOrderCreateConsumer.class);
    static final String CONSUMER = "order.seckill-order-create";

    private final SeckillService seckillService;
    private final ConsumerDedupeService consumerDedupeService;
    private final SeckillOrderResultStore seckillOrderResultStore;
    private final SeckillQuotaGate seckillQuotaGate;

    public SeckillOrderCreateConsumer(SeckillService seckillService,
                                      ConsumerDedupeService consumerDedupeService,
                                      SeckillOrderResultStore seckillOrderResultStore,
                                      SeckillQuotaGate seckillQuotaGate) {
        this.seckillService = seckillService;
        this.consumerDedupeService = consumerDedupeService;
        this.seckillOrderResultStore = seckillOrderResultStore;
        this.seckillQuotaGate = seckillQuotaGate;
    }

    @RabbitListener(queues = SeckillOrderRabbitConfig.SECKILL_ORDER_CREATE_QUEUE)
    public void handle(SeckillOrderCreateMessage message, Channel channel,
                       @Header("amqp_deliveryTag") long deliveryTag) throws IOException {
        if (message == null || !StringUtils.hasText(message.getRequestId())
            || message.getUserId() == null || message.getActivityId() == null) {
            log.warn("收到无效的秒杀建单消息，忽略处理，message={}", message);
            channel.basicAck(deliveryTag, false);
            return;
        }
        String requestId = message.getRequestId();
        if (consumerDedupeService.isConsumed(CONSUMER, requestId)) {
            log.info("秒杀建单消息重复投递，忽略，requestId={}", requestId);
            channel.basicAck(deliveryTag, false);
            return;
        }
        try {
            OrderDetailVO detail = seckillService.doCreateSeckillOrder(
                message.getUserId(), message.getActivityId(), message.toOrderRequest());
            seckillOrderResultStore.markSuccess(requestId, message.getUserId(), detail.getOrder().getOrderNo());
            consumerDedupeService.markConsumed(CONSUMER, requestId);
            channel.basicAck(deliveryTag, false);
        } catch (BizException e) {
            // 业务拒绝为终态：记录原因并回补 Redis 预扣。
            // DB 秒杀配额扣减与落单在同一事务内，失败已随事务回滚归还，此处不得再次回补以免超发。
            log.warn("秒杀异步建单业务失败，requestId={}, activityId={}, reason={}",
                requestId, message.getActivityId(), e.getMessage());
            seckillOrderResultStore.markFailed(requestId, message.getUserId(), e.getMessage());
            compensatePreDeduct(message);
            consumerDedupeService.markConsumed(CONSUMER, requestId);
            channel.basicAck(deliveryTag, false);
        }
    }

    private void compensatePreDeduct(SeckillOrderCreateMessage message) {
        if (!message.isPreDeducted()) {
            return;
        }
        int qty = message.getQuantity() == null ? 1 : message.getQuantity();
        try {
            seckillQuotaGate.rollbackQuota(message.getActivityId(), message.getUserId(), qty);
        } catch (Exception e) {
            log.error("秒杀异步建单失败回补 Redis 预扣异常，requestId={}", message.getRequestId(), e);
        }
    }
}
