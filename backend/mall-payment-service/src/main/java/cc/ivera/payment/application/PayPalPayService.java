package cc.ivera.payment.application;

import cc.ivera.payment.application.dto.ChannelRefundCommand;
import cc.ivera.payment.application.dto.ChannelRefundQuery;
import cc.ivera.payment.application.dto.ChannelRefundResult;
import cc.ivera.payment.application.dto.ChannelRefundStatus;
import cc.ivera.payment.application.dto.ChannelRefundSyncResult;
import cc.ivera.payment.application.dto.PayPalPayVO;

import java.util.Map;

/**
 * PayPal REST API v2 应用服务：Orders v2 下单/Capture、Webhook 验签入账、查单/超时关单与退款。
 */
public interface PayPalPayService extends ChannelPaymentQueryHandler {

    PayPalPayVO createOrderByOrderNo(String orderNo);

    boolean processWebhook(Map<String, String> headers, String rawPayload);

    void checkOrderStatus(String orderNo);

    ChannelRefundResult executeRefund(ChannelRefundCommand command);

    ChannelRefundStatus queryRefund(ChannelRefundQuery query);

    ChannelRefundSyncResult queryRefundStatusForSync(ChannelRefundQuery query);

    /**
     * 处理 PayPal 退款 Webhook：严格校验签名，解析退款事件并写 Outbox 中继，
     * 返回统一退款同步结果。验签失败抛出 {@link cc.ivera.shared.domain.exception.BizException}。
     */
    ChannelRefundSyncResult processRefundWebhook(Map<String, String> headers, String rawPayload);
}
