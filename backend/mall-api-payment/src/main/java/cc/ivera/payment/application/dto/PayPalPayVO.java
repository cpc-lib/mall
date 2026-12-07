package cc.ivera.payment.application.dto;

import lombok.Data;

import java.util.Date;

/**
 * PayPal Orders v2 支付发起响应。
 */
@Data
public class PayPalPayVO {

    private String orderNo;

    private String paymentNo;

    private String channelCode;

    private String paypalOrderId;

    private String approveUrl;

    private Date expireTime;
}
