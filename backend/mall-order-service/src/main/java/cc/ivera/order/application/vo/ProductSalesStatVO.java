package cc.ivera.order.application.vo;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 商品（SKU）销售统计 VO（金额单位均为分，比率单位为 %）。
 */
@Data
public class ProductSalesStatVO {
    private Long productId;
    private Long spuId;
    private String productTitle;
    private String skuSpecText;

    private long totalOrderCount;
    private long paidOrderCount;
    private long unpaidClosedOrderCount;
    private long refundedOrderCount;
    private long fullRefundedOrderCount;
    private long badOrderCount;

    private long orderedQty;
    private long paidQty;
    private long refundedQty;

    private long grossRevenueAmount;
    private long refundedAmount;
    private long netRevenueAmount;

    private BigDecimal dealRate;
    private BigDecimal refundRate;
    private BigDecimal badOrderRate;
}
