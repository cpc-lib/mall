package cc.ivera.api.payment;

import cc.ivera.payment.application.dto.ChannelRefundCommand;
import cc.ivera.payment.application.dto.ChannelRefundQuery;
import cc.ivera.payment.application.dto.ChannelRefundResult;
import cc.ivera.payment.application.dto.ChannelRefundStatus;
import cc.ivera.payment.application.dto.ChannelRefundSyncResult;

import java.util.List;

/**
 * 支付渠道退款契约：退款上下文只通过本接口触达渠道，不直接依赖支付渠道实现或退款表。
 * 渠道退款 Webhook 由支付服务统一收口验签，再以 REFUND_CHANNEL_NOTIFIED 事件通知退款服务，不在本契约内。
 */
public interface PaymentChannelRefundApi {

    ChannelRefundResult executeRefund(ChannelRefundCommand command);

    ChannelRefundStatus queryRefund(ChannelRefundQuery query);

    ChannelRefundSyncResult queryRefundStatusForSync(ChannelRefundQuery query);

    List<ChannelRefundSyncResult> queryOrderRefundsForSync(String orderNo, String channel);
}
