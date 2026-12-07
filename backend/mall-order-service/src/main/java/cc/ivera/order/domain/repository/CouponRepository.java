package cc.ivera.order.domain.repository;

import cc.ivera.order.domain.model.CouponTemplate;
import cc.ivera.order.domain.model.UserCoupon;

import java.util.Date;
import java.util.List;

/**
 * 优惠券仓储端口：模板与用户领券记录。
 */
public interface CouponRepository {

    void saveTemplate(CouponTemplate template);

    CouponTemplate findTemplateById(Long id);

    CouponTemplate findTemplateByCode(String code);

    List<CouponTemplate> listTemplatesPage(String status, int limit, long offset);

    long countTemplates(String status);

    List<CouponTemplate> listClaimableTemplates(Date now);

    int updateTemplateStatus(Long id, String status);

    /** CAS 递增已领取数：claimed_count < total_quota 且 status = ENABLED */
    int casIncrementClaimedCount(Long templateId);

    void saveUserCoupon(UserCoupon userCoupon);

    UserCoupon findUserCouponById(Long id);

    long countUserClaimedByTemplate(Long userId, Long templateId);

    List<UserCoupon> listUserCoupons(Long userId, String status);

    /** CAS 核销优惠券：UNUSED -> USED */
    int casMarkCouponUsed(Long userCouponId, Long userId, String orderNo, Date now);

    /** 订单未支付关单/取消时退回优惠券：USED -> UNUSED */
    int releaseCouponByOrderNo(String orderNo);
}
