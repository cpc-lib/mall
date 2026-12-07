package cc.ivera.payment.application.dto;

import lombok.Data;

import java.util.Date;

/**
 * Stripe Checkout Session 支付发起响应。
 */
@Data
public class StripePayVO {

    private String orderNo;

    private String paymentNo;

    private String channelCode;

    private String sessionId;

    private String checkoutUrl;

    private String publishableKey;

    private Date expireTime;
}
