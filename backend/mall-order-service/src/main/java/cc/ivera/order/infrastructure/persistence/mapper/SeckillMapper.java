package cc.ivera.order.infrastructure.persistence.mapper;

import cc.ivera.order.domain.model.SeckillActivity;
import cc.ivera.order.domain.model.SeckillOrder;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.List;

@Mapper
public interface SeckillMapper {

    int insertActivity(SeckillActivity activity);

    SeckillActivity selectActivityById(@Param("id") Long id);

    List<SeckillActivity> selectActivitiesPage(@Param("status") String status,
                                               @Param("limit") int limit,
                                               @Param("offset") long offset);

    Long countActivities(@Param("status") String status);

    List<SeckillActivity> selectEnabledActivities();

    int updateActivityStatus(@Param("id") Long id, @Param("status") String status);

    int casDeductSeckillStock(@Param("activityId") Long activityId, @Param("qty") int qty);

    int restoreSeckillStock(@Param("activityId") Long activityId, @Param("qty") int qty);

    int addActivityStock(@Param("activityId") Long activityId, @Param("delta") int delta);

    int insertSeckillOrder(SeckillOrder seckillOrder);

    SeckillOrder selectSeckillOrderByOrderNo(@Param("orderNo") String orderNo);

    Integer sumUserBoughtQty(@Param("activityId") Long activityId, @Param("userId") Long userId);

    int markSeckillOrderCancelled(@Param("orderNo") String orderNo);
}
