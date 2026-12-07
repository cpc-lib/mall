package cc.ivera.order.domain.model;

import lombok.Data;

/**
 * 商品（SKU）维度销售统计聚合记录（金额单位均为分）。
 */
@Data
public class ProductSalesRecord {
    private Long productId;
    private Long spuId;
    private String productTitle;
    private String skuSpecText;
    private long totalOrderCount;
    private long paidOrderCount;
    private long unpaidClosedOrderCount;
    private long refundedOrderCount;
    private long fullRefundedOrderCount;
    private long orderedQty;
    private long paidQty;
    private long refundedQty;
    private long grossRevenueAmount;
    private long refundedAmount;
}
