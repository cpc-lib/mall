package cc.ivera.order.infrastructure.persistence.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Date;

@Mapper
public interface SalesDailyStatMapper {

    int mergeDailySalesStat(@Param("statDate") String statDate,
                            @Param("startInclusive") Date startInclusive,
                            @Param("endExclusive") Date endExclusive);

    int mergeDailyProductSalesStat(@Param("statDate") String statDate,
                                   @Param("startInclusive") Date startInclusive,
                                   @Param("endExclusive") Date endExclusive);
}
