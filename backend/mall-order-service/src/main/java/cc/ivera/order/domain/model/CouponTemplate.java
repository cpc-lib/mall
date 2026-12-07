package cc.ivera.order.domain.model;

import lombok.Data;

import java.util.Date;

/**
 * 优惠券模板领域模型（t_coupon_template）。
 */
@Data
public class CouponTemplate {
    private Long id;
    private String code;
    private String name;
    /** FULL_REDUCTION（满减） / DISCOUNT（折扣，如 85 表示 8.5 折） */
    private String couponType;
    private Integer minOrderAmount;
    private Integer discountAmount;
    private Integer discountRate;
    private Integer maxDiscountAmount;
    private Integer totalQuota;
    private Integer claimedCount;
    private Integer perUserLimit;
    /** 适用范围：ALL（全场） / PRODUCT（指定商品或SPU） / CATEGORY（指定品类） */
    private String scopeType;
    /** 逗号分隔列表：scopeType=PRODUCT 时为商品/SPU ID，scopeType=CATEGORY 时为品类名称 */
    private String scopeIds;
    private Date startTime;
    private Date endTime;
    private String status;
    private Date createTime;
    private Date updateTime;
}
