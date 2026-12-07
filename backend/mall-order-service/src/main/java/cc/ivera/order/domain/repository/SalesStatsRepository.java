package cc.ivera.order.domain.repository;

import cc.ivera.order.domain.model.ChannelRevenueRecord;
import cc.ivera.order.domain.model.MonthlySalesRecord;
import cc.ivera.order.domain.model.ProductSalesRecord;
import cc.ivera.order.domain.model.SalesSummaryRecord;

import java.util.Date;
import java.util.List;

/**
 * 销售统计只读仓储端口：仅访问订单域自有表 t_order_info / t_order_item。
 */
public interface SalesStatsRepository {

    SalesSummaryRecord summarizeOrders(Date startTime, Date endTime);

    List<MonthlySalesRecord> aggregateMonthlySales(Date startTime, Date endTime);

    List<ChannelRevenueRecord> aggregateChannelRevenue(Date startTime, Date endTime);

    List<ProductSalesRecord> aggregateProductSales(Date startTime, Date endTime,
                                                   String keywordLike, String sortBy,
                                                   int limit, long offset);

    long countProductSales(Date startTime, Date endTime, String keywordLike);
}
