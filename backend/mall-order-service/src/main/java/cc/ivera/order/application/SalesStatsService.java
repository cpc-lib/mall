package cc.ivera.order.application;

import cc.ivera.order.application.vo.ProductSalesStatVO;
import cc.ivera.order.application.vo.SalesStatsOverviewVO;
import cc.ivera.shared.web.PageVO;

/**
 * 管理端销售统计应用服务：收入总览、月度销售额趋势、渠道构成与商品成交/退单/坏单率排行。
 */
public interface SalesStatsService {

    SalesStatsOverviewVO getOverview(String startTime, String endTime, Integer months);

    PageVO<ProductSalesStatVO> listProductStats(String startTime, String endTime,
                                                String keyword, String sortBy,
                                                int page, int size);
}
