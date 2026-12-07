package cc.ivera.order.domain.model;

import lombok.Data;

/**
 * 销售与收入总览聚合记录（只读查询投影，金额单位均为分）。
 */
@Data
public class SalesSummaryRecord {
    private long totalOrderCount;
    private long paidOrderCount;
    private long unpaidClosedOrderCount;
    private long refundedOrderCount;
    private long fullRefundedOrderCount;
    private long totalOrderAmount;
    private long grossRevenueAmount;
    private long refundedAmount;
    private long refundFrozenAmount;
}
