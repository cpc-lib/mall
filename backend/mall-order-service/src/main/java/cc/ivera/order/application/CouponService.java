package cc.ivera.order.application;

import cc.ivera.order.application.dto.CreateCouponTemplateRequest;
import cc.ivera.order.domain.model.CouponTemplate;
import cc.ivera.order.domain.model.UserCoupon;
import cc.ivera.shared.web.PageVO;

import java.util.List;

/**
 * 优惠券应用服务：模板管理、用户领券、我的优惠券与订单关联释放。
 */
public interface CouponService {

    CouponTemplate createTemplate(CreateCouponTemplateRequest request);

    PageVO<CouponTemplate> listTemplatesAdmin(String status, int page, int size);

    void updateTemplateStatus(Long id, String status);

    List<CouponTemplate> listClaimableTemplates();

    UserCoupon claimCoupon(Long userId, Long templateId);

    List<UserCoupon> listMyCoupons(Long userId, String status);

    void releaseByOrderNo(String orderNo);
}
