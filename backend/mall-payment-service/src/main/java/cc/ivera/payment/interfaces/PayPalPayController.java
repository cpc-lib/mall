package cc.ivera.payment.interfaces;

import cc.ivera.payment.application.PayPalPayService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * PayPal Webhook 异步通知入口（AuthInterceptor 白名单放行，入口内部调用 PayPal 官方验签接口校验）。
 */
@RestController
@RequestMapping("/api/paypal-pay")
@Tag(name = "PayPal 支付回调")
@Slf4j
public class PayPalPayController {

    private final PayPalPayService payPalPayService;

    public PayPalPayController(PayPalPayService payPalPayService) {
        this.payPalPayService = payPalPayService;
    }

    @Operation(summary = "PayPal Webhook 异步通知")
    @PostMapping("/webhook")
    public ResponseEntity<String> webhook(@RequestHeader Map<String, String> headers,
                                          @RequestBody String rawPayload) {
        boolean ok = payPalPayService.processWebhook(headers, rawPayload);
        if (ok) {
            return ResponseEntity.ok("received");
        }
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body("invalid webhook signature");
    }

    @Operation(summary = "PayPal 退款 Webhook（PAYMENT.CAPTURE.REFUNDED）")
    @PostMapping("/refund/webhook")
    public ResponseEntity<Map<String, Object>> refundWebhook(@RequestHeader Map<String, String> headers,
                                                             @RequestBody String rawPayload) {
        try {
            payPalPayService.processRefundWebhook(headers, rawPayload);
            return ResponseEntity.ok(Map.of("received", true));
        } catch (RuntimeException e) {
            log.warn("处理 PayPal 退款 Webhook 失败，err={}", e.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of("received", false, "error", e.getMessage() == null ? "invalid webhook" : e.getMessage()));
        }
    }
}
