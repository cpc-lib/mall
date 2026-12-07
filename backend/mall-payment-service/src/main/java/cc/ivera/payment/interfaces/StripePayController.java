package cc.ivera.payment.interfaces;

import cc.ivera.payment.application.StripePayService;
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
 * Stripe Webhook 异步通知入口（AuthInterceptor 白名单放行，入口内部强制校验 Stripe-Signature）。
 */
@RestController
@RequestMapping("/api/stripe-pay")
@Tag(name = "Stripe 支付回调")
@Slf4j
public class StripePayController {

    private final StripePayService stripePayService;

    public StripePayController(StripePayService stripePayService) {
        this.stripePayService = stripePayService;
    }

    @Operation(summary = "Stripe Webhook 异步通知")
    @PostMapping("/webhook")
    public ResponseEntity<String> webhook(
        @RequestBody String rawPayload,
        @RequestHeader(value = "Stripe-Signature", required = false) String sigHeader) {
        boolean ok = stripePayService.processWebhook(rawPayload, sigHeader);
        if (ok) {
            return ResponseEntity.ok("received");
        }
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body("invalid signature");
    }

    @Operation(summary = "Stripe 退款 Webhook（refund.updated / charge.refund.updated）")
    @PostMapping("/refund/webhook")
    public ResponseEntity<Map<String, Object>> refundWebhook(
        @RequestBody String rawPayload,
        @RequestHeader(value = "Stripe-Signature", required = false) String sigHeader) {
        try {
            stripePayService.processRefundWebhook(rawPayload, sigHeader);
            return ResponseEntity.ok(Map.of("received", true));
        } catch (RuntimeException e) {
            log.warn("处理 Stripe 退款 Webhook 失败，err={}", e.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of("received", false, "error", e.getMessage() == null ? "invalid webhook" : e.getMessage()));
        }
    }
}
