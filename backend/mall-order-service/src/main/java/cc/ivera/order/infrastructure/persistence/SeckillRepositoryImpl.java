package cc.ivera.order.infrastructure.persistence;

import cc.ivera.order.domain.model.SeckillActivity;
import cc.ivera.order.domain.model.SeckillOrder;
import cc.ivera.order.domain.repository.SeckillRepository;
import cc.ivera.order.infrastructure.persistence.mapper.SeckillMapper;
import org.springframework.stereotype.Repository;

import java.util.Collections;
import java.util.List;

@Repository
public class SeckillRepositoryImpl implements SeckillRepository {

    private final SeckillMapper seckillMapper;

    public SeckillRepositoryImpl(SeckillMapper seckillMapper) {
        this.seckillMapper = seckillMapper;
    }

    @Override
    public void saveActivity(SeckillActivity activity) {
        seckillMapper.insertActivity(activity);
    }

    @Override
    public SeckillActivity findActivityById(Long id) {
        return seckillMapper.selectActivityById(id);
    }

    @Override
    public List<SeckillActivity> listActivitiesPage(String status, int limit, long offset) {
        List<SeckillActivity> list = seckillMapper.selectActivitiesPage(status, limit, offset);
        return list == null ? Collections.emptyList() : list;
    }

    @Override
    public long countActivities(String status) {
        Long c = seckillMapper.countActivities(status);
        return c == null ? 0L : c;
    }

    @Override
    public List<SeckillActivity> listEnabledActivities() {
        List<SeckillActivity> list = seckillMapper.selectEnabledActivities();
        return list == null ? Collections.emptyList() : list;
    }

    @Override
    public int updateActivityStatus(Long id, String status) {
        return seckillMapper.updateActivityStatus(id, status);
    }

    @Override
    public int casDeductSeckillStock(Long activityId, int qty) {
        return seckillMapper.casDeductSeckillStock(activityId, qty);
    }

    @Override
    public int restoreSeckillStock(Long activityId, int qty) {
        return seckillMapper.restoreSeckillStock(activityId, qty);
    }

    @Override
    public int addActivityStock(Long activityId, int delta) {
        return seckillMapper.addActivityStock(activityId, delta);
    }

    @Override
    public void saveSeckillOrder(SeckillOrder seckillOrder) {
        seckillMapper.insertSeckillOrder(seckillOrder);
    }

    @Override
    public SeckillOrder findSeckillOrderByOrderNo(String orderNo) {
        return seckillMapper.selectSeckillOrderByOrderNo(orderNo);
    }

    @Override
    public int sumUserBoughtQty(Long activityId, Long userId) {
        Integer sum = seckillMapper.sumUserBoughtQty(activityId, userId);
        return sum == null ? 0 : sum;
    }

    @Override
    public int markSeckillOrderCancelled(String orderNo) {
        return seckillMapper.markSeckillOrderCancelled(orderNo);
    }
}
