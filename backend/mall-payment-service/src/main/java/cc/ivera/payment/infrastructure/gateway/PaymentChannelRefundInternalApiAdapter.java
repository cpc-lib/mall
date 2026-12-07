package cc.ivera.payment.infrastructure.gateway;

import cc.ivera.api.payment.PaymentChannelRefundApi;
import cc.ivera.payment.application.AliPayService;
import cc.ivera.payment.application.PayPalPayService;
import cc.ivera.payment.application.StripePayService;
import cc.ivera.payment.application.YunGouOsPayService;
import cc.ivera.payment.application.dto.ChannelRefundCommand;
import cc.ivera.payment.application.dto.ChannelRefundQuery;
import cc.ivera.payment.application.dto.ChannelRefundResult;
import cc.ivera.payment.application.dto.ChannelRefundStatus;
import cc.ivera.payment.application.dto.ChannelRefundSyncResult;
import cc.ivera.payment.application.wxpay.WxPayRefundFacade;
import cc.ivera.payment.domain.enums.PayType;
import cc.ivera.payment.domain.gateway.PaymentConfigGateway;
import cc.ivera.shared.domain.exception.BizException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 渠道退款契约的进程内实现：按渠道路由到 YunGouOS / 支付宝 / 微信退款实现。
 * 支付服务拆分后，本类由远程客户端替换，契约不变。
 */
@Component
@RequiredArgsConstructor
public class PaymentChannelRefundInternalApiAdapter implements PaymentChannelRefundApi {

    private final AliPayService aliPayService;

    private final WxPayRefundFacade wxPayRefundFacade;

    private final YunGouOsPayService yunGouOsPayService;

    private final StripePayService stripePayService;

    private final PayPalPayService payPalPayService;

    @Override
    public ChannelRefundResult executeRefund(ChannelRefundCommand command) {
        if (command == null) {
            throw new BizException("退款申请单不能为空");
        }
        if (isStripeFamily(command.getChannel())) {
            return stripePayService.executeRefund(command);
        }
        if (isPayPal(command.getChannel())) {
            return payPalPayService.executeRefund(command);
        }
        if (isYunGouOs(command.getChannel())) {
            return yunGouOsPayService.executeRefund(command);
        }
        if (PayType.WXPAY.getType().equals(command.getChannel())) {
            return wxPayRefundFacade.executeRefund(command);
        }
        if (PayType.ALIPAY.getType().equals(command.getChannel())) {
            return aliPayService.executeRefund(command);
        }
        throw new BizException("不支持的支付类型：" + command.getChannel());
    }

    @Override
    public ChannelRefundStatus queryRefund(ChannelRefundQuery query) {
        if (query == null) {
            throw new BizException("退款查询参数不能为空");
        }
        if (isStripeFamily(query.getChannel())) {
            return stripePayService.queryRefund(query);
        }
        if (isPayPal(query.getChannel())) {
            return payPalPayService.queryRefund(query);
        }
        if (isYunGouOs(query.getChannel())) {
            return yunGouOsPayService.queryRefund(query);
        }
        if (PayType.WXPAY.getType().equals(query.getChannel())) {
            return wxPayRefundFacade.queryRefund(query);
        }
        if (PayType.ALIPAY.getType().equals(query.getChannel())) {
            return aliPayService.queryRefund(query);
        }
        throw new BizException("不支持的支付类型：" + query.getChannel());
    }

    @Override
    public ChannelRefundSyncResult queryRefundStatusForSync(ChannelRefundQuery query) {
        if (query == null) {
            throw new BizException("退款查询参数不能为空");
        }
        if (isStripeFamily(query.getChannel())) {
            return stripePayService.queryRefundStatusForSync(query);
        }
        if (isPayPal(query.getChannel())) {
            return payPalPayService.queryRefundStatusForSync(query);
        }
        if (isYunGouOs(query.getChannel())) {
            return yunGouOsPayService.queryRefundStatusForSync(query);
        }
        if (PayType.WXPAY.getType().equals(query.getChannel())) {
            return wxPayRefundFacade.queryRefundStatusForSync(query);
        }
        if (PayType.ALIPAY.getType().equals(query.getChannel())) {
            return aliPayService.queryRefundStatusForSync(query);
        }
        throw new BizException("不支持的支付类型：" + query.getChannel());
    }

    @Override
    public List<ChannelRefundSyncResult> queryOrderRefundsForSync(String orderNo, String channel) {
        if (PayType.WXPAY.getType().equals(channel)) {
            return wxPayRefundFacade.queryOrderRefundsForSync(orderNo, channel);
        }
        throw new BizException("不支持的支付类型：" + channel);
    }

    private boolean isStripeFamily(String channel) {
        return PayType.STRIPE.getType().equals(channel)
            || PayType.APPLE_PAY.getType().equals(channel)
            || PayType.GOOGLE_PAY.getType().equals(channel)
            || PaymentConfigGateway.CHANNEL_STRIPE.equals(channel)
            || PaymentConfigGateway.CHANNEL_APPLE_PAY.equals(channel)
            || PaymentConfigGateway.CHANNEL_GOOGLE_PAY.equals(channel);
    }

    private boolean isPayPal(String channel) {
        return PayType.PAYPAL.getType().equals(channel)
            || PaymentConfigGateway.CHANNEL_PAYPAL.equals(channel);
    }

    private boolean isYunGouOs(String channel) {
        return PayType.YUNGOUOS_WXPAY.getType().equals(channel)
            || PayType.YUNGOUOS_ALIPAY.getType().equals(channel)
            || PaymentConfigGateway.CHANNEL_YUNGOUOS_WXPAY.equals(channel)
            || PaymentConfigGateway.CHANNEL_YUNGOUOS_ALIPAY.equals(channel);
    }
}
