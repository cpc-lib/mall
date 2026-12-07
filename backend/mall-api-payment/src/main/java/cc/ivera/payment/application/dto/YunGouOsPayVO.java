package cc.ivera.payment.application.dto;

import lombok.Data;

import java.util.Date;

/**
 * YunGouOS Native 扫码支付发起响应。
 */
@Data
public class YunGouOsPayVO {

    private String orderNo;

    private String paymentNo;

    private String channelCode;

    private String codeUrl;

    private Date expireTime;
}
