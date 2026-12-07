package cc.ivera.order.infrastructure.persistence.mapper;

import cc.ivera.order.domain.model.ChannelRevenueRecord;
import cc.ivera.order.domain.model.MonthlySalesRecord;
import cc.ivera.order.domain.model.ProductSalesRecord;
import cc.ivera.order.domain.model.SalesSummaryRecord;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Date;
import java.util.List;

@Mapper
public interface SalesStatsMapper {

    SalesSummaryRecord selectSalesSummary(@Param("startTime") Date startTime,
                                          @Param("endTime") Date endTime);

    List<MonthlySalesRecord> selectMonthlySales(@Param("startTime") Date startTime,
                                                @Param("endTime") Date endTime);

    List<ChannelRevenueRecord> selectChannelRevenue(@Param("startTime") Date startTime,
                                                    @Param("endTime") Date endTime);

    List<ProductSalesRecord> selectProductSales(@Param("startTime") Date startTime,
                                                @Param("endTime") Date endTime,
                                                @Param("keywordLike") String keywordLike,
                                                @Param("sortBy") String sortBy,
                                                @Param("limit") int limit,
                                                @Param("offset") long offset);

    Long countProductSales(@Param("startTime") Date startTime,
                           @Param("endTime") Date endTime,
                           @Param("keywordLike") String keywordLike);
}
