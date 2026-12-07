package cc.ivera.order.domain.model;

import lombok.Data;

/**
 * 支付渠道收入构成聚合记录（金额单位均为分）。
 */
@Data
public class ChannelRevenueRecord {
    private String paymentType;
    private String currency;
    private long paidOrderCount;
    private long grossRevenueAmount;
    private long refundedAmount;
}
