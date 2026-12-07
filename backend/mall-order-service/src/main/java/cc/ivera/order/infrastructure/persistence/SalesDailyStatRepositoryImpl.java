package cc.ivera.order.infrastructure.persistence;

import cc.ivera.order.domain.repository.SalesDailyStatRepository;
import cc.ivera.order.infrastructure.persistence.mapper.SalesDailyStatMapper;
import org.springframework.stereotype.Repository;

import java.util.Date;

@Repository
public class SalesDailyStatRepositoryImpl implements SalesDailyStatRepository {

    private final SalesDailyStatMapper mapper;

    public SalesDailyStatRepositoryImpl(SalesDailyStatMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public int upsertDailySalesStat(String statDate, Date startInclusive, Date endExclusive) {
        return mapper.mergeDailySalesStat(statDate, startInclusive, endExclusive);
    }

    @Override
    public int upsertDailyProductSalesStat(String statDate, Date startInclusive, Date endExclusive) {
        return mapper.mergeDailyProductSalesStat(statDate, startInclusive, endExclusive);
    }
}
