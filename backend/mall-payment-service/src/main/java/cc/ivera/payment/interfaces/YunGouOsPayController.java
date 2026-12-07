package cc.ivera.payment.interfaces;

import cc.ivera.payment.application.ChannelRefundNotifyRelayService;
import cc.ivera.payment.application.YunGouOsPayService;
import cc.ivera.payment.domain.gateway.PaymentConfigGateway;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * YunGouOS 支付异步回调入口（白名单放行，入口内部强制 MD5 验签）。
 */
@RestController
@RequestMapping("/api/yungouos-pay")
@Tag(name = "YunGouOS 支付回调")
@Slf4j
public class YunGouOsPayController {

    private final YunGouOsPayService yunGouOsPayService;
    private final ChannelRefundNotifyRelayService refundNotifyRelayService;

    public YunGouOsPayController(YunGouOsPayService yunGouOsPayService,
                                 ChannelRefundNotifyRelayService refundNotifyRelayService) {
        this.yunGouOsPayService = yunGouOsPayService;
        this.refundNotifyRelayService = refundNotifyRelayService;
    }

    /**
     * YunGouOS 退款异步回调：由支付服务统一收口验签解析，写 Outbox 后以 REFUND_CHANNEL_NOTIFIED 事件通知退款服务。
     */
    @Operation(summary = "YunGouOS 退款异步回调")
    @PostMapping(value = "/refund/notify", produces = MediaType.TEXT_PLAIN_VALUE)
    public String refundNotify(@RequestParam Map<String, String> params) {
        try {
            refundNotifyRelayService.relay("YUNGOUOS", null, yunGouOsPayService.processRefundNotify(params));
            return "SUCCESS";
        } catch (RuntimeException e) {
            log.warn("处理 YunGouOS 退款回调失败，outTradeNo={}, err={}", params.get("outTradeNo"), e.getMessage());
            return "FAIL";
        }
    }

    @Operation(summary = "YunGouOS 微信支付异步回调")
    @PostMapping(value = "/wxpay/notify", produces = MediaType.TEXT_PLAIN_VALUE)
    public String wxPayNotify(@RequestParam Map<String, String> params) {
        log.info("收到 YunGouOS 微信支付回调，outTradeNo={}", params.get("outTradeNo"));
        return yunGouOsPayService.processPayNotify(PaymentConfigGateway.CHANNEL_YUNGOUOS_WXPAY, params)
            ? "SUCCESS" : "FAIL";
    }

    @Operation(summary = "YunGouOS 支付宝支付异步回调")
    @PostMapping(value = "/alipay/notify", produces = MediaType.TEXT_PLAIN_VALUE)
    public String aliPayNotify(@RequestParam Map<String, String> params) {
        log.info("收到 YunGouOS 支付宝支付回调，outTradeNo={}", params.get("outTradeNo"));
        return yunGouOsPayService.processPayNotify(PaymentConfigGateway.CHANNEL_YUNGOUOS_ALIPAY, params)
            ? "SUCCESS" : "FAIL";
    }
}
