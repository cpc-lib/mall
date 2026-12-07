package cc.ivera.order.infrastructure.persistence.mapper;

import cc.ivera.order.domain.model.CouponTemplate;
import cc.ivera.order.domain.model.UserCoupon;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.util.Date;
import java.util.List;

@Mapper
public interface CouponMapper {

    int insertTemplate(CouponTemplate template);

    CouponTemplate selectTemplateById(@Param("id") Long id);

    CouponTemplate selectTemplateByCode(@Param("code") String code);

    List<CouponTemplate> selectTemplatesPage(@Param("status") String status,
                                             @Param("limit") int limit,
                                             @Param("offset") long offset);

    Long countTemplates(@Param("status") String status);

    List<CouponTemplate> selectClaimableTemplates(@Param("now") Date now);

    int updateTemplateStatus(@Param("id") Long id, @Param("status") String status);

    int casIncrementClaimedCount(@Param("templateId") Long templateId);

    int insertUserCoupon(UserCoupon userCoupon);

    UserCoupon selectUserCouponById(@Param("id") Long id);

    Long countUserClaimedByTemplate(@Param("userId") Long userId, @Param("templateId") Long templateId);

    List<UserCoupon> selectUserCoupons(@Param("userId") Long userId, @Param("status") String status);

    int casMarkCouponUsed(@Param("id") Long id,
                          @Param("userId") Long userId,
                          @Param("orderNo") String orderNo,
                          @Param("now") Date now);

    int releaseCouponByOrderNo(@Param("orderNo") String orderNo);
}
