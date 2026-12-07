package cc.ivera.payment.interfaces;

import cc.ivera.payment.application.ChannelRefundNotifyRelayService;
import cc.ivera.payment.application.wxpay.WxPayRefundFacade;
import cc.ivera.payment.interfaces.support.WxPayNotifyHandler;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 微信退款结果通知：由支付服务统一收口解密验签，
 * 写 Outbox 后以 REFUND_CHANNEL_NOTIFIED 事件通知退款服务回写 t_refund_*。
 */
@CrossOrigin
@RestController
@RequestMapping("/api/wx-pay")
@Tag(name = "微信退款通知")
@Slf4j
public class WxPayRefundNotifyController {

    private final WxPayNotifyHandler wxPayNotifyHandler;
    private final WxPayRefundFacade wxPayRefundFacade;
    private final ChannelRefundNotifyRelayService refundNotifyRelayService;

    public WxPayRefundNotifyController(WxPayNotifyHandler wxPayNotifyHandler,
                                       WxPayRefundFacade wxPayRefundFacade,
                                       ChannelRefundNotifyRelayService refundNotifyRelayService) {
        this.wxPayNotifyHandler = wxPayNotifyHandler;
        this.wxPayRefundFacade = wxPayRefundFacade;
        this.refundNotifyRelayService = refundNotifyRelayService;
    }

    @Operation(summary = "微信退款结果通知")
    @PostMapping("/refunds/notify")
    public String refundsNotify(HttpServletRequest request, HttpServletResponse response) {
        return wxPayNotifyHandler.handle(request, response,
            bodyMap -> refundNotifyRelayService.relay("WXPAY", null, wxPayRefundFacade.processRefundNotify(bodyMap)),
            "处理微信退款通知失败");
    }
}
