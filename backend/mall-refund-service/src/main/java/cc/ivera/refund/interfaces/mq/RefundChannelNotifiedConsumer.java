package cc.ivera.refund.interfaces.mq;

import cc.ivera.payment.application.dto.ChannelRefundSyncResult;
import cc.ivera.payment.domain.enums.ChannelRefundState;
import cc.ivera.refund.application.RefundApplicationService;
import cc.ivera.shared.domain.mq.ConsumerDedupeService;
import cc.ivera.shared.domain.mq.RefundChannelNotifiedMessage;
import com.rabbitmq.client.Channel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.IOException;

/**
 * 渠道退款结果通知消费者：消费支付服务统一收口各渠道退款 Webhook 后发布的 REFUND_CHANNEL_NOTIFIED 事件，
 * 在 refund:order:{refundNo} 分布式锁 + CAS 下幂等推进 t_refund_* 终态。
 * <p>消费顺序固定为：业务 → 消费去重回写 → basicAck；异常继续上抛交给 Spring Retry，耗尽后进入 Failure Queue。</p>
 */
@Component
@Slf4j
public class RefundChannelNotifiedConsumer {

    static final String CONSUMER = "refund.channel-refund-notified";

    private final RefundApplicationService refundApplicationService;

    private final ConsumerDedupeService consumerDedupeService;

    public RefundChannelNotifiedConsumer(RefundApplicationService refundApplicationService,
                                         ConsumerDedupeService consumerDedupeService) {
        this.refundApplicationService = refundApplicationService;
        this.consumerDedupeService = consumerDedupeService;
    }

    @RabbitListener(queues = "payment.refund.notified.refund.queue")
    public void handle(RefundChannelNotifiedMessage message,
                       Channel channel,
                       @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) throws IOException {
        if (message == null || !StringUtils.hasText(message.getRefundNo())) {
            log.warn("收到无效的渠道退款通知消息，忽略处理，message={}", message);
            channel.basicAck(deliveryTag, false);
            return;
        }
        String eventId = StringUtils.hasText(message.getEventId())
            ? message.getEventId()
            : message.getRefundNo() + ":" + message.getState();
        if (consumerDedupeService.isConsumed(CONSUMER, eventId)) {
            log.info("渠道退款通知重复投递，忽略，eventId={}", eventId);
            channel.basicAck(deliveryTag, false);
            return;
        }

        refundApplicationService.applyRefundSync(toSyncResult(message));

        consumerDedupeService.markConsumed(CONSUMER, eventId);
        channel.basicAck(deliveryTag, false);
    }

    static ChannelRefundSyncResult toSyncResult(RefundChannelNotifiedMessage message) {
        return ChannelRefundSyncResult.of(
            message.getOrderNo(),
            message.getRefundNo(),
            message.getChannelRefundId(),
            message.getChannelStatus(),
            parseState(message.getState()),
            message.getContent(),
            message.getTotalFee(),
            message.getRefundAmount());
    }

    private static ChannelRefundState parseState(String state) {
        if (!StringUtils.hasText(state)) {
            return ChannelRefundState.UNKNOWN;
        }
        try {
            return ChannelRefundState.valueOf(state.trim());
        } catch (IllegalArgumentException e) {
            return ChannelRefundState.UNKNOWN;
        }
    }
}
