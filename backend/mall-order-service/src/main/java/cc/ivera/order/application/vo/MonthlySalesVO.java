package cc.ivera.order.application.vo;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 月度销售额与收入趋势 VO（金额单位均为分，比率单位为 %）。
 */
@Data
public class MonthlySalesVO {
    private String month;
    private long totalOrderCount;
    private long paidOrderCount;
    private long refundedOrderCount;
    private long badOrderCount;

    private long grossRevenueAmount;
    private long refundedAmount;
    private long netRevenueAmount;

    private BigDecimal dealRate;
    private BigDecimal refundRate;
    private BigDecimal badOrderRate;
}
