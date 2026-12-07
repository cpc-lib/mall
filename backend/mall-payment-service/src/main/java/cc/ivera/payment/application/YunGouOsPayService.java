package cc.ivera.payment.application;

import cc.ivera.payment.application.dto.ChannelRefundCommand;
import cc.ivera.payment.application.dto.ChannelRefundQuery;
import cc.ivera.payment.application.dto.ChannelRefundResult;
import cc.ivera.payment.application.dto.ChannelRefundStatus;
import cc.ivera.payment.application.dto.ChannelRefundSyncResult;
import cc.ivera.payment.application.dto.YunGouOsPayVO;

import java.util.Map;

/**
 * YunGouOS 聚合支付应用服务（支持微信扫码与支付宝扫码）。
 */
public interface YunGouOsPayService extends ChannelPaymentQueryHandler {

    /**
     * 按业务订单号与渠道编码发起 Native 扫码支付。
     */
    YunGouOsPayVO nativePayByOrderNo(String orderNo, String channelCode);

    /**
     * 处理 YunGouOS 异步支付通知：验签、金额与商户号核对并幂等推进成交。
     *
     * @return true=处理成功（应返回 "SUCCESS"）；false=验签或校验失败（应返回 "FAIL"）
     */
    boolean processPayNotify(String expectedChannelCode, Map<String, String> params);

    /**
     * 超时关单核对：先查本地成交与渠道支付状态，已支付则补录成交，未支付则调用渠道关单。
     */
    void checkOrderStatus(String orderNo);

    /**
     * 发起渠道退款。
     */
    ChannelRefundResult executeRefund(ChannelRefundCommand command);

    /**
     * 查询渠道退款状态。
     */
    ChannelRefundStatus queryRefund(ChannelRefundQuery query);

    /**
     * 同步渠道退款状态（供退款状态同步消费/扫描使用）。
     */
    ChannelRefundSyncResult queryRefundStatusForSync(ChannelRefundQuery query);

    /**
     * 解析并验签 YunGouOS 退款异步回调。
     */
    ChannelRefundSyncResult processRefundNotify(Map<String, String> params);
}
