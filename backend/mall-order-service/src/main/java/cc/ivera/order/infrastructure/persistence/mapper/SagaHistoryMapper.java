package cc.ivera.order.infrastructure.persistence.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Date;
import java.util.List;

/**
 * Seata Saga 历史表直连 Mapper。
 * <p>Seata 表由引擎维护，不属于订单领域模型，这里只取 ID 与删除行数，
 * 不建 PO、不继承 BaseMapper。SQL 见 mapper/SagaHistoryMapper.xml。
 * is_running 为 SMALLINT，0 表示未运行。</p>
 */
@Mapper
public interface SagaHistoryMapper {

    List<String> findCleanableInstanceIds(@Param("cutoff") Date cutoff, @Param("limit") int limit);

    int deleteStateInstancesByMachineInstIds(@Param("ids") List<String> ids);

    int deleteMachineInstancesTerminalBefore(@Param("cutoff") Date cutoff, @Param("ids") List<String> ids);
}
