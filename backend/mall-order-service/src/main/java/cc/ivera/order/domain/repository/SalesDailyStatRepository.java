package cc.ivera.order.domain.repository;

import java.util.Date;

/**
 * 销售统计 CQRS 日聚合读表仓储端口（t_sales_daily_stat / t_product_sales_daily_stat）。
 */
public interface SalesDailyStatRepository {

    int upsertDailySalesStat(String statDate, Date startInclusive, Date endExclusive);

    int upsertDailyProductSalesStat(String statDate, Date startInclusive, Date endExclusive);
}
