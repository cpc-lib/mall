package cc.ivera.order.domain.model;

import lombok.Data;

import java.util.Date;

/**
 * 用户优惠券领域模型（t_user_coupon）。
 */
@Data
public class UserCoupon {
    private Long id;
    private Long templateId;
    private Long userId;
    private String couponName;
    private String couponType;
    private Integer minOrderAmount;
    private Integer discountAmount;
    private Integer discountRate;
    private Integer maxDiscountAmount;
    /** 适用范围：ALL / PRODUCT */
    private String scopeType;
    private String scopeIds;
    /** UNUSED / USED / EXPIRED */
    private String status;
    private String orderNo;
    private Date expireTime;
    private Date claimedTime;
    private Date usedTime;
    private Date createTime;
    private Date updateTime;
}
