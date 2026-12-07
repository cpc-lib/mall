package cc.ivera.order.infrastructure.persistence;

import cc.ivera.order.domain.model.CouponTemplate;
import cc.ivera.order.domain.model.UserCoupon;
import cc.ivera.order.domain.repository.CouponRepository;
import cc.ivera.order.infrastructure.persistence.mapper.CouponMapper;
import org.springframework.stereotype.Repository;

import java.util.Collections;
import java.util.Date;
import java.util.List;

@Repository
public class CouponRepositoryImpl implements CouponRepository {

    private final CouponMapper couponMapper;

    public CouponRepositoryImpl(CouponMapper couponMapper) {
        this.couponMapper = couponMapper;
    }

    @Override
    public void saveTemplate(CouponTemplate template) {
        couponMapper.insertTemplate(template);
    }

    @Override
    public CouponTemplate findTemplateById(Long id) {
        return couponMapper.selectTemplateById(id);
    }

    @Override
    public CouponTemplate findTemplateByCode(String code) {
        return couponMapper.selectTemplateByCode(code);
    }

    @Override
    public List<CouponTemplate> listTemplatesPage(String status, int limit, long offset) {
        List<CouponTemplate> list = couponMapper.selectTemplatesPage(status, limit, offset);
        return list == null ? Collections.emptyList() : list;
    }

    @Override
    public long countTemplates(String status) {
        Long c = couponMapper.countTemplates(status);
        return c == null ? 0L : c;
    }

    @Override
    public List<CouponTemplate> listClaimableTemplates(Date now) {
        List<CouponTemplate> list = couponMapper.selectClaimableTemplates(now);
        return list == null ? Collections.emptyList() : list;
    }

    @Override
    public int updateTemplateStatus(Long id, String status) {
        return couponMapper.updateTemplateStatus(id, status);
    }

    @Override
    public int casIncrementClaimedCount(Long templateId) {
        return couponMapper.casIncrementClaimedCount(templateId);
    }

    @Override
    public void saveUserCoupon(UserCoupon userCoupon) {
        couponMapper.insertUserCoupon(userCoupon);
    }

    @Override
    public UserCoupon findUserCouponById(Long id) {
        return couponMapper.selectUserCouponById(id);
    }

    @Override
    public long countUserClaimedByTemplate(Long userId, Long templateId) {
        Long c = couponMapper.countUserClaimedByTemplate(userId, templateId);
        return c == null ? 0L : c;
    }

    @Override
    public List<UserCoupon> listUserCoupons(Long userId, String status) {
        List<UserCoupon> list = couponMapper.selectUserCoupons(userId, status);
        return list == null ? Collections.emptyList() : list;
    }

    @Override
    public int casMarkCouponUsed(Long userCouponId, Long userId, String orderNo, Date now) {
        return couponMapper.casMarkCouponUsed(userCouponId, userId, orderNo, now);
    }

    @Override
    public int releaseCouponByOrderNo(String orderNo) {
        return couponMapper.releaseCouponByOrderNo(orderNo);
    }
}
