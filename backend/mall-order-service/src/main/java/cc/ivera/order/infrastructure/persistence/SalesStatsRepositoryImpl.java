package cc.ivera.order.infrastructure.persistence;

import cc.ivera.order.domain.model.ChannelRevenueRecord;
import cc.ivera.order.domain.model.MonthlySalesRecord;
import cc.ivera.order.domain.model.ProductSalesRecord;
import cc.ivera.order.domain.model.SalesSummaryRecord;
import cc.ivera.order.domain.repository.SalesStatsRepository;
import cc.ivera.order.infrastructure.persistence.mapper.SalesStatsMapper;
import org.springframework.stereotype.Repository;

import java.util.Collections;
import java.util.Date;
import java.util.List;

@Repository
public class SalesStatsRepositoryImpl implements SalesStatsRepository {

    private final SalesStatsMapper salesStatsMapper;

    public SalesStatsRepositoryImpl(SalesStatsMapper salesStatsMapper) {
        this.salesStatsMapper = salesStatsMapper;
    }

    @Override
    public SalesSummaryRecord summarizeOrders(Date startTime, Date endTime) {
        SalesSummaryRecord rec = salesStatsMapper.selectSalesSummary(startTime, endTime);
        return rec == null ? new SalesSummaryRecord() : rec;
    }

    @Override
    public List<MonthlySalesRecord> aggregateMonthlySales(Date startTime, Date endTime) {
        List<MonthlySalesRecord> list = salesStatsMapper.selectMonthlySales(startTime, endTime);
        return list == null ? Collections.emptyList() : list;
    }

    @Override
    public List<ChannelRevenueRecord> aggregateChannelRevenue(Date startTime, Date endTime) {
        List<ChannelRevenueRecord> list = salesStatsMapper.selectChannelRevenue(startTime, endTime);
        return list == null ? Collections.emptyList() : list;
    }

    @Override
    public List<ProductSalesRecord> aggregateProductSales(Date startTime, Date endTime,
                                                          String keywordLike, String sortBy,
                                                          int limit, long offset) {
        List<ProductSalesRecord> list = salesStatsMapper.selectProductSales(
            startTime, endTime, keywordLike, sortBy, limit, offset
        );
        return list == null ? Collections.emptyList() : list;
    }

    @Override
    public long countProductSales(Date startTime, Date endTime, String keywordLike) {
        Long count = salesStatsMapper.countProductSales(startTime, endTime, keywordLike);
        return count == null ? 0L : count;
    }
}
