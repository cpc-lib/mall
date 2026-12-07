package cc.ivera.order.domain.model;

import lombok.Data;

/**
 * 月度销售聚合记录（按 YYYY-MM 分组，金额单位均为分）。
 */
@Data
public class MonthlySalesRecord {
    private String month;
    private long totalOrderCount;
    private long paidOrderCount;
    private long unpaidClosedOrderCount;
    private long refundedOrderCount;
    private long fullRefundedOrderCount;
    private long grossRevenueAmount;
    private long refundedAmount;
}
