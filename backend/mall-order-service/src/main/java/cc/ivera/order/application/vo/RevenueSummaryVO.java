package cc.ivera.order.application.vo;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 收入与交易核心指标总览 VO（金额单位均为分，比率单位为 %）。
 */
@Data
public class RevenueSummaryVO {
    private long totalOrderCount;
    private long paidOrderCount;
    private long unpaidClosedOrderCount;
    private long refundedOrderCount;
    private long fullRefundedOrderCount;
    private long badOrderCount;

    private BigDecimal dealRate;
    private BigDecimal refundRate;
    private BigDecimal badOrderRate;

    private long totalOrderAmount;
    private long grossRevenueAmount;
    private long refundedAmount;
    private long refundFrozenAmount;
    private long netRevenueAmount;
    private long avgOrderAmount;
}
