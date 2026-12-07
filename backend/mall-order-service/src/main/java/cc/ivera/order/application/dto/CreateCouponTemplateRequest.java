package cc.ivera.order.application.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class CreateCouponTemplateRequest {

    @NotBlank(message = "优惠券编码不能为空")
    private String code;

    @NotBlank(message = "优惠券名称不能为空")
    private String name;

    /** FULL_REDUCTION（满减） / DISCOUNT（折扣） */
    @NotBlank(message = "优惠券类型不能为空")
    private String couponType;

    @Min(value = 0, message = "使用门槛不能为负")
    private Integer minOrderAmount = 0;

    @Min(value = 0, message = "满减金额不能为负")
    private Integer discountAmount = 0;

    /** 折扣率（1~99，如 85 表示 8.5 折） */
    private Integer discountRate = 100;

    private Integer maxDiscountAmount;

    @NotNull(message = "发行总量不能为空")
    @Min(value = 1, message = "发行总量必须大于 0")
    private Integer totalQuota;

    @Min(value = 1, message = "每人限领必须大于 0")
    private Integer perUserLimit = 1;

    /** 适用范围：ALL（全场） / PRODUCT（指定商品ID或SPU ID） / CATEGORY（指定品类名称） */
    private String scopeType = "ALL";

    /** 逗号分隔列表：scopeType=PRODUCT 时为商品/SPU ID，scopeType=CATEGORY 时为品类名称，二者均必填 */
    private String scopeIds;

    @NotBlank(message = "生效时间不能为空")
    private String startTime;

    @NotBlank(message = "失效时间不能为空")
    private String endTime;
}
