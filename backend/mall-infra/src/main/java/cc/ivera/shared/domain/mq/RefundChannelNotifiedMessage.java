package cc.ivera.shared.domain.mq;

import lombok.Data;

import java.io.Serializable;
import java.util.Date;

/**
 * 渠道退款结果通知事件：支付服务统一收口各渠道 Webhook / 异步通知并完成验签解析后，
 * 经 Outbox 投递给退款服务，由退款域幂等推进 t_refund_* 状态。
 * <p>state 取 {@code ChannelRefundState} 枚举名（SUCCESS / PROCESSING / ABNORMAL / CLOSED / UNKNOWN），
 * 以字符串传输避免跨服务枚举演进导致的反序列化失败。</p>
 */
@Data
public class RefundChannelNotifiedMessage implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 事件唯一标识：渠道事件 ID（Stripe evt_* / PayPal WH-*）优先，否则为 渠道:退款单号:状态 */
    private String eventId;
    private String channel;
    private String orderNo;
    private String refundNo;
    private String channelRefundId;
    private String channelStatus;
    private String state;
    private String content;
    private Integer totalFee;
    private Integer refundAmount;
    private Date notifiedTime;
}
