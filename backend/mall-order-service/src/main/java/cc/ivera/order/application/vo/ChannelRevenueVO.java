package cc.ivera.order.application.vo;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 支付渠道收入构成 VO（金额单位均为分，占比单位为 %）。
 */
@Data
public class ChannelRevenueVO {
    private String paymentType;
    private String currency;
    private long paidOrderCount;
    private long grossRevenueAmount;
    private long refundedAmount;
    private long netRevenueAmount;
    private BigDecimal revenueShare;
}
