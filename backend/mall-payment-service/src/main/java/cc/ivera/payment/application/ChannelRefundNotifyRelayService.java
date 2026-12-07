package cc.ivera.payment.application;

import cc.ivera.payment.application.dto.ChannelRefundSyncResult;
import cc.ivera.shared.domain.mq.LocalMessageService;
import cc.ivera.shared.domain.mq.RefundChannelNotifiedMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.Date;

/**
 * 渠道退款通知中继：支付服务统一收口各渠道退款 Webhook / 异步通知，验签解析后写 Outbox，
 * 由 {@code LocalMessageSendJob} 可靠投递 {@code REFUND_CHANNEL_NOTIFIED} 事件给退款服务消费。
 * <p>支付服务不读写任何 t_refund_* 表；Outbox 落库成功才向渠道返回成功，落库失败抛异常交由渠道重推。</p>
 */
@Service
@Slf4j
public class ChannelRefundNotifyRelayService {

    public static final String BIZ_TYPE = "REFUND_CHANNEL_NOTIFIED";

    private final LocalMessageService localMessageService;

    public ChannelRefundNotifyRelayService(LocalMessageService localMessageService) {
        this.localMessageService = localMessageService;
    }

    /**
     * @param channel        渠道编码（STRIPE / PAYPAL / YUNGOUOS / WXPAY）
     * @param channelEventId 渠道事件唯一 ID，可空
     * @param result         验签解析后的渠道退款结果
     * @return true=已写入 Outbox；false=结果为空或缺少退款单号被忽略
     */
    public boolean relay(String channel, String channelEventId, ChannelRefundSyncResult result) {
        if (result == null || !StringUtils.hasText(result.getRefundNo())) {
            log.warn("渠道退款通知缺少退款单号，忽略中继，channel={}, eventId={}", channel, channelEventId);
            return false;
        }
        String state = result.getState() == null ? "UNKNOWN" : result.getState().name();
        String eventId = StringUtils.hasText(channelEventId)
            ? channel + ":" + channelEventId
            : channel + ":" + result.getRefundNo() + ":" + state + ":"
                + (StringUtils.hasText(result.getChannelStatus()) ? result.getChannelStatus() : "-");

        RefundChannelNotifiedMessage message = new RefundChannelNotifiedMessage();
        message.setEventId(eventId);
        message.setChannel(channel);
        message.setOrderNo(result.getOrderNo());
        message.setRefundNo(result.getRefundNo());
        message.setChannelRefundId(result.getChannelRefundId());
        message.setChannelStatus(result.getChannelStatus());
        message.setState(state);
        message.setContent(result.getContent());
        message.setTotalFee(result.getTotalFee());
        message.setRefundAmount(result.getRefundAmount());
        message.setNotifiedTime(new Date());

        localMessageService.saveAndPublishAfterCommit(BIZ_TYPE, result.getRefundNo(), message);
        log.info("渠道退款通知已写入 Outbox，channel={}, refundNo={}, state={}, eventId={}",
            channel, result.getRefundNo(), state, eventId);
        return true;
    }
}
